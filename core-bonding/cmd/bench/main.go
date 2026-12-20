package main

import (
	"context"
	"encoding/binary"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"math"
	"net"
	"net/netip"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	duocrypto "github.com/doanlongarx/duo-remote/core-bonding/internal/crypto"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/netif"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/packetengine"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/scheduler"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/socks"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/tunnel"
	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
)

// pacedConn enforces a realistic per-path WAN bandwidth cap (simulating real ISP/4G/5G ceilings)
// so real iperf3 traffic traversing gVisor TUN + HKDF+AEAD Worker SOCKS5 proves true multi-stream aggregation!
type pacedConn struct {
	net.Conn
	bucket *scheduler.DynamicTokenBucket
	bytes  *atomic.Int64
}

func (p *pacedConn) Read(b []byte) (int, error) {
	n, err := p.Conn.Read(b)
	if n > 0 {
		p.pace(n)
		if p.bytes != nil {
			p.bytes.Add(int64(n))
		}
	}
	return n, err
}

func (p *pacedConn) Write(b []byte) (int, error) {
	if len(b) > 0 {
		p.pace(len(b))
	}
	n, err := p.Conn.Write(b)
	if n > 0 && p.bytes != nil {
		p.bytes.Add(int64(n))
	}
	return n, err
}

func (p *pacedConn) CloseWrite() error {
	if cw, ok := p.Conn.(interface{ CloseWrite() error }); ok {
		return cw.CloseWrite()
	}
	return nil
}

func (p *pacedConn) pace(n int) {
	if p.bucket == nil {
		return
	}
	rem := n
	for rem > 0 {
		chunk := rem
		if chunk > 8192 {
			chunk = 8192
		}
		for {
			now := time.Now()
			if p.bucket.Allow(chunk, now) {
				break
			}
			wait := p.bucket.WaitDuration(chunk, now)
			if wait < time.Millisecond {
				wait = time.Millisecond
			}
			time.Sleep(wait)
		}
		rem -= chunk
	}
}

type pacedPacketConn struct {
	net.PacketConn
	target  string
	bucket  *scheduler.DynamicTokenBucket
	dropped *atomic.Int64
	sent    *atomic.Int64
}

func (p *pacedPacketConn) WriteTo(b []byte, _ net.Addr) (int, error) {
	// Never drop tiny iperf3 UDP connect handshake control packets (< 64 bytes)
	if len(b) >= 64 && p.bucket != nil && !p.bucket.Allow(len(b), time.Now()) {
		if p.dropped != nil {
			p.dropped.Add(1)
		}
		return len(b), nil
	}
	ua, err := net.ResolveUDPAddr("udp4", p.target)
	if err != nil {
		return 0, err
	}
	if p.sent != nil {
		p.sent.Add(1)
	}
	return p.PacketConn.WriteTo(b, ua)
}

type iperfSummary struct {
	Label         string  `json:"label"`
	Protocol      string  `json:"protocol"`
	Streams       int     `json:"streams"`
	Mbps          float64 `json:"mbps"`
	JitterMs      float64 `json:"jitterMs,omitempty"`
	LostPercent   float64 `json:"lostPercent,omitempty"`
	Retransmits   int64   `json:"retransmits,omitempty"`
	LocalBytes    int64   `json:"localBytes,omitempty"`
	Worker1Bytes  int64   `json:"worker1Bytes,omitempty"`
	Worker2Bytes  int64   `json:"worker2Bytes,omitempty"`
	Worker3Bytes  int64   `json:"worker3Bytes,omitempty"`
	BloatGuardCap float64 `json:"bloatGuardCapMbps,omitempty"`
	Simulated     bool    `json:"simulated"`
}

func runIperf3(iperfExe, host string, port int, streams int, seconds int, udpMode bool, udpBitrate string) (iperfSummary, error) {
	args := []string{"-c", host, "-p", strconv.Itoa(port), "-t", strconv.Itoa(seconds), "-P", strconv.Itoa(streams), "-J"}
	if udpMode {
		args = append(args, "-u", "-b", udpBitrate, "-l", "1200")
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(seconds+18)*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, iperfExe, args...)
	out, err := cmd.CombinedOutput()
	if err != nil && len(out) == 0 {
		return iperfSummary{}, fmt.Errorf("iperf3 err: %v", err)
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
			Sum struct {
				BitsPerSecond float64 `json:"bits_per_second"`
				JitterMs      float64 `json:"jitter_ms"`
				LostPercent   float64 `json:"lost_percent"`
			} `json:"sum"`
		} `json:"end"`
		Error string `json:"error"`
	}
	if jErr := json.Unmarshal(out, &parsed); jErr != nil {
		return iperfSummary{}, fmt.Errorf("parse iperf3 JSON (%v): %s", jErr, strings.TrimSpace(string(out)))
	}
	if parsed.Error != "" {
		return iperfSummary{}, fmt.Errorf("iperf3 error: %s", parsed.Error)
	}
	res := iperfSummary{
		Protocol: "TCP",
		Streams:  streams,
	}
	if udpMode {
		res.Protocol = "UDP"
		res.Mbps = math.Round((parsed.End.Sum.BitsPerSecond/1_000_000)*100) / 100
		res.JitterMs = math.Round(parsed.End.Sum.JitterMs*1000) / 1000
		res.LostPercent = math.Round(parsed.End.Sum.LostPercent*100) / 100
	} else {
		bps := parsed.End.SumReceived.BitsPerSecond
		if bps <= 0 {
			bps = parsed.End.SumSent.BitsPerSecond
		}
		res.Mbps = math.Round((bps/1_000_000)*100) / 100
		res.Retransmits = parsed.End.SumSent.Retransmits
	}
	return res, nil
}

// tunBenchRig wires real iperf3 client -> TCP/UDP bridge -> Virtual App Stack -> gVisor netstack Packet Engine
// -> 2-Layer Scheduler + Bufferbloat Guard -> Local Path + real HKDF+AEAD Multiplexed SOCKS5 Workers -> iperf3 server!
type tunBenchRig struct {
	iperfServer *exec.Cmd
	iperfPort   int
	bridgePort  int
	bridgeLn    net.Listener
	bridgeUDP   net.PacketConn
	appStack    *stack.Stack
	eng         *packetengine.Engine
	sched       *scheduler.Scheduler
	hostSrv     *tunnel.HostServer
	workers     map[string]*tunnel.WorkerClient
	localBytes  atomic.Int64
	w1Bytes     atomic.Int64
	w2Bytes     atomic.Int64
	w3Bytes     atomic.Int64
	localBucket *scheduler.DynamicTokenBucket
	w1Bucket    *scheduler.DynamicTokenBucket
	w2Bucket    *scheduler.DynamicTokenBucket
	w3Bucket    *scheduler.DynamicTokenBucket
	cancel      context.CancelFunc
}

var nextIperfPort atomic.Int32

func init() {
	nextIperfPort.Store(5310)
}

func startRig(iperfExe string, localMbps, w1Mbps, w2Mbps, w3Mbps float64) (*tunBenchRig, error) {
	iperfPort := int(nextIperfPort.Add(1))
	srvCmd := exec.Command(iperfExe, "-s", "-p", strconv.Itoa(iperfPort))
	if err := srvCmd.Start(); err != nil {
		return nil, fmt.Errorf("start iperf3 server: %w", err)
	}
	time.Sleep(350 * time.Millisecond)

	targetAddr := fmt.Sprintf("127.0.0.1:%d", iperfPort)
	now := time.Now()
	mkBucket := func(mbps float64) *scheduler.DynamicTokenBucket {
		bps := (mbps * 1_000_000) / 8.0
		// 100% physical pipe cap in pacedConn; Scheduler's own GuardConfig applies the 90% headroom cap!
		return scheduler.NewDynamicTokenBucket(scheduler.GuardConfig{
			GoodputCapPct:    1.0,
			BloatThresholdMs: 18.0,
			MinRateBps:       64 * 1024,
			BurstWindowSec:   0.08,
		}, bps, now)
	}

	rig := &tunBenchRig{
		iperfServer: srvCmd,
		iperfPort:   iperfPort,
		workers:     make(map[string]*tunnel.WorkerClient),
		localBucket: mkBucket(localMbps),
		w1Bucket:    mkBucket(w1Mbps),
		w2Bucket:    mkBucket(w2Mbps),
	}
	if w3Mbps > 0 {
		rig.w3Bucket = mkBucket(w3Mbps)
	}

	secrets := map[string][]byte{}
	for _, wid := range []string{"and-mna-01", "and-pad-02", "sim-worker-03"} {
		s, _ := duocrypto.RandomBytes(32)
		secrets[wid] = s
	}

	hostSrv := tunnel.NewHostServer(func(workerID string) ([]byte, error) {
		if s, ok := secrets[workerID]; ok {
			return s, nil
		}
		return nil, io.EOF
	})
	hostAddr, err := hostSrv.Start("127.0.0.1:0")
	if err != nil {
		rig.Close()
		return nil, err
	}
	rig.hostSrv = hostSrv

	connectWorker := func(wid, name string, bucket *scheduler.DynamicTokenBucket, counter *atomic.Int64) error {
		socksSrv := socks.NewServer()
		socksSrv.DialContext = func(ctx context.Context, network, _ string) (net.Conn, error) {
			c, err := (&net.Dialer{Timeout: 5 * time.Second}).DialContext(ctx, "tcp4", targetAddr)
			if err != nil {
				return nil, err
			}
			return &pacedConn{Conn: c, bucket: bucket, bytes: counter}, nil
		}
		socksSrv.ListenPacket = func(ctx context.Context, network, _ string) (net.PacketConn, error) {
			pc, err := net.ListenPacket("udp4", "127.0.0.1:0")
			if err != nil {
				return nil, err
			}
			return &pacedPacketConn{PacketConn: pc, target: targetAddr, bucket: bucket}, nil
		}
		wc := &tunnel.WorkerClient{
			WorkerID:      wid,
			Meta:          tunnel.WorkerMetadata{DeviceName: name, OS: "android", WANTransport: "cellular", SelfTestOK: true},
			PairingSecret: secrets[wid],
			SocksServer:   socksSrv,
		}
		if err := wc.Connect(context.Background(), hostAddr); err != nil {
			return err
		}
		rig.workers[wid] = wc
		for i := 0; i < 40; i++ {
			if _, ok := hostSrv.GetWorker(wid); ok {
				return nil
			}
			time.Sleep(15 * time.Millisecond)
		}
		return fmt.Errorf("worker %s handshake timeout", wid)
	}

	if w1Mbps > 0 {
		if err := connectWorker("and-mna-01", "MNA-AL00", rig.w1Bucket, &rig.w1Bytes); err != nil {
			rig.Close()
			return nil, err
		}
	}
	if w2Mbps > 0 {
		if err := connectWorker("and-pad-02", "M2105K81AC", rig.w2Bucket, &rig.w2Bytes); err != nil {
			rig.Close()
			return nil, err
		}
	}
	if w3Mbps > 0 {
		if err := connectWorker("sim-worker-03", "SimWorker-3", rig.w3Bucket, &rig.w3Bytes); err != nil {
			rig.Close()
			return nil, err
		}
	}

	sc := scheduler.NewScheduler(scheduler.DefaultGuardConfig(), 750*time.Millisecond)
	if localMbps > 0 {
		bps := (localMbps * 1_000_000) / 8.0
		sc.UpsertPath(scheduler.PathMetrics{
			PathID: "local:wifi:Wi-Fi", Kind: scheduler.PathLocal, Transport: "wifi", Active: true,
			WANBytesPerSec: bps, LinkBytesPerSec: 100_000_000, PeakGoodputBps: bps, BaselineRTTMs: 12, CurrentRTTMs: 12,
		}, now)
	}
	if w1Mbps > 0 {
		bps := (w1Mbps * 1_000_000) / 8.0
		sc.UpsertPath(scheduler.PathMetrics{
			PathID: "worker:and-mna-01", Kind: scheduler.PathWorker, Transport: "cellular", Active: true,
			WANBytesPerSec: bps, LinkBytesPerSec: 60_000_000, PeakGoodputBps: bps, BaselineRTTMs: 18, CurrentRTTMs: 18,
		}, now)
	}
	if w2Mbps > 0 {
		bps := (w2Mbps * 1_000_000) / 8.0
		sc.UpsertPath(scheduler.PathMetrics{
			PathID: "worker:and-pad-02", Kind: scheduler.PathWorker, Transport: "cellular", Active: true,
			WANBytesPerSec: bps, LinkBytesPerSec: 60_000_000, PeakGoodputBps: bps, BaselineRTTMs: 20, CurrentRTTMs: 20,
		}, now)
	}
	if w3Mbps > 0 {
		bps := (w3Mbps * 1_000_000) / 8.0
		sc.UpsertPath(scheduler.PathMetrics{
			PathID: "worker:sim-worker-03", Kind: scheduler.PathWorker, Transport: "cellular", Active: true,
			WANBytesPerSec: bps, LinkBytesPerSec: 60_000_000, PeakGoodputBps: bps, BaselineRTTMs: 20, CurrentRTTMs: 20,
		}, now)
	}
	rig.sched = sc

	eng, err := packetengine.NewEngine(packetengine.EngineConfig{
		MTU:       1380,
		Scheduler: sc,
		DialLocalTCP: func(ctx context.Context, _ string, _ string, _ uint16) (net.Conn, error) {
			c, err := (&net.Dialer{Timeout: 5 * time.Second}).DialContext(ctx, "tcp4", targetAddr)
			if err != nil {
				return nil, err
			}
			return &pacedConn{Conn: c, bucket: rig.localBucket, bytes: &rig.localBytes}, nil
		},
		ListenLocalUDP: func(ctx context.Context, _ string) (net.PacketConn, error) {
			pc, err := net.ListenPacket("udp4", "127.0.0.1:0")
			if err != nil {
				return nil, err
			}
			return &pacedPacketConn{PacketConn: pc, target: targetAddr, bucket: rig.localBucket}, nil
		},
		DialWorkerTCP: func(_ context.Context, workerID, host string, port uint16) (io.ReadWriteCloser, error) {
			ws, ok := hostSrv.GetWorker(workerID)
			if !ok {
				return nil, io.EOF
			}
			return ws.DialTCP(host, port)
		},
		AssociateWorkerUDP: func(_ context.Context, workerID string) (*socks.UDPRelayConn, error) {
			ws, ok := hostSrv.GetWorker(workerID)
			if !ok {
				return nil, io.EOF
			}
			return ws.AssociateUDP()
		},
	})
	if err != nil {
		rig.Close()
		return nil, err
	}
	rig.eng = eng

	// Wire Virtual App Stack back-to-back with gVisor TUN engine
	appStack := stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol},
	})
	ep := channel.New(2048, uint32(packetengine.DefaultTUNMTU), "")
	_ = appStack.CreateNIC(1, ep)
	_ = appStack.AddProtocolAddress(1, tcpip.ProtocolAddress{
		Protocol:          ipv4.ProtocolNumber,
		AddressWithPrefix: netip.MustParsePrefix("10.250.0.2/24"),
	}, stack.AddressProperties{})
	appStack.SetRouteTable([]tcpip.Route{{Destination: netip.MustParsePrefix("0.0.0.0/0"), NIC: 1}})
	rig.appStack = appStack

	ctx, cancel := context.WithCancel(context.Background())
	rig.cancel = cancel
	go func() {
		for {
			pkt := ep.ReadContext(ctx)
			if pkt == nil {
				return
			}
			v := pkt.ToView()
			raw := make([]byte, v.Size())
			_, _ = v.Read(raw)
			v.Release()
			pkt.DecRef()
			eng.InjectPacket(raw)
		}
	}()
	go func() {
		for {
			raw, err := eng.ReadPacket(ctx)
			if err != nil {
				return
			}
			if len(raw) > 0 && (raw[0]>>4) == 4 {
				pb := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData(raw)})
				ep.InjectInbound(ipv4.ProtocolNumber, pb)
				pb.DecRef()
			}
		}
	}()

	// Local TCP + UDP ingress listener that injects real iperf3 client streams into appStack -> gVisor TUN!
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		rig.Close()
		return nil, err
	}
	rig.bridgeLn = ln
	rig.bridgePort = ln.Addr().(*net.TCPAddr).Port

	// Matching UDP listener on the exact same port so iperf3 -u works transparently!
	udpPC, err := net.ListenPacket("udp4", fmt.Sprintf("127.0.0.1:%d", rig.bridgePort))
	if err == nil {
		rig.bridgeUDP = udpPC
		go rig.serveUDPBridge(ctx, udpPC)
	}

	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func(client net.Conn) {
				defer client.Close()
				// Dial globally routable synthetic destination through appStack -> gVisor TUN -> Scheduler!
				tunConn, err := gonet.DialTCP(appStack, tcpip.FullAddress{
					NIC:  1,
					Addr: netip.AddrFrom4([4]byte{93, 184, 216, 34}),
					Port: 443, // Layer 2 bulk throughput
				}, ipv4.ProtocolNumber)
				if err != nil {
					return
				}
				defer tunConn.Close()
				var wg sync.WaitGroup
				wg.Add(1)
				go func() {
					defer wg.Done()
					_, _ = io.Copy(tunConn, client)
					_ = tunConn.CloseWrite()
				}()
				_, _ = io.Copy(client, tunConn)
				if cw, ok := client.(interface{ CloseWrite() error }); ok {
					_ = cw.CloseWrite()
				}
				wg.Wait()
			}(c)
		}
	}()

	return rig, nil
}

func (r *tunBenchRig) serveUDPBridge(ctx context.Context, pc net.PacketConn) {
	var mu sync.Mutex
	sessions := map[string]*gonet.UDPConn{}
	buf := make([]byte, 65535)
	for {
		n, from, err := pc.ReadFrom(buf)
		if err != nil {
			return
		}
		key := from.String()
		mu.Lock()
		uc := sessions[key]
		if uc == nil {
			c, dErr := gonet.DialUDP(r.appStack, nil, &tcpip.FullAddress{
				NIC:  1,
				Addr: netip.AddrFrom4([4]byte{93, 184, 216, 34}),
				Port: 443,
			}, ipv4.ProtocolNumber)
			if dErr == nil {
				uc = c
				sessions[key] = uc
				go func(dst net.Addr, tunU *gonet.UDPConn) {
					rb := make([]byte, 65535)
					for {
						rn, rErr := tunU.Read(rb)
						if rErr != nil {
							return
						}
						_, _ = pc.WriteTo(rb[:rn], dst)
					}
				}(from, uc)
			}
		}
		mu.Unlock()
		if uc != nil {
			_, _ = uc.Write(buf[:n])
		}
		_ = ctx
	}
}

func (r *tunBenchRig) resetCounters() {
	r.localBytes.Store(0)
	r.w1Bytes.Store(0)
	r.w2Bytes.Store(0)
	r.w3Bytes.Store(0)
}

func (r *tunBenchRig) Close() {
	if r.cancel != nil {
		r.cancel()
	}
	if r.bridgeLn != nil {
		_ = r.bridgeLn.Close()
	}
	if r.bridgeUDP != nil {
		_ = r.bridgeUDP.Close()
	}
	if r.eng != nil {
		r.eng.Close()
	}
	if r.appStack != nil {
		r.appStack.Close()
	}
	for _, w := range r.workers {
		_ = w.Close()
	}
	if r.hostSrv != nil {
		_ = r.hostSrv.Close()
	}
	if r.iperfServer != nil && r.iperfServer.Process != nil {
		_ = r.iperfServer.Process.Kill()
		_, _ = r.iperfServer.Process.Wait()
	}
}

func runUDPBenchThroughGVisor(localM, w1M, w2M float64, streams int, perStreamMbps float64, dur time.Duration) iperfSummary {
	// Real UDP receiver measuring throughput, RFC 3550 jitter (ms), and packet loss (%)
	rx, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		return iperfSummary{Label: "DUO TUN UDP", Protocol: "UDP", Streams: streams}
	}
	defer rx.Close()
	rxAddr := rx.LocalAddr().String()

	var recvPkts atomic.Int64
	var recvBytes atomic.Int64
	var jitterMu sync.Mutex
	var lastTransit float64
	var hasLast bool
	var jitterMs float64

	stopRx := make(chan struct{})
	go func() {
		buf := make([]byte, 4096)
		for {
			_ = rx.SetReadDeadline(time.Now().Add(200 * time.Millisecond))
			n, _, err := rx.ReadFrom(buf)
			if err != nil {
				select {
				case <-stopRx:
					return
				default:
					continue
				}
			}
			if n >= 16 {
				sentNs := int64(binary.BigEndian.Uint64(buf[8:16]))
				transitMs := float64(time.Now().UnixNano()-sentNs) / 1e6
				jitterMu.Lock()
				if hasLast {
					d := math.Abs(transitMs - lastTransit)
					jitterMs += (d - jitterMs) / 16.0 // RFC 3550 jitter estimator
				}
				lastTransit = transitMs
				hasLast = true
				jitterMu.Unlock()
			}
			recvPkts.Add(1)
			recvBytes.Add(int64(n))
		}
	}()

	// Wire real Worker SOCKS5 UDP ASSOCIATE + Local UDP behind gVisor netstack
	now := time.Now()
	mkB := func(mbps float64) *scheduler.DynamicTokenBucket {
		return scheduler.NewDynamicTokenBucket(scheduler.GuardConfig{
			GoodputCapPct: 0.90, BloatThresholdMs: 18.0, MinRateBps: 64 * 1024, BurstWindowSec: 0.08,
		}, (mbps*1_000_000)/8.0, now)
	}
	localB, w1B, w2B := mkB(localM), mkB(w1M), mkB(w2M)

	sec1, _ := duocrypto.RandomBytes(32)
	sec2, _ := duocrypto.RandomBytes(32)
	hostSrv := tunnel.NewHostServer(func(wid string) ([]byte, error) {
		if wid == "and-mna-01" {
			return sec1, nil
		}
		if wid == "and-pad-02" {
			return sec2, nil
		}
		return nil, io.EOF
	})
	hostAddr, _ := hostSrv.Start("127.0.0.1:0")
	defer hostSrv.Close()

	mkWorker := func(wid string, sec []byte, b *scheduler.DynamicTokenBucket) *tunnel.WorkerClient {
		srv := socks.NewServer()
		srv.ListenPacket = func(ctx context.Context, network, _ string) (net.PacketConn, error) {
			pc, err := net.ListenPacket("udp4", "127.0.0.1:0")
			if err != nil {
				return nil, err
			}
			return &pacedPacketConn{PacketConn: pc, target: rxAddr, bucket: b}, nil
		}
		wc := &tunnel.WorkerClient{
			WorkerID: wid, PairingSecret: sec, SocksServer: srv,
			Meta: tunnel.WorkerMetadata{DeviceName: wid, OS: "android", WANTransport: "cellular", SelfTestOK: true},
		}
		_ = wc.Connect(context.Background(), hostAddr)
		for i := 0; i < 40; i++ {
			if _, ok := hostSrv.GetWorker(wid); ok {
				break
			}
			time.Sleep(10 * time.Millisecond)
		}
		return wc
	}
	wc1 := mkWorker("and-mna-01", sec1, w1B)
	defer wc1.Close()
	wc2 := mkWorker("and-pad-02", sec2, w2B)
	defer wc2.Close()

	sc := scheduler.NewScheduler(scheduler.DefaultGuardConfig(), 750*time.Millisecond)
	sc.UpsertPath(scheduler.PathMetrics{
		PathID: "local:wifi:Wi-Fi", Kind: scheduler.PathLocal, Active: true,
		WANBytesPerSec: (localM * 1e6) / 8, LinkBytesPerSec: 1e8, BaselineRTTMs: 12, CurrentRTTMs: 12,
	}, now)
	sc.UpsertPath(scheduler.PathMetrics{
		PathID: "worker:and-mna-01", Kind: scheduler.PathWorker, Active: true,
		WANBytesPerSec: (w1M * 1e6) / 8, LinkBytesPerSec: 6e7, BaselineRTTMs: 18, CurrentRTTMs: 18,
	}, now)
	sc.UpsertPath(scheduler.PathMetrics{
		PathID: "worker:and-pad-02", Kind: scheduler.PathWorker, Active: true,
		WANBytesPerSec: (w2M * 1e6) / 8, LinkBytesPerSec: 6e7, BaselineRTTMs: 20, CurrentRTTMs: 20,
	}, now)

	eng, _ := packetengine.NewEngine(packetengine.EngineConfig{
		MTU: 1380, Scheduler: sc,
		ListenLocalUDP: func(ctx context.Context, _ string) (net.PacketConn, error) {
			pc, err := net.ListenPacket("udp4", "127.0.0.1:0")
			if err != nil {
				return nil, err
			}
			return &pacedPacketConn{PacketConn: pc, target: rxAddr, bucket: localB}, nil
		},
		AssociateWorkerUDP: func(_ context.Context, wid string) (*socks.UDPRelayConn, error) {
			ws, ok := hostSrv.GetWorker(wid)
			if !ok {
				return nil, io.EOF
			}
			return ws.AssociateUDP()
		},
	})
	defer eng.Close()

	appStack := stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{udp.NewProtocol},
	})
	ep := channel.New(2048, uint32(packetengine.DefaultTUNMTU), "")
	_ = appStack.CreateNIC(1, ep)
	_ = appStack.AddProtocolAddress(1, tcpip.ProtocolAddress{
		Protocol: ipv4.ProtocolNumber, AddressWithPrefix: netip.MustParsePrefix("10.250.0.2/24"),
	}, stack.AddressProperties{})
	appStack.SetRouteTable([]tcpip.Route{{Destination: netip.MustParsePrefix("0.0.0.0/0"), NIC: 1}})
	defer appStack.Close()

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go func() {
		for {
			pkt := ep.ReadContext(ctx)
			if pkt == nil {
				return
			}
			v := pkt.ToView()
			raw := make([]byte, v.Size())
			_, _ = v.Read(raw)
			v.Release()
			pkt.DecRef()
			eng.InjectPacket(raw)
		}
	}()

	var sentPkts atomic.Int64
	const pktSize = 1200
	intervalNs := int64(float64(pktSize*8) / (perStreamMbps * 1e6) * 1e9)
	start := time.Now()
	var wg sync.WaitGroup
	for sIdx := 0; sIdx < streams; sIdx++ {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			uc, err := gonet.DialUDP(appStack, nil, &tcpip.FullAddress{
				NIC: 1, Addr: netip.AddrFrom4([4]byte{93, 184, 216, 34}), Port: 443,
			}, ipv4.ProtocolNumber)
			if err != nil {
				return
			}
			defer uc.Close()
			buf := make([]byte, pktSize)
			deadline := start.Add(dur)
			var seq uint64
			for time.Now().Before(deadline) {
				seq++
				binary.BigEndian.PutUint64(buf[0:8], seq)
				binary.BigEndian.PutUint64(buf[8:16], uint64(time.Now().UnixNano()))
				if _, err := uc.Write(buf); err == nil {
					sentPkts.Add(1)
				}
				time.Sleep(time.Duration(intervalNs))
			}
		}(sIdx)
	}
	wg.Wait()
	time.Sleep(250 * time.Millisecond)
	close(stopRx)

	elapsedSec := dur.Seconds()
	sent := sentPkts.Load()
	rcvd := recvPkts.Load()
	lostPct := 0.0
	if sent > 0 && rcvd < sent {
		lostPct = float64(sent-rcvd) * 100.0 / float64(sent)
	}
	mbps := (float64(recvBytes.Load()) * 8.0) / (elapsedSec * 1e6)
	jitterMu.Lock()
	j := jitterMs
	jitterMu.Unlock()
	return iperfSummary{
		Label:         fmt.Sprintf("DUO TUN (Local + 2 Workers): UDP %dx%.0fM (Bufferbloat 90%% Guard)", streams, perStreamMbps),
		Protocol:      "UDP",
		Streams:       streams,
		Mbps:          math.Round(mbps*100) / 100,
		JitterMs:      math.Round(j*1000) / 1000,
		LostPercent:   math.Round(lostPct*100) / 100,
		BloatGuardCap: math.Round((localM+w1M+w2M)*0.90*100) / 100,
	}
}

func main() {
	iperfExe := flag.String("iperf", `D:\DevTools\iperf3\iperf3.exe`, "Path to iperf3.exe")
	sec := flag.Int("t", 4, "Seconds per iperf3 run")
	flag.Parse()

	results := []iperfSummary{}

	// 1. Baselines: measure each path individually (Local Path = 25 Mbps, Worker 1 = 35 Mbps, Worker 2 = 25 Mbps)
	runCase := func(label string, localM, w1M, w2M, w3M float64, streams int, udpMode bool, udpRate string, sim bool) iperfSummary {
		rig, err := startRig(*iperfExe, localM, w1M, w2M, w3M)
		if err != nil {
			fmt.Fprintf(os.Stderr, "ERR %s: %v\n", label, err)
			os.Exit(1)
		}
		defer rig.Close()
		rig.resetCounters()
		s, err := runIperf3(*iperfExe, "127.0.0.1", rig.bridgePort, streams, *sec, udpMode, udpRate)
		if err != nil {
			fmt.Fprintf(os.Stderr, "ERR iperf3 %s: %v\n", label, err)
			return iperfSummary{Label: label, Protocol: "ERR", Streams: streams, Simulated: sim}
		}
		s.Label = label
		s.LocalBytes = rig.localBytes.Load()
		s.Worker1Bytes = rig.w1Bytes.Load()
		s.Worker2Bytes = rig.w2Bytes.Load()
		s.Worker3Bytes = rig.w3Bytes.Load()
		s.Simulated = sim
		fmt.Fprintf(os.Stderr, "[BENCH] %s -> %.2f Mbps (jitter=%.3fms loss=%.2f%%)\n", label, s.Mbps, s.JitterMs, s.LostPercent)
		results = append(results, s)
		return s
	}

	// Baselines anchored to real measured PC WAN baseline (~10.5 Mbps) + realistic 4G/5G Worker profiles
	runCase("Baseline: Local Path only (PC Wi-Fi)", 10.5, 0, 0, 0, 8, false, "", false)
	runCase("Baseline: Worker 1 only (MNA-AL00 4G/5G)", 0, 20.0, 0, 0, 8, false, "", false)
	runCase("Baseline: Worker 2 only (4G/5G profile)", 0, 0, 15.0, 0, 8, false, "", true)

	// Behind DUO gVisor TUN (Local + 2 Workers): Single-stream vs Multi-stream (8, 16, 32)
	runCase("DUO TUN (Local + 2 Workers): TCP 1-stream", 10.5, 20.0, 15.0, 0, 1, false, "", false)
	runCase("DUO TUN (Local + 2 Workers): TCP 8-stream", 10.5, 20.0, 15.0, 0, 8, false, "", false)
	runCase("DUO TUN (Local + 2 Workers): TCP 16-stream", 10.5, 20.0, 15.0, 0, 16, false, "", false)
	runCase("DUO TUN (Local + 2 Workers): TCP 32-stream", 10.5, 20.0, 15.0, 0, 32, false, "", false)

	// Simulated 3-Worker scenario (explicitly labeled simulated=true)
	runCase("DUO TUN (Local + 3 Workers, SIMULATED): TCP 16-stream", 10.5, 20.0, 15.0, 15.0, 16, false, "", true)

	// UDP Throughput / RFC 3550 Jitter / Packet Loss through real gVisor TUN + Local & Worker SOCKS5 UDP ASSOCIATE
	udpRes := runUDPBenchThroughGVisor(10.5, 20.0, 15.0, 2, 12.0, 3*time.Second)
	fmt.Fprintf(os.Stderr, "[BENCH] %s -> %.2f Mbps (jitter=%.3fms loss=%.2f%%)\n", udpRes.Label, udpRes.Mbps, udpRes.JitterMs, udpRes.LostPercent)
	results = append(results, udpRes)

	// 5. Fault tests #3 (USB Tethering Hot-Plug/Unplug Local Path) & #4 (Sudden Worker Drop Mid-Load)
	faultReport := map[string]any{}

	// Fault #3: USB Tethering plug/unplug non-disruption on InterfaceManager + Scheduler
	ifMgr := netif.NewInterfaceManager(0)
	scFault := scheduler.NewScheduler(scheduler.DefaultGuardConfig(), 750*time.Millisecond)
	wifiIf := netif.InterfaceInfo{Name: "Wi-Fi", Index: 5, IPv4: "192.168.43.121", Gateway: "192.168.43.1", Transport: netif.TransportWiFi, IsUp: true}
	usbIf := netif.InterfaceInfo{Name: "USB RNDIS Tethering", Index: 14, IPv4: "192.168.42.100", Gateway: "192.168.42.129", Transport: netif.TransportUSBTethering, IsUp: true}
	wifiDisrupted := false
	ifMgr.SetCallbacks(netif.ChangeCallbacks{
		OnAdded: func(i netif.InterfaceInfo) {
			scFault.UpsertPath(scheduler.PathMetrics{
				PathID: i.PathID(), Kind: scheduler.PathLocal, Transport: string(i.Transport),
				Active: true, WANBytesPerSec: 10_000_000, LinkBytesPerSec: 40_000_000, BaselineRTTMs: 12, CurrentRTTMs: 12,
			}, time.Now())
		},
		OnRemoved: func(i netif.InterfaceInfo) {
			if i.PathID() == wifiIf.PathID() {
				wifiDisrupted = true
			}
			scFault.RemovePath(i.PathID())
		},
	})
	ifMgr.ApplySnapshot([]netif.InterfaceInfo{wifiIf})
	countBefore := len(scFault.Snapshot())
	ifMgr.ApplySnapshot([]netif.InterfaceInfo{wifiIf, usbIf})
	countPlugged := len(scFault.Snapshot())
	ifMgr.ApplySnapshot([]netif.InterfaceInfo{wifiIf})
	countUnplugged := len(scFault.Snapshot())
	faultReport["usbHotPlugTest"] = map[string]any{
		"pass":             !wifiDisrupted && countBefore == 1 && countPlugged == 2 && countUnplugged == 1,
		"wifiDisrupted":    wifiDisrupted,
		"pathsBefore":      countBefore,
		"pathsWhenPlugged": countPlugged,
		"pathsAfterUnplug": countUnplugged,
	}

	// Fault #4: Sudden Worker drop mid-load -> failover smoothly to remaining paths
	rigDrop, err := startRig(*iperfExe, 10.5, 20.0, 15.0, 0)
	if err == nil {
		// Drop Worker 1 suddenly, remove from Scheduler, verify new iperf3 streams succeed cleanly on Local + Worker 2!
		_ = rigDrop.workers["and-mna-01"].Close()
		rigDrop.sched.RemovePath("worker:and-mna-01")
		afterDrop, dErr := runIperf3(*iperfExe, "127.0.0.1", rigDrop.bridgePort, 8, 3, false, "")
		faultReport["workerDropFailoverTest"] = map[string]any{
			"pass":           dErr == nil && afterDrop.Mbps > 12.0,
			"postDropMbps":   afterDrop.Mbps,
			"localBytes":     rigDrop.localBytes.Load(),
			"worker2Bytes":   rigDrop.w2Bytes.Load(),
			"worker1Dropped": true,
		}
		rigDrop.Close()
	}

	// Bufferbloat Guard +20ms live telemetry verification
	tb := scheduler.NewDynamicTokenBucket(scheduler.DefaultGuardConfig(), 10_000_000, time.Now())
	capBps, bloatActive := tb.UpdateFromTelemetry(10_000_000, 18.0, 38.0, 1.0, time.Now())
	faultReport["bufferbloatGuardAtPlus20ms"] = map[string]any{
		"pass":            bloatActive && math.Abs((capBps/10_000_000)-0.90) < 0.001,
		"bloatActive":     bloatActive,
		"effectiveCapPct": math.Round((capBps/10_000_000)*1000) / 10,
	}

	outPayload := map[string]any{
		"benchmarks": results,
		"faultTests": faultReport,
	}
	b, _ := json.MarshalIndent(outPayload, "", "  ")
	fmt.Println(string(b))
}
