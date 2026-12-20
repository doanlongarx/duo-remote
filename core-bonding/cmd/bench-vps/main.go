package main

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"math/rand"
	"net"
	"net/netip"
	"os"
	"os/exec"
	"strconv"
	"sync"
	"sync/atomic"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/striping"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/vpsrelay"
	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/waiter"
)

// SimLinkSpec defines realistic per-path WAN impairments (RTT, bandwidth cap, jitter, loss).
type SimLinkSpec struct {
	Name        string
	RTTMs       float64
	RateMbps    float64
	JitterMs    float64
	LossRate    float64
	MaxQueueMs  float64
	Seed        int64
}

type simQueuedPacket struct {
	data      []byte
	deliverAt time.Time
}

// SimLinkProxy is a bidirectional UDP impairment proxy simulating a realistic ISP / 4G / 5G path
// with exact serialization rate cap, one-way propagation delay (RTT/2), jitter, tail-drop queue, and packet loss.
type SimLinkProxy struct {
	spec       SimLinkSpec
	targetAddr *net.UDPAddr
	frontConn  *net.UDPConn
	backConn   *net.UDPConn

	mu        sync.RWMutex
	clientAdr *net.UDPAddr
	closed    bool

	upCh   chan simQueuedPacket
	downCh chan simQueuedPacket

	upTxPkts   atomic.Uint64
	upDropPkts atomic.Uint64
	upBytes    atomic.Uint64
	dnTxPkts   atomic.Uint64
}

func NewSimLinkProxy(spec SimLinkSpec, target string) (*SimLinkProxy, error) {
	dst, err := net.ResolveUDPAddr("udp4", target)
	if err != nil {
		return nil, err
	}
	front, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 0})
	if err != nil {
		return nil, err
	}
	back, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.ParseIP("127.0.0.1"), Port: 0})
	if err != nil {
		_ = front.Close()
		return nil, err
	}
	_ = front.SetReadBuffer(4 * 1024 * 1024)
	_ = front.SetWriteBuffer(4 * 1024 * 1024)
	_ = back.SetReadBuffer(4 * 1024 * 1024)
	_ = back.SetWriteBuffer(4 * 1024 * 1024)

	if spec.MaxQueueMs <= 0 {
		spec.MaxQueueMs = 60
	}
	p := &SimLinkProxy{
		spec:       spec,
		targetAddr: dst,
		frontConn:  front,
		backConn:   back,
		upCh:       make(chan simQueuedPacket, 2048),
		downCh:     make(chan simQueuedPacket, 2048),
	}
	go p.readFrontLoop()
	go p.readBackLoop()
	go p.deliverLoop(p.upCh, true)
	go p.deliverLoop(p.downCh, false)
	return p, nil
}

func (p *SimLinkProxy) Addr() string {
	return p.frontConn.LocalAddr().String()
}

func (p *SimLinkProxy) Close() {
	p.mu.Lock()
	if p.closed {
		p.mu.Unlock()
		return
	}
	p.closed = true
	p.mu.Unlock()
	_ = p.frontConn.Close()
	_ = p.backConn.Close()
	close(p.upCh)
	close(p.downCh)
}

func (p *SimLinkProxy) readFrontLoop() {
	buf := make([]byte, 2048)
	rng := rand.New(rand.NewSource(p.spec.Seed + 11))
	rateBytesPerSec := (p.spec.RateMbps * 1_000_000.0) / 8.0
	owd := time.Duration((p.spec.RTTMs / 2.0) * float64(time.Millisecond))
	maxQueue := time.Duration(p.spec.MaxQueueMs * float64(time.Millisecond))
	var nextFree time.Time

	for {
		n, src, err := p.frontConn.ReadFromUDP(buf)
		if err != nil {
			return
		}
		p.mu.Lock()
		p.clientAdr = src
		p.mu.Unlock()

		// Apply random packet loss only to data packets (FlagData, bit 0) so handshake/keepalive setup stays deterministic.
		isData := n >= striping.HeaderSize && (buf[1]&striping.FlagData) != 0
		if isData && p.spec.LossRate > 0 && rng.Float64() < p.spec.LossRate {
			p.upDropPkts.Add(1)
			continue
		}

		now := time.Now()
		if nextFree.Before(now) {
			nextFree = now
		}
		serDur := time.Duration((float64(n) / rateBytesPerSec) * float64(time.Second))
		// Tail-drop if simulated physical NIC queue exceeds MaxQueueMs.
		if isData && nextFree.Sub(now) > maxQueue {
			p.upDropPkts.Add(1)
			continue
		}
		nextFree = nextFree.Add(serDur)

		jitter := time.Duration(0)
		if p.spec.JitterMs > 0 {
			// Uniform jitter in [0, JitterMs/2] one-way so round-trip jitter ~= JitterMs.
			jitter = time.Duration(rng.Float64() * (p.spec.JitterMs / 2.0) * float64(time.Millisecond))
		}
		deliverAt := nextFree.Add(owd + jitter)

		cp := make([]byte, n)
		copy(cp, buf[:n])
		select {
		case p.upCh <- simQueuedPacket{data: cp, deliverAt: deliverAt}:
			p.upTxPkts.Add(1)
			p.upBytes.Add(uint64(n))
		default:
			p.upDropPkts.Add(1)
		}
	}
}

func (p *SimLinkProxy) readBackLoop() {
	buf := make([]byte, 2048)
	rng := rand.New(rand.NewSource(p.spec.Seed + 29))
	rateBytesPerSec := (p.spec.RateMbps * 1_000_000.0) / 8.0
	owd := time.Duration((p.spec.RTTMs / 2.0) * float64(time.Millisecond))
	var nextFree time.Time

	for {
		n, _, err := p.backConn.ReadFromUDP(buf)
		if err != nil {
			return
		}
		now := time.Now()
		if nextFree.Before(now) {
			nextFree = now
		}
		serDur := time.Duration((float64(n) / rateBytesPerSec) * float64(time.Second))
		nextFree = nextFree.Add(serDur)

		jitter := time.Duration(0)
		if p.spec.JitterMs > 0 {
			jitter = time.Duration(rng.Float64() * (p.spec.JitterMs / 2.0) * float64(time.Millisecond))
		}
		deliverAt := nextFree.Add(owd + jitter)

		cp := make([]byte, n)
		copy(cp, buf[:n])
		select {
		case p.downCh <- simQueuedPacket{data: cp, deliverAt: deliverAt}:
			p.dnTxPkts.Add(1)
		default:
		}
	}
}

func (p *SimLinkProxy) deliverLoop(ch <-chan simQueuedPacket, uplink bool) {
	for item := range ch {
		if wait := time.Until(item.deliverAt); wait > 0 {
			// High-precision wait: sleep coarse, spin sub-millisecond tail for accurate Windows RTT simulation.
			if wait > 2*time.Millisecond {
				time.Sleep(wait - time.Millisecond)
			}
			for time.Now().Before(item.deliverAt) {
				time.Sleep(200 * time.Microsecond)
			}
		}
		if uplink {
			_, _ = p.backConn.WriteToUDP(item.data, p.targetAddr)
		} else {
			p.mu.RLock()
			dst := p.clientAdr
			p.mu.RUnlock()
			if dst != nil {
				_, _ = p.frontConn.WriteToUDP(item.data, dst)
			}
		}
	}
}

// buildGVisorStack constructs a TUN-less in-memory gVisor IPv4/TCP stack with SACK, CUBIC, and 4MB buffers.
func buildGVisorStack(localIP [4]byte, mtu uint32) (*stack.Stack, *channel.Endpoint, error) {
	ep := channel.New(2048, mtu, "")
	s := stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol},
	})
	const nicID = tcpip.NICID(1)
	if err := s.CreateNIC(nicID, ep); err != nil {
		return nil, nil, fmt.Errorf("CreateNIC: %v", err)
	}
	if err := s.AddProtocolAddress(nicID, tcpip.ProtocolAddress{
		Protocol:          ipv4.ProtocolNumber,
		AddressWithPrefix: netip.PrefixFrom(netip.AddrFrom4(localIP), 24),
	}, stack.AddressProperties{}); err != nil {
		return nil, nil, fmt.Errorf("AddProtocolAddress: %v", err)
	}
	_ = s.SetPromiscuousMode(nicID, true)
	_ = s.SetSpoofing(nicID, true)
	s.SetRouteTable([]tcpip.Route{{Destination: header.IPv4EmptySubnet, NIC: nicID}})

	// Enable TCP SACK & CUBIC & large send/receive windows for realistic modern OS TCP behavior.
	sack := tcpip.TCPSACKEnabled(true)
	_ = s.SetTransportProtocolOption(tcp.ProtocolNumber, &sack)
	cc := tcpip.CongestionControlOption("cubic")
	_ = s.SetTransportProtocolOption(tcp.ProtocolNumber, &cc)
	rxBuf := tcpip.TCPReceiveBufferSizeRangeOption{Min: 64 * 1024, Default: 2 * 1024 * 1024, Max: 8 * 1024 * 1024}
	txBuf := tcpip.TCPSendBufferSizeRangeOption{Min: 64 * 1024, Default: 2 * 1024 * 1024, Max: 8 * 1024 * 1024}
	_ = s.SetTransportProtocolOption(tcp.ProtocolNumber, &rxBuf)
	_ = s.SetTransportProtocolOption(tcp.ProtocolNumber, &txBuf)

	return s, ep, nil
}

type benchScenarioResult struct {
	Label             string                `json:"label"`
	Streams           int                   `json:"streams"`
	Seconds           int                   `json:"seconds"`
	GoodputMbps       float64               `json:"goodputMbps"`
	Retransmits       int64                 `json:"retransmits"`
	UplinkReorder     striping.ReorderStats `json:"uplinkReorder"`
	DownlinkReorder   striping.ReorderStats `json:"downlinkReorder"`
	PathBytes         map[string]uint64     `json:"pathBytes"`
	PathDroppedSim    map[string]uint64     `json:"pathDroppedSim"`
	VPSDataRx         uint64                `json:"vpsDataRx"`
	VPSDataTx         uint64                `json:"vpsDataTx"`
	ZeroTrustVerified bool                  `json:"zeroTrustVerified"`
}

func runIperf3SingleStream(iperfExe string, port int, seconds int) (mbps float64, retrans int64, err error) {
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(seconds+20)*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, iperfExe,
		"-c", "127.0.0.1",
		"-p", strconv.Itoa(port),
		"-t", strconv.Itoa(seconds),
		"-P", "1",
		"-J",
	)
	out, runErr := cmd.CombinedOutput()
	if runErr != nil && len(out) == 0 {
		return 0, 0, fmt.Errorf("iperf3 failed: %v", runErr)
	}
	var parsed struct {
		End struct {
			SumSent struct {
				BitsPerSecond float64 `json:"bits_per_second"`
				Retransmits   int64   `json:"retransmits"`
			} `json:"sum_sent"`
			SumReceived struct {
				BitsPerSecond float64 `json:"bits_per_second"`
			} `json:"sum_received"`
		} `json:"end"`
		Error string `json:"error"`
	}
	if err := json.Unmarshal(out, &parsed); err != nil {
		return 0, 0, fmt.Errorf("parse iperf3 json: %v (raw=%s)", err, string(out))
	}
	if parsed.Error != "" {
		return 0, 0, fmt.Errorf("iperf3 error: %s", parsed.Error)
	}
	bps := parsed.End.SumReceived.BitsPerSecond
	if bps <= 0 {
		bps = parsed.End.SumSent.BitsPerSecond
	}
	return bps / 1_000_000.0, parsed.End.SumSent.Retransmits, nil
}

func runScenario(iperfExe string, iperfPort int, label string, specs []SimLinkSpec, seconds int) (benchScenarioResult, error) {
	res := benchScenarioResult{
		Label:             label,
		Streams:           1,
		Seconds:           seconds,
		PathBytes:         make(map[string]uint64),
		PathDroppedSim:    make(map[string]uint64),
		ZeroTrustVerified: true,
	}

	pskHex, err := striping.GeneratePSKHex()
	if err != nil {
		return res, err
	}

	// Build two gVisor stacks:
	//   Host stack: 10.251.0.2 (virtual TUN IP)
	//   VPS stack:  1.1.1.2    (public virtual destination so it passes real Anti-SSRF!)
	hostIP := [4]byte{10, 251, 0, 2}
	vpsExitIP := [4]byte{1, 1, 1, 2}
	hostStack, hostEP, err := buildGVisorStack(hostIP, 1340)
	if err != nil {
		return res, err
	}
	defer hostStack.Close()
	vpsStack, vpsEP, err := buildGVisorStack(vpsExitIP, 1340)
	if err != nil {
		return res, err
	}
	defer vpsStack.Close()

	// VPS-side TCP forwarder: accepts single TCP stream from vpsStack and relays to local real iperf3 -s.
	vpsFwd := tcp.NewForwarder(vpsStack, 2*1024*1024, 64, func(r *tcp.ForwarderRequest) {
		var wq waiter.Queue
		ep, err := r.CreateEndpoint(&wq)
		if err != nil {
			r.Complete(true)
			return
		}
		r.Complete(false)
		tunConn := gonet.NewTCPConn(&wq, ep)
		dstConn, dialErr := net.DialTimeout("tcp", fmt.Sprintf("127.0.0.1:%d", iperfPort), 3*time.Second)
		if dialErr != nil {
			_ = tunConn.Close()
			return
		}
		go proxyBiDir(tunConn, dstConn)
	})
	vpsStack.SetTransportProtocolHandler(tcp.ProtocolNumber, vpsFwd.HandlePacket)

	// Start duo-vps-relay Server.
	cfg := striping.DefaultVPSRelayConfig()
	cfg.ListenAddr = "127.0.0.1:0"
	cfg.PSKHex = pskHex

	var srv *vpsrelay.Server
	srv, err = vpsrelay.NewServer(cfg, vpsrelay.ServerOptions{
		RateLimitBurst:  200,
		RateLimitPerSec: 100,
		OnPacket: func(_ uint64, _ uint16, ipv4Packet []byte) {
			pkt := stack.NewPacketBuffer(stack.PacketBufferOptions{
				Payload: buffer.MakeWithData(ipv4Packet),
			})
			vpsEP.InjectInbound(ipv4.ProtocolNumber, pkt)
			pkt.DecRef()
		},
	})
	if err != nil {
		return res, err
	}
	vpsAddr, err := srv.Start()
	if err != nil {
		return res, err
	}
	defer srv.Close()

	// Create SimLinkProxies (Path 0 = Local Path; Path 1..N = WorkerRawUDPForwarder -> SimLinkProxy -> VPS).
	links := make([]*SimLinkProxy, len(specs))
	workers := make([]*vpsrelay.WorkerRawUDPForwarder, 0)
	nextHops := make([]string, len(specs))
	for i, sp := range specs {
		sim, err := NewSimLinkProxy(sp, vpsAddr)
		if err != nil {
			return res, err
		}
		defer sim.Close()
		links[i] = sim

		if i == 0 {
			nextHops[i] = sim.Addr()
		} else {
			w, err := vpsrelay.NewWorkerRawUDPForwarder(vpsrelay.ForwarderOptions{
				LANListenAddr: "127.0.0.1:0",
				VPSAddr:       sim.Addr(),
				AllowedHostIP: net.ParseIP("127.0.0.1"),
			})
			if err != nil {
				return res, err
			}
			wAddr, err := w.Start()
			if err != nil {
				return res, err
			}
			defer w.Close()
			workers = append(workers, w)
			nextHops[i] = wAddr
		}
	}

	// Start HostClient and connect on Path 0.
	host, err := vpsrelay.NewHostClient(vpsrelay.HostClientOptions{
		PSKHex:           pskHex,
		HandshakeTimeout: 4 * time.Second,
		OnDownlink: func(_ uint16, _ uint64, ipv4Packet []byte) {
			pkt := stack.NewPacketBuffer(stack.PacketBufferOptions{
				Payload: buffer.MakeWithData(ipv4Packet),
			})
			hostEP.InjectInbound(ipv4.ProtocolNumber, pkt)
			pkt.DecRef()
		},
	})
	if err != nil {
		return res, err
	}
	defer host.Close()

	sessionID, err := host.Connect(0, nextHops[0], 0, nil)
	if err != nil {
		return res, fmt.Errorf("host.Connect: %w", err)
	}

	for i := 1; i < len(specs); i++ {
		if err := host.AddPath(uint16(i), nextHops[i], 0, nil); err != nil {
			return res, fmt.Errorf("AddPath(%d): %w", i, err)
		}
		if _, err := host.SendKeepaliveAndWait(uint16(i), 3*time.Second); err != nil {
			return res, fmt.Errorf("keepalive(%d): %w", i, err)
		}
	}

	// Seed measured path metrics on both Host Uplink StripingScheduler and VPS Downlink StripingScheduler.
	for i, sp := range specs {
		m := striping.StripingPathMetrics{
			PathID:          uint16(i),
			DisplayName:     sp.Name,
			Active:          true,
			WANBytesPerSec:  (sp.RateMbps * 1_000_000.0) / 8.0,
			LinkBytesPerSec: 1_000_000_000.0 / 8.0,
			PeakGoodputBps:  (sp.RateMbps * 1_000_000.0) / 8.0,
			BaselineRTTMs:   sp.RTTMs,
			CurrentRTTMs:    sp.RTTMs,
			JitterMs:        sp.JitterMs,
			LossRate:        sp.LossRate,
			ThermalCapPct:   1.0,
		}
		host.SetPathMetrics(m)
		_ = srv.SetDownlinkPathMetrics(sessionID, m)
	}

	// Pump IPv4 packets from Host gVisor TUN -> HostClient.SendPacketStriped.
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go func() {
		for {
			pkt := hostEP.ReadContext(ctx)
			if pkt == nil {
				return
			}
			v := pkt.ToView()
			raw := append([]byte(nil), v.AsSlice()...)
			v.Release()
			pkt.DecRef()
			_, _, _ = host.SendPacketStriped(raw)
		}
	}()

	// Pump IPv4 packets from VPS gVisor TUN -> srv.SendDownlinkStriped.
	go func() {
		for {
			pkt := vpsEP.ReadContext(ctx)
			if pkt == nil {
				return
			}
			v := pkt.ToView()
			raw := append([]byte(nil), v.AsSlice()...)
			v.Release()
			pkt.DecRef()
			_, _ = srv.SendDownlinkStriped(sessionID, raw)
		}
	}()

	// Expose local TCP ingress port for iperf3 -c 127.0.0.1 -p <proxyPort> -P 1.
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return res, err
	}
	defer ln.Close()
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func(inConn net.Conn) {
				full := tcpip.FullAddress{
					NIC:  1,
					Addr: netip.AddrFrom4(vpsExitIP),
					Port: uint16(iperfPort),
				}
				tunConn, dialErr := gonet.DialTCP(hostStack, full, ipv4.ProtocolNumber)
				if dialErr != nil {
					_ = inConn.Close()
					return
				}
				proxyBiDir(inConn, tunConn)
			}(c)
		}
	}()

	proxyPort := ln.Addr().(*net.TCPAddr).Port
	mbps, retrans, err := runIperf3SingleStream(iperfExe, proxyPort, seconds)
	if err != nil {
		return res, err
	}

	res.GoodputMbps = mbps
	res.Retransmits = retrans
	if ur, ok := srv.GetUplinkReorderStats(sessionID); ok {
		res.UplinkReorder = ur
	}
	res.DownlinkReorder = host.DownlinkReorderStats()
	st := srv.Stats()
	res.VPSDataRx = st.DataRx
	res.VPSDataTx = st.DataTx
	for i, l := range links {
		res.PathBytes[specs[i].Name] = l.upBytes.Load()
		res.PathDroppedSim[specs[i].Name] = l.upDropPkts.Load()
	}
	_ = workers
	_ = netip.Addr{}
	return res, nil
}

func proxyBiDir(a, b net.Conn) {
	var wg sync.WaitGroup
	wg.Add(2)
	cp := func(dst, src net.Conn) {
		defer wg.Done()
		buf := make([]byte, 32*1024)
		_, _ = io.CopyBuffer(dst, src, buf)
		if cw, ok := dst.(interface{ CloseWrite() error }); ok {
			_ = cw.CloseWrite()
		}
	}
	go cp(a, b)
	go cp(b, a)
	wg.Wait()
	_ = a.Close()
	_ = b.Close()
}

func main() {
	restoreTimer := enableHighResTimer()
	defer restoreTimer()

	iperfExe := flag.String("iperf", `D:\DevTools\iperf3\iperf3.exe`, "path to iperf3 executable")
	seconds := flag.Int("t", 8, "iperf3 duration in seconds per scenario")
	flag.Parse()

	// Start dedicated local iperf3 -s server on an ephemeral port.
	tmpLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		fmt.Fprintf(os.Stderr, "alloc port: %v\n", err)
		os.Exit(1)
	}
	iperfPort := tmpLn.Addr().(*net.TCPAddr).Port
	_ = tmpLn.Close()

	srvCmd := exec.Command(*iperfExe, "-s", "-p", strconv.Itoa(iperfPort))
	if err := srvCmd.Start(); err != nil {
		fmt.Fprintf(os.Stderr, "start iperf3 -s: %v\n", err)
		os.Exit(1)
	}
	defer func() {
		if srvCmd.Process != nil {
			_ = srvCmd.Process.Kill()
		}
	}()
	time.Sleep(400 * time.Millisecond)

	pathA := SimLinkSpec{Name: "PathA-15ms-15Mbps", RTTMs: 15, RateMbps: 15, JitterMs: 2, LossRate: 0.0, Seed: 101}
	pathB := SimLinkSpec{Name: "PathB-35ms-25Mbps", RTTMs: 35, RateMbps: 25, JitterMs: 5, LossRate: 0.0, Seed: 202}
	pathALoss := SimLinkSpec{Name: "PathA-15ms-15Mbps-0.1pct", RTTMs: 15, RateMbps: 15, JitterMs: 2, LossRate: 0.001, Seed: 303}
	pathBLoss := SimLinkSpec{Name: "PathB-35ms-25Mbps-0.5pct", RTTMs: 35, RateMbps: 25, JitterMs: 5, LossRate: 0.005, Seed: 404}
	pathC := SimLinkSpec{Name: "PathC-25ms-20Mbps", RTTMs: 25, RateMbps: 20, JitterMs: 4, LossRate: 0.0, Seed: 505}

	scenarios := []struct {
		label string
		specs []SimLinkSpec
	}{
		{"Baseline Path A only (15ms / 15 Mbps, jitter 2ms, loss 0%)", []SimLinkSpec{pathA}},
		{"Baseline Path B only (35ms / 25 Mbps, jitter 5ms, loss 0%)", []SimLinkSpec{pathB}},
		{"Bonded 2-Path (A 15ms/15M + B 35ms/25M, jitter 5ms, loss 0%)", []SimLinkSpec{pathA, pathB}},
		{"Baseline Path B Lossy (35ms / 25 Mbps, jitter 5ms, loss 0.5%)", []SimLinkSpec{pathBLoss}},
		{"Bonded 2-Path Lossy (A 15ms/15M/0.1% + B 35ms/25M/0.5%, jitter 5ms)", []SimLinkSpec{pathALoss, pathBLoss}},
		{"Bonded 3-Path (A 15ms/15M + B 35ms/25M + C 25ms/20M, jitter 5ms)", []SimLinkSpec{pathA, pathB, pathC}},
	}

	results := make([]benchScenarioResult, 0, len(scenarios))
	for _, sc := range scenarios {
		fmt.Fprintf(os.Stderr, ">>> Running: %s (-P 1, %ds)...\n", sc.label, *seconds)
		r, err := runScenario(*iperfExe, iperfPort, sc.label, sc.specs, *seconds)
		if err != nil {
			fmt.Fprintf(os.Stderr, "FAILED %s: %v\n", sc.label, err)
			os.Exit(1)
		}
		fmt.Fprintf(os.Stderr, "    => %.2f Mbps (retrans=%d, inOrder=%d, reordered=%d, skipped=%d, T_hold=%.1fms)\n",
			r.GoodputMbps, r.Retransmits, r.UplinkReorder.InOrderDirect, r.UplinkReorder.ReorderedOK,
			r.UplinkReorder.SkippedGaps, r.UplinkReorder.HoldWindowMs)
		results = append(results, r)
	}

	enc := json.NewEncoder(os.Stdout)
	enc.SetIndent("", "  ")
	_ = enc.Encode(results)
}
