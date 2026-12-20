package packetengine

import (
	"bytes"
	"context"
	"encoding/binary"
	"io"
	"net"
	"net/netip"
	"testing"
	"time"

	duocrypto "github.com/doanlongarx/duo-remote/core-bonding/internal/crypto"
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

// newVirtualAppStack creates a second gVisor stack acting as the Host OS applications
// sending raw IP packets into our Packet Engine TUN and receiving raw IP packets back.
func newVirtualAppStack(t *testing.T, eng *Engine) (*stack.Stack, func()) {
	t.Helper()
	s := stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol},
	})
	ep := channel.New(512, uint32(DefaultTUNMTU), "")
	if err := s.CreateNIC(1, ep); err != nil {
		t.Fatalf("app stack CreateNIC: %s", err)
	}
	if err := s.AddProtocolAddress(1, tcpip.ProtocolAddress{
		Protocol:          ipv4.ProtocolNumber,
		AddressWithPrefix: netip.MustParsePrefix("10.250.0.2/24"),
	}, stack.AddressProperties{}); err != nil {
		t.Fatalf("app stack AddProtocolAddress: %s", err)
	}
	s.SetRouteTable([]tcpip.Route{
		{Destination: netip.MustParsePrefix("0.0.0.0/0"), NIC: 1},
	})

	ctx, cancel := context.WithCancel(context.Background())

	// App Stack -> Packet Engine TUN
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

	// Packet Engine TUN -> App Stack
	go func() {
		for {
			raw, err := eng.ReadPacket(ctx)
			if err != nil {
				return
			}
			if len(raw) > 0 && (raw[0]>>4) == 4 {
				pb := stack.NewPacketBuffer(stack.PacketBufferOptions{
					Payload: buffer.MakeWithData(raw),
				})
				ep.InjectInbound(ipv4.ProtocolNumber, pb)
				pb.DecRef()
			}
		}
	}()

	return s, func() {
		cancel()
		ep.Close()
		s.Close()
	}
}

func startTCPEcho(t *testing.T) (string, func()) {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("tcp echo listen: %v", err)
	}
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func(conn net.Conn) {
				defer conn.Close()
				_, _ = io.Copy(conn, conn)
			}(c)
		}
	}()
	return ln.Addr().String(), func() { _ = ln.Close() }
}

func startUDPEcho(t *testing.T) (string, func()) {
	t.Helper()
	pc, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("udp echo listen: %v", err)
	}
	go func() {
		buf := make([]byte, 4096)
		for {
			n, from, err := pc.ReadFrom(buf)
			if err != nil {
				return
			}
			_, _ = pc.WriteTo(buf[:n], from)
		}
	}()
	return pc.LocalAddr().String(), func() { _ = pc.Close() }
}

func TestGVisorNetstackTCPUDPViaLocalAndWorkerAndIPv6Block(t *testing.T) {
	tcpEchoAddr, stopTCPEcho := startTCPEcho(t)
	defer stopTCPEcho()
	udpEchoAddr, stopUDPEcho := startUDPEcho(t)
	defer stopUDPEcho()
	_, udpEchoPortStr, _ := net.SplitHostPort(udpEchoAddr)
	var udpEchoPort uint16
	if p, err := net.LookupPort("udp", udpEchoPortStr); err == nil {
		udpEchoPort = uint16(p)
	}

	// 1. Setup real Worker -> Host HKDF+AEAD multiplexed SOCKS5 tunnel
	secret, _ := duocrypto.RandomBytes(32)
	hostSrv := tunnel.NewHostServer(func(workerID string) ([]byte, error) {
		if workerID == "worker-5g" {
			return secret, nil
		}
		return nil, io.EOF
	})
	hostAddr, err := hostSrv.Start("127.0.0.1:0")
	if err != nil {
		t.Fatalf("HostServer.Start: %v", err)
	}
	defer hostSrv.Close()

	// Worker SOCKS5 server redirects synthetic public test IP 203.0.113.10 -> local echo servers
	// while keeping strict Anti-SSRF policy enabled!
	socksSrv := socks.NewServer()
	socksSrv.DialContext = func(ctx context.Context, network, address string) (net.Conn, error) {
		return (&net.Dialer{Timeout: 3 * time.Second}).DialContext(ctx, "tcp", tcpEchoAddr)
	}
	socksSrv.ListenPacket = func(ctx context.Context, network, address string) (net.PacketConn, error) {
		pc, err := net.ListenPacket("udp4", "127.0.0.1:0")
		if err != nil {
			return nil, err
		}
		return &redirectPacketConn{PacketConn: pc, target: udpEchoAddr}, nil
	}

	worker := &tunnel.WorkerClient{
		WorkerID:      "worker-5g",
		Meta:          tunnel.WorkerMetadata{DeviceName: "MNA-AL00", OS: "android", WANTransport: "cellular", SelfTestOK: true},
		PairingSecret: secret,
		SocksServer:   socksSrv,
	}
	ctx := context.Background()
	if err := worker.Connect(ctx, hostAddr); err != nil {
		t.Fatalf("Worker.Connect: %v", err)
	}
	defer worker.Close()

	// Wait for HostServer to register Worker
	var ws *tunnel.WorkerSession
	for i := 0; i < 40; i++ {
		if s, ok := hostSrv.GetWorker("worker-5g"); ok {
			ws = s
			break
		}
		time.Sleep(15 * time.Millisecond)
	}
	if ws == nil {
		t.Fatal("HostServer never registered worker-5g")
	}

	// 2. Test IPv6 Fail-Fast Block directly on Packet Engine first (before app stack drains ReadPacket)
	sc := scheduler.NewScheduler(scheduler.DefaultGuardConfig(), 750*time.Millisecond)
	now := time.Now()
	// Local path: lower RTT (8ms) -> handles Layer 1 (DNS / low-latency UDP)
	sc.UpsertPath(scheduler.PathMetrics{
		PathID:          "local:wifi:Wi-Fi",
		Kind:            scheduler.PathLocal,
		Transport:       "wifi",
		Active:          true,
		WANBytesPerSec:  5_000_000,
		LinkBytesPerSec: 30_000_000,
		BaselineRTTMs:   8,
		CurrentRTTMs:    8,
	}, now)
	// Worker path: higher weight -> handles Layer 2 bulk TCP & QUIC UDP (port 443)
	sc.UpsertPath(scheduler.PathMetrics{
		PathID:          "worker:worker-5g",
		Kind:            scheduler.PathWorker,
		Transport:       "cellular",
		Active:          true,
		WANBytesPerSec:  50_000_000,
		LinkBytesPerSec: 50_000_000,
		BaselineRTTMs:   15,
		CurrentRTTMs:    15,
	}, now)

	eng, err := NewEngine(EngineConfig{
		MTU:       1380,
		Scheduler: sc,
		DialLocalTCP: func(ctx context.Context, pathID, addr string, mss uint16) (net.Conn, error) {
			return (&net.Dialer{Timeout: 3 * time.Second}).DialContext(ctx, "tcp", tcpEchoAddr)
		},
		ListenLocalUDP: func(ctx context.Context, pathID string) (net.PacketConn, error) {
			pc, err := net.ListenPacket("udp4", "127.0.0.1:0")
			if err != nil {
				return nil, err
			}
			return &redirectPacketConn{PacketConn: pc, target: udpEchoAddr}, nil
		},
		DialWorkerTCP: func(ctx context.Context, workerID, host string, port uint16) (io.ReadWriteCloser, error) {
			return ws.DialTCP(host, port)
		},
		AssociateWorkerUDP: func(ctx context.Context, workerID string) (*socks.UDPRelayConn, error) {
			return ws.AssociateUDP()
		},
		BypassLocalDialTCP: func(ctx context.Context, addr string) (net.Conn, error) {
			return (&net.Dialer{Timeout: 3 * time.Second}).DialContext(ctx, "tcp", tcpEchoAddr)
		},
	})
	if err != nil {
		t.Fatalf("NewEngine: %v", err)
	}
	defer eng.Close()

	// (a) Verify IPv6 packet is BLOCKED & receives ICMPv6 Fail-Fast Administratively Prohibited reply
	rawV6 := make([]byte, 60)
	rawV6[0] = 0x60 // IPv6
	binary.BigEndian.PutUint16(rawV6[4:6], 20)
	rawV6[6] = 6  // TCP
	rawV6[7] = 64 // HopLimit
	copy(rawV6[8:24], net.ParseIP("2001:db8::2").To16())
	copy(rawV6[24:40], net.ParseIP("2606:4700:4700::1111").To16())
	eng.InjectPacket(rawV6)

	readCtx, cancelRead := context.WithTimeout(ctx, 2*time.Second)
	defer cancelRead()
	v6Reply, err := eng.ReadPacket(readCtx)
	if err != nil {
		t.Fatalf("expected IPv6 fail-fast ICMPv6 reply, got err: %v", err)
	}
	if len(v6Reply) < 48 || (v6Reply[0]>>4) != 6 || v6Reply[6] != 58 || v6Reply[40] != 1 || v6Reply[41] != 1 {
		t.Fatalf("unexpected IPv6 fail-fast packet: ver=%d next=%d type=%d code=%d",
			v6Reply[0]>>4, v6Reply[6], v6Reply[40], v6Reply[41])
	}
	if eng.Stats().IPv6Blocked != 1 {
		t.Fatalf("expected IPv6Blocked=1, got %d", eng.Stats().IPv6Blocked)
	}

	// (b) Attach Virtual App Stack (representing OS apps sending packets through TUN)
	appStack, stopApp := newVirtualAppStack(t, eng)
	defer stopApp()

	// Test TCP over Worker SOCKS5 (port 443 -> Layer 2 -> high-weight Worker 5G)
	// and TCP over Local Path (port 22 -> Layer 1 -> lowest-RTT Local Path)
	// and TCP to RFC1918 192.168.1.50 (Android < API 33 Local Subnet Bypass!)
	testTCP := func(dstIP [4]byte, port uint16, msg string) {
		t.Helper()
		c, err := gonet.DialTCP(appStack, tcpip.FullAddress{
			NIC:  1,
			Addr: netip.AddrFrom4(dstIP),
			Port: port,
		}, ipv4.ProtocolNumber)
		if err != nil {
			t.Fatalf("DialTCP(%v:%d): %v", dstIP, port, err)
		}
		defer c.Close()
		if _, err := c.Write([]byte(msg)); err != nil {
			t.Fatalf("Write: %v", err)
		}
		reply := make([]byte, len(msg))
		if _, err := io.ReadFull(c, reply); err != nil {
			t.Fatalf("ReadFull: %v", err)
		}
		if string(reply) != msg {
			t.Fatalf("echo mismatch: got %q want %q", string(reply), msg)
		}
	}

	testTCP([4]byte{93, 184, 216, 34}, 443, "DUO-GVISOR-WORKER-TCP-PAYLOAD")
	testTCP([4]byte{93, 184, 216, 34}, 22, "DUO-GVISOR-LOCAL-TCP-L1")
	testTCP([4]byte{192, 168, 1, 50}, 8080, "DUO-GVISOR-LAN-BYPASS-API32")

	// Test UDP over Worker SOCKS5 (port 443 -> Layer 2 -> Worker UDP ASSOCIATE)
	// and UDP over Local Path (port 5353 / non-443 -> Layer 1 -> Local UDP)
	testUDP := func(dstIP [4]byte, port uint16, msg string) {
		t.Helper()
		uc, err := gonet.DialUDP(appStack, nil, &tcpip.FullAddress{
			NIC:  1,
			Addr: netip.AddrFrom4(dstIP),
			Port: port,
		}, ipv4.ProtocolNumber)
		if err != nil {
			t.Fatalf("DialUDP(%v:%d): %v", dstIP, port, err)
		}
		defer uc.Close()
		_ = uc.SetDeadline(time.Now().Add(3 * time.Second))
		if _, err := uc.Write([]byte(msg)); err != nil {
			t.Fatalf("UDP Write: %v", err)
		}
		buf := make([]byte, 256)
		n, err := uc.Read(buf)
		if err != nil {
			t.Fatalf("UDP Read(%v:%d, stats=%+v): %v", dstIP, port, eng.Stats(), err)
		}
		if !bytes.Equal(buf[:n], []byte(msg)) {
			t.Fatalf("UDP echo mismatch: got %q want %q", string(buf[:n]), msg)
		}
	}

	testUDP([4]byte{93, 184, 216, 34}, 443, "DUO-GVISOR-WORKER-UDP-443")
	testUDP([4]byte{93, 184, 216, 34}, udpEchoPort, "DUO-GVISOR-LOCAL-UDP-L1")
	// DNS :53 query (intercepted by Anti-Leak/Anti-Loop DNS handler!)
	testUDP([4]byte{1, 1, 1, 1}, 53, "DUO-DNS-QUERY-TEST")

	st := eng.Stats()
	if st.TCPViaWorker == 0 || st.TCPViaLocal == 0 || st.TCPViaLanBypass == 0 {
		t.Fatalf("expected TCP traffic on Worker, Local, and LAN Bypass; stats=%+v", st)
	}
	if st.UDPViaWorker == 0 || st.UDPViaLocal == 0 || st.DNSQueries == 0 {
		t.Fatalf("expected UDP traffic on Worker, Local, and DNS; stats=%+v", st)
	}
	if st.TCPClampedSYN == 0 {
		t.Fatalf("expected per-leg SYN MSS clamping to trigger at least once; stats=%+v", st)
	}
}

func TestPerLegMSSClamping(t *testing.T) {
	if m := ComputeLegMSS(1380, 1380, false); m != 1340 {
		t.Fatalf("Local leg MSS = %d, want 1340", m)
	}
	if m := ComputeLegMSS(1380, 1380, true); m != 1300 {
		t.Fatalf("Worker tunnel leg MSS = %d, want 1300", m)
	}
	// Construct minimal 44-byte IPv4 TCP SYN with MSS=1460
	pkt := make([]byte, 44)
	pkt[0] = 0x45 // IPv4, IHL=20
	pkt[9] = 6    // TCP
	pkt[20+12] = 0x60 // DataOffset = 24 bytes (4 bytes options)
	pkt[20+13] = 0x02 // SYN
	pkt[40] = 2       // Kind=MSS
	pkt[41] = 4       // Len=4
	binary.BigEndian.PutUint16(pkt[42:44], 1460)
	if !ClampIPv4TCPMSS(pkt, 1300) {
		t.Fatal("expected SYN MSS 1460 to be clamped to 1300")
	}
	if got := binary.BigEndian.Uint16(pkt[42:44]); got != 1300 {
		t.Fatalf("clamped MSS = %d, want 1300", got)
	}
}

type redirectPacketConn struct {
	net.PacketConn
	target string
}

func (r *redirectPacketConn) WriteTo(p []byte, _ net.Addr) (int, error) {
	ua, err := net.ResolveUDPAddr("udp4", r.target)
	if err != nil {
		return 0, err
	}
	return r.PacketConn.WriteTo(p, ua)
}
