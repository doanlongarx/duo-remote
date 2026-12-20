package packetengine

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/scheduler"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/socks"
	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
	"gvisor.dev/gvisor/pkg/waiter"
)

const (
	tunNICID = tcpip.NICID(1)
)

var copyBufPool = sync.Pool{
	New: func() any {
		b := make([]byte, 32*1024)
		return &b
	},
}

// EngineConfig wires gVisor netstack to the 2-layer Scheduler, Host Local Path dialers,
// Worker SOCKS5 tunnels, DNS anti-loop resolver, and Android < API 33 Local Subnet Bypass.
type EngineConfig struct {
	MTU            int
	LocalLegMTU    int
	WorkerLegMTU   int
	UpstreamDNS    string
	Scheduler      *scheduler.Scheduler

	// Host Local Path (bound via IP_UNICAST_IF on Windows or protect()+bindSocket() on Android)
	DialLocalTCP   func(ctx context.Context, pathID, addr string, mss uint16) (net.Conn, error)
	ListenLocalUDP func(ctx context.Context, pathID string) (net.PacketConn, error)

	// Paired Worker SOCKS5 over HKDF+AEAD multiplexed tunnel
	DialWorkerTCP      func(ctx context.Context, workerID, host string, port uint16) (io.ReadWriteCloser, error)
	AssociateWorkerUDP func(ctx context.Context, workerID string) (*socks.UDPRelayConn, error)

	// Android < API 33 Local Subnet Bypass (direct protected/bound sockets for RFC1918/USB subnets)
	BypassLocalDialTCP   func(ctx context.Context, addr string) (net.Conn, error)
	BypassLocalListenUDP func(ctx context.Context) (net.PacketConn, error)
}

// EngineStats exposes runtime counters for diagnostics & automated tests.
type EngineStats struct {
	MTU              int    `json:"mtu"`
	LocalLegMSS      uint16 `json:"localLegMss"`
	WorkerLegMSS     uint16 `json:"workerLegMss"`
	IPv6Blocked      uint64 `json:"ipv6Blocked"`
	TCPClampedSYN    uint64 `json:"tcpClampedSyn"`
	TCPViaLocal      uint64 `json:"tcpViaLocal"`
	TCPViaWorker     uint64 `json:"tcpViaWorker"`
	TCPViaLanBypass  uint64 `json:"tcpViaLanBypass"`
	UDPViaLocal      uint64 `json:"udpViaLocal"`
	UDPViaWorker     uint64 `json:"udpViaWorker"`
	DNSQueries       uint64 `json:"dnsQueries"`
	BytesForwarded   uint64 `json:"bytesForwarded"`
}

// Engine is the unified Go gVisor netstack Packet Engine for Windows (Wintun) and Android (VpnService).
type Engine struct {
	cfg           EngineConfig
	mtu           int
	localMSS      uint16
	workerMSS     uint16
	stack         *stack.Stack
	linkEP        *channel.Endpoint
	dns           *DNSResolver
	failFastCh    chan []byte
	vpsHookMu     sync.RWMutex
	vpsSendFn     func(rawIPv4 []byte) bool
	vpsDownlinkCh chan []byte
	ctx           context.Context
	cancel        context.CancelFunc
	closeOnce     sync.Once

	ipv6Blocked     atomic.Uint64
	tcpClampedSYN   atomic.Uint64
	tcpViaLocal     atomic.Uint64
	tcpViaWorker    atomic.Uint64
	tcpViaLanBypass atomic.Uint64
	udpViaLocal     atomic.Uint64
	udpViaWorker    atomic.Uint64
	dnsQueries      atomic.Uint64
	bytesForwarded  atomic.Uint64
}

// NewEngine initializes the gVisor netstack IPv4/TCP/UDP stack with promiscuous/spoofing mode,
// per-leg MSS clamping, DNS anti-loop handling, and strict IPv6 Fail-Fast blocking.
func NewEngine(cfg EngineConfig) (*Engine, error) {
	mtu := NormalizeMTU(cfg.MTU)
	localMSS := ComputeLegMSS(mtu, cfg.LocalLegMTU, false)
	workerMSS := ComputeLegMSS(mtu, cfg.WorkerLegMTU, true)

	s := stack.New(stack.Options{
		NetworkProtocols: []stack.NetworkProtocolFactory{
			ipv4.NewProtocol,
		},
		TransportProtocols: []stack.TransportProtocolFactory{
			tcp.NewProtocol,
			udp.NewProtocol,
		},
	})

	// Enable TCP SACK for resilient loss recovery over cellular/Wi-Fi.
	sackOpt := tcpip.TCPSACKEnabled(true)
	_ = s.SetTransportProtocolOption(tcp.ProtocolNumber, &sackOpt)

	linkEP := channel.New(1024, uint32(mtu), "")
	if tcpErr := s.CreateNIC(tunNICID, linkEP); tcpErr != nil {
		s.Close()
		return nil, fmt.Errorf("gvisor CreateNIC: %s", tcpErr)
	}

	tunAddr := tcpip.ProtocolAddress{
		Protocol:          ipv4.ProtocolNumber,
		AddressWithPrefix: netip.MustParsePrefix("10.250.0.1/24"),
	}
	if tcpErr := s.AddProtocolAddress(tunNICID, tunAddr, stack.AddressProperties{}); tcpErr != nil {
		s.Close()
		return nil, fmt.Errorf("gvisor AddProtocolAddress: %s", tcpErr)
	}

	// Promiscuous + spoofing mode lets gVisor terminate connections to ANY IPv4 destination.
	if tcpErr := s.SetPromiscuousMode(tunNICID, true); tcpErr != nil {
		s.Close()
		return nil, fmt.Errorf("gvisor SetPromiscuousMode: %s", tcpErr)
	}
	if tcpErr := s.SetSpoofing(tunNICID, true); tcpErr != nil {
		s.Close()
		return nil, fmt.Errorf("gvisor SetSpoofing: %s", tcpErr)
	}

	s.SetRouteTable([]tcpip.Route{
		{Destination: netip.MustParsePrefix("0.0.0.0/0"), NIC: tunNICID},
	})

	ctx, cancel := context.WithCancel(context.Background())
	e := &Engine{
		cfg:        cfg,
		mtu:        mtu,
		localMSS:   localMSS,
		workerMSS:  workerMSS,
		stack:      s,
		linkEP:        linkEP,
		failFastCh:    make(chan []byte, 64),
		vpsDownlinkCh: make(chan []byte, 1024),
		ctx:           ctx,
		cancel:        cancel,
		dns: &DNSResolver{
			FallbackUpstream: cfg.UpstreamDNS,
			Timeout:          3 * time.Second,
			ListenLocalUDP:   cfg.ListenLocalUDP,
		},
	}

	// Register TCP and UDP forwarders inside gVisor netstack.
	tcpFwd := tcp.NewForwarder(s, 0, 1024, e.handleTCPForward)
	s.SetTransportProtocolHandler(tcp.ProtocolNumber, tcpFwd.HandlePacket)

	udpFwd := udp.NewForwarder(s, e.handleUDPForward)
	s.SetTransportProtocolHandler(udp.ProtocolNumber, udpFwd.HandlePacket)

	return e, nil
}

// SetVPSSendFunc atomically activates (fn != nil) or deactivates (fn == nil) Phase 2 VPS
// per-packet striping inside the active Packet Engine without tearing down Wintun / VpnService.
func (e *Engine) SetVPSSendFunc(fn func(rawIPv4 []byte) bool) {
	e.vpsHookMu.Lock()
	e.vpsSendFn = fn
	e.vpsHookMu.Unlock()
}

// InjectVPSDownlink pushes a decrypted, reordered IPv4 packet from duo-vps-relay back to TUN.
func (e *Engine) InjectVPSDownlink(rawIPv4 []byte) {
	if len(rawIPv4) < 20 {
		return
	}
	cp := make([]byte, len(rawIPv4))
	copy(cp, rawIPv4)
	select {
	case e.vpsDownlinkCh <- cp:
	default:
	}
}

// InjectPacket accepts one raw IP packet read from Wintun or Android VpnService TUN fd.
//   - IPv6 packets are strictly blocked & fail-fasted with ICMPv6 Administratively Prohibited.
//   - IPv4 TCP SYN packets are MSS-clamped before entering gVisor netstack.
func (e *Engine) InjectPacket(raw []byte) {
	if len(raw) < 20 {
		return
	}
	ver := raw[0] >> 4
	if ver == 6 {
		e.ipv6Blocked.Add(1)
		if reply := BuildIPv6FailFastReply(raw); reply != nil {
			select {
			case e.failFastCh <- reply:
			default:
			}
		}
		return
	}
	if ver != 4 {
		return
	}

	// Copy packet so caller can safely reuse its TUN read buffer; clamp SYN MSS to conservative ceiling.
	pktCopy := make([]byte, len(raw))
	copy(pktCopy, raw)

	// Phase 2 VPS True Bonding fast-path (when active & healthy): forward non-LAN IPv4 straight to VPS striping.
	e.vpsHookMu.RLock()
	vpsFn := e.vpsSendFn
	e.vpsHookMu.RUnlock()
	if vpsFn != nil {
		dstIP := netip.AddrFrom4([4]byte{pktCopy[16], pktCopy[17], pktCopy[18], pktCopy[19]})
		if !socks.IsBlockedAddr(dstIP) {
			if ClampIPv4TCPMSS(pktCopy, ComputeLegMSS(1340, 1340, true)) {
				e.tcpClampedSYN.Add(1)
			}
			if vpsFn(pktCopy) {
				return
			}
		}
	}

	// Clamp SYN MSS to min(localMSS, workerMSS) on TUN ingress if Worker paths exist; else localMSS.
	ingressMSS := e.localMSS
	if e.hasActiveWorkerPath() && e.workerMSS < ingressMSS {
		ingressMSS = e.workerMSS
	}
	if ClampIPv4TCPMSS(pktCopy, ingressMSS) {
		e.tcpClampedSYN.Add(1)
	}

	pktBuf := stack.NewPacketBuffer(stack.PacketBufferOptions{
		Payload: buffer.MakeWithData(pktCopy),
	})
	e.linkEP.InjectInbound(ipv4.ProtocolNumber, pktBuf)
	pktBuf.DecRef()
}

// ReadPacket blocks until the next outbound IP packet (from gVisor, VPS downlink, or IPv6 fail-fast) is ready for TUN.
func (e *Engine) ReadPacket(ctx context.Context) ([]byte, error) {
	// Prioritize immediate IPv6 fail-fast or VPS downlink replies if queued.
	select {
	case ff := <-e.failFastCh:
		return ff, nil
	case dl := <-e.vpsDownlinkCh:
		return dl, nil
	default:
	}

	// Pump gVisor link endpoint, VPS downlink, and failFastCh concurrently.
	type readRes struct {
		data []byte
		err  error
	}
	gvisorCh := make(chan readRes, 1)
	readCtx, cancelRead := context.WithCancel(ctx)
	defer cancelRead()

	go func() {
		pkt := e.linkEP.ReadContext(readCtx)
		if pkt == nil {
			gvisorCh <- readRes{err: io.EOF}
			return
		}
		v := pkt.ToView()
		out := make([]byte, v.Size())
		_, _ = v.Read(out)
		v.Release()
		pkt.DecRef()
		gvisorCh <- readRes{data: out}
	}()

	select {
	case ff := <-e.failFastCh:
		cancelRead()
		return ff, nil
	case dl := <-e.vpsDownlinkCh:
		cancelRead()
		return dl, nil
	case r := <-gvisorCh:
		if r.err != nil {
			return nil, r.err
		}
		return r.data, nil
	case <-ctx.Done():
		return nil, ctx.Err()
	case <-e.ctx.Done():
		return nil, io.EOF
	}
}

// AttachTUN continuously pumps raw IP packets between an io.ReadWriteCloser (Wintun / Android tunFd) and gVisor.
func (e *Engine) AttachTUN(tun io.ReadWriteCloser) {
	// Reader: TUN -> gVisor
	go func() {
		buf := make([]byte, 65535)
		for {
			n, err := tun.Read(buf)
			if err != nil || n <= 0 {
				return
			}
			e.InjectPacket(buf[:n])
		}
	}()

	// Writer: gVisor + IPv6 fail-fast -> TUN
	go func() {
		for {
			pkt, err := e.ReadPacket(e.ctx)
			if err != nil {
				return
			}
			if _, err := tun.Write(pkt); err != nil {
				return
			}
		}
	}()
}

// Stats returns live Packet Engine counters.
func (e *Engine) Stats() EngineStats {
	return EngineStats{
		MTU:             e.mtu,
		LocalLegMSS:     e.localMSS,
		WorkerLegMSS:    e.workerMSS,
		IPv6Blocked:     e.ipv6Blocked.Load(),
		TCPClampedSYN:   e.tcpClampedSYN.Load(),
		TCPViaLocal:     e.tcpViaLocal.Load(),
		TCPViaWorker:    e.tcpViaWorker.Load(),
		TCPViaLanBypass: e.tcpViaLanBypass.Load(),
		UDPViaLocal:     e.udpViaLocal.Load(),
		UDPViaWorker:    e.udpViaWorker.Load(),
		DNSQueries:      e.dnsQueries.Load(),
		BytesForwarded:  e.bytesForwarded.Load(),
	}
}

// Close immediately tears down gVisor netstack and cancels all active pumps (Emergency Off safe).
func (e *Engine) Close() {
	e.closeOnce.Do(func() {
		e.cancel()
		e.linkEP.Close()
		e.stack.Close()
	})
}

func (e *Engine) hasActiveWorkerPath() bool {
	if e.cfg.Scheduler == nil {
		return false
	}
	for _, p := range e.cfg.Scheduler.Snapshot() {
		if p.Kind == scheduler.PathWorker && p.Active && !p.DataCapReached {
			return true
		}
	}
	return false
}

func (e *Engine) handleTCPForward(r *tcp.ForwarderRequest) {
	id := r.ID()
	dstIP := net.IP(id.Local.Addr().AsSlice())
	dstPort := id.Local.Port()
	dstAddr := net.JoinHostPort(dstIP.String(), strconv.Itoa(int(dstPort)))

	var wq waiter.Queue
	ep, tcpErr := r.CreateEndpoint(&wq)
	if tcpErr != nil {
		r.Complete(true)
		return
	}
	r.Complete(false)

	clientConn := gonet.NewTCPConn(&wq, ep)
	go e.relayTCP(clientConn, dstIP, dstPort, dstAddr)
}

func (e *Engine) relayTCP(clientConn *gonet.TCPConn, dstIP net.IP, dstPort uint16, dstAddr string) {
	defer clientConn.Close()

	dialCtx, cancel := context.WithTimeout(e.ctx, 10*time.Second)
	defer cancel()

	// 1. Android < API 33 Local Subnet Bypass: RFC1918 / USB link-local ALWAYS goes directly via protected Local socket.
	if IsPrivateLocalSubnet(dstIP) {
		var upstream net.Conn
		var err error
		if e.cfg.BypassLocalDialTCP != nil {
			upstream, err = e.cfg.BypassLocalDialTCP(dialCtx, dstAddr)
		} else if e.cfg.DialLocalTCP != nil {
			upstream, err = e.cfg.DialLocalTCP(dialCtx, "", dstAddr, e.localMSS)
		} else {
			d := &net.Dialer{Timeout: 8 * time.Second}
			upstream, err = d.DialContext(dialCtx, "tcp4", dstAddr)
		}
		if err != nil {
			return
		}
		defer upstream.Close()
		e.tcpViaLanBypass.Add(1)
		e.pipeBidirectional(clientConn, upstream, "")
		return
	}

	// 2. Classify flow (Layer 1 latency-sensitive vs Layer 2 bulk throughput) & pick path from Scheduler.
	class := scheduler.ClassifyFlow(scheduler.FlowHint{
		Protocol: "tcp",
		DstPort:  dstPort,
	})

	var chosen scheduler.PathMetrics
	hasPath := false
	if e.cfg.Scheduler != nil {
		chosen, hasPath = e.cfg.Scheduler.SelectPath(class, 0, time.Now())
	}

	var upstream io.ReadWriteCloser
	var usedPathID string
	t0 := time.Now()

	if hasPath && chosen.Kind == scheduler.PathWorker && e.cfg.DialWorkerTCP != nil {
		workerID := strings.TrimPrefix(chosen.PathID, "worker:")
		wc, err := e.cfg.DialWorkerTCP(dialCtx, workerID, dstIP.String(), dstPort)
		if err == nil {
			upstream = wc
			usedPathID = chosen.PathID
			e.tcpViaWorker.Add(1)
		}
	}

	// Fallback / Local Path direct dial (Host Wi-Fi / LAN / USB direct)
	if upstream == nil {
		localPathID := ""
		if hasPath && chosen.Kind == scheduler.PathLocal {
			localPathID = chosen.PathID
		}
		var err error
		if e.cfg.DialLocalTCP != nil {
			upstream, err = e.cfg.DialLocalTCP(dialCtx, localPathID, dstAddr, e.localMSS)
		} else {
			d := &net.Dialer{Timeout: 10 * time.Second}
			upstream, err = d.DialContext(dialCtx, "tcp4", dstAddr)
		}
		if err != nil {
			return
		}
		usedPathID = localPathID
		e.tcpViaLocal.Add(1)
	}
	defer upstream.Close()

	// Feed connect RTT into Scheduler continuous telemetry.
	if e.cfg.Scheduler != nil && usedPathID != "" {
		rttMs := float64(time.Since(t0).Microseconds()) / 1000.0
		if rttMs < 0.5 {
			rttMs = 0.5
		}
		e.cfg.Scheduler.RecordTelemetry(usedPathID, 0, rttMs, 0, time.Now())
	}

	e.pipeBidirectional(clientConn, upstream, usedPathID)
}

func (e *Engine) pipeBidirectional(a, b io.ReadWriteCloser, pathID string) {
	start := time.Now()
	var total atomic.Int64
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		n := e.copyPooled(b, a)
		total.Add(n)
		if cw, ok := b.(interface{ CloseWrite() error }); ok {
			_ = cw.CloseWrite()
		}
	}()
	n := e.copyPooled(a, b)
	total.Add(n)
	if cw, ok := a.(interface{ CloseWrite() error }); ok {
		_ = cw.CloseWrite()
	}
	wg.Wait()
	_ = b.Close()

	moved := total.Load()
	if moved > 0 {
		e.bytesForwarded.Add(uint64(moved))
		if e.cfg.Scheduler != nil && pathID != "" {
			sec := time.Since(start).Seconds()
			if sec >= 0.05 {
				e.cfg.Scheduler.RecordTelemetry(pathID, float64(moved)/sec, 0, -1, time.Now())
			}
		}
	}
}

func (e *Engine) copyPooled(dst io.Writer, src io.Reader) int64 {
	bp := copyBufPool.Get().(*[]byte)
	defer copyBufPool.Put(bp)
	n, _ := io.CopyBuffer(dst, src, *bp)
	return n
}

func (e *Engine) handleUDPForward(r *udp.ForwarderRequest) bool {
	id := r.ID()
	dstIP := net.IP(id.Local.Addr().AsSlice())
	dstPort := id.Local.Port()
	srcAddr := &net.UDPAddr{
		IP:   net.IP(id.Remote.Addr().AsSlice()),
		Port: int(id.Remote.Port()),
	}

	var wq waiter.Queue
	ep, tcpErr := r.CreateEndpoint(&wq)
	if tcpErr != nil {
		return false
	}
	clientConn := gonet.NewUDPConn(&wq, ep)
	go e.relayUDP(clientConn, srcAddr, dstIP, dstPort)
	return true
}

func (e *Engine) relayUDP(clientConn *gonet.UDPConn, srcAddr *net.UDPAddr, dstIP net.IP, dstPort uint16) {
	defer clientConn.Close()

	// 1. Intercept DNS (:53) strictly via Anti-Leak/Anti-Loop Layer 1 Local Path
	if dstPort == 53 {
		e.handleDNSConn(clientConn, srcAddr, dstIP)
		return
	}

	// 2. Local Subnet Bypass (Android < API 33) -> direct protected UDP socket
	if IsPrivateLocalSubnet(dstIP) {
		e.relayDirectUDP(clientConn, srcAddr, dstIP, dstPort, "", true)
		return
	}

	// 3. Classify & route Internet UDP via 2-Layer Scheduler (Local Path or Worker SOCKS5 UDP ASSOCIATE)
	class := scheduler.ClassifyFlow(scheduler.FlowHint{
		Protocol: "udp",
		DstPort:  dstPort,
	})
	var chosen scheduler.PathMetrics
	hasPath := false
	if e.cfg.Scheduler != nil {
		chosen, hasPath = e.cfg.Scheduler.SelectPath(class, 0, time.Now())
	}

	if hasPath && chosen.Kind == scheduler.PathWorker && e.cfg.AssociateWorkerUDP != nil {
		workerID := strings.TrimPrefix(chosen.PathID, "worker:")
		if relay, err := e.cfg.AssociateWorkerUDP(e.ctx, workerID); err == nil {
			defer relay.Close()
			e.udpViaWorker.Add(1)
			e.pumpWorkerUDP(clientConn, srcAddr, relay, dstIP, dstPort)
			return
		}
	}

	localPathID := ""
	if hasPath && chosen.Kind == scheduler.PathLocal {
		localPathID = chosen.PathID
	}
	e.relayDirectUDP(clientConn, srcAddr, dstIP, dstPort, localPathID, false)
}

func (e *Engine) handleDNSConn(clientConn *gonet.UDPConn, srcAddr *net.UDPAddr, dstIP net.IP) {
	e.dnsQueries.Add(1)
	_ = clientConn.SetReadDeadline(time.Now().Add(4 * time.Second))
	buf := make([]byte, 4096)
	n, _, err := clientConn.ReadFrom(buf)
	if err != nil || n <= 0 {
		return
	}
	pathID := ""
	if e.cfg.Scheduler != nil {
		if p, ok := e.cfg.Scheduler.SelectPath(scheduler.ClassLatencySensitive, n, time.Now()); ok && p.Kind == scheduler.PathLocal {
			pathID = p.PathID
		}
	}
	resp, err := e.dns.Exchange(e.ctx, pathID, dstIP, buf[:n])
	if err != nil {
		return
	}
	_, _ = clientConn.WriteTo(resp, srcAddr)
	e.bytesForwarded.Add(uint64(n + len(resp)))
}

func (e *Engine) relayDirectUDP(clientConn *gonet.UDPConn, srcAddr *net.UDPAddr, dstIP net.IP, dstPort uint16, pathID string, isBypass bool) {
	var pc net.PacketConn
	var err error
	if isBypass && e.cfg.BypassLocalListenUDP != nil {
		pc, err = e.cfg.BypassLocalListenUDP(e.ctx)
	} else if e.cfg.ListenLocalUDP != nil {
		pc, err = e.cfg.ListenLocalUDP(e.ctx, pathID)
	} else {
		pc, err = net.ListenPacket("udp4", ":0")
	}
	if err != nil {
		return
	}
	defer pc.Close()
	e.udpViaLocal.Add(1)

	targetAddr := &net.UDPAddr{IP: dstIP, Port: int(dstPort)}
	done := make(chan struct{})
	go func() {
		defer close(done)
		buf := make([]byte, 65535)
		for {
			_ = pc.SetReadDeadline(time.Now().Add(15 * time.Second))
			n, _, err := pc.ReadFrom(buf)
			if err != nil {
				return
			}
			if _, err := clientConn.WriteTo(buf[:n], srcAddr); err != nil {
				return
			}
			e.bytesForwarded.Add(uint64(n))
		}
	}()

	buf := make([]byte, 65535)
	for {
		_ = clientConn.SetReadDeadline(time.Now().Add(15 * time.Second))
		n, _, err := clientConn.ReadFrom(buf)
		if err != nil {
			break
		}
		if _, err := pc.WriteTo(buf[:n], targetAddr); err != nil {
			break
		}
		e.bytesForwarded.Add(uint64(n))
	}
	_ = pc.Close()
	<-done
}

func (e *Engine) pumpWorkerUDP(clientConn *gonet.UDPConn, srcAddr *net.UDPAddr, relay *socks.UDPRelayConn, dstIP net.IP, dstPort uint16) {
	done := make(chan struct{})
	go func() {
		defer close(done)
		for {
			_, _, payload, err := relay.ReadDatagram()
			if err != nil {
				return
			}
			if _, err := clientConn.WriteTo(payload, srcAddr); err != nil {
				return
			}
			e.bytesForwarded.Add(uint64(len(payload)))
		}
	}()

	buf := make([]byte, 65535)
	for {
		_ = clientConn.SetReadDeadline(time.Now().Add(15 * time.Second))
		n, _, err := clientConn.ReadFrom(buf)
		if err != nil {
			break
		}
		if err := relay.WriteDatagram(dstIP.String(), dstPort, buf[:n]); err != nil {
			break
		}
		e.bytesForwarded.Add(uint64(n))
	}
	_ = relay.Close()
	<-done
}

var ErrNotSupported = errors.New("packetengine: unsupported protocol")
