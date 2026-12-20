package tunnel

import (
	"bytes"
	"context"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net"
	"sync"
	"testing"
	"time"

	duocrypto "github.com/doanlongarx/duo-remote/core-bonding/internal/crypto"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/pairing"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/socks"
)

func TestWorkerToHostHandshakeAndWrongSecretRejected(t *testing.T) {
	store, err := pairing.NewTrustStore("")
	if err != nil {
		t.Fatal(err)
	}
	rec, err := store.ApprovePeer("and-mna-al00", "MNA-AL00", "android", "host_consent", "")
	if err != nil {
		t.Fatal(err)
	}
	goodSecret, _ := hex.DecodeString(rec.SecretHex)
	badSecret, _ := duocrypto.RandomBytes(duocrypto.SecretSize)

	hostSrv := NewHostServer(store.GetSecret)
	addr, err := hostSrv.Start("127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer hostSrv.Close()

	// 1. Wrong secret MUST fail handshake
	badWorker := &WorkerClient{
		WorkerID:      "and-mna-al00",
		Meta:          WorkerMetadata{DeviceName: "MNA-AL00", OS: "android", Version: "6.5.0"},
		PairingSecret: badSecret,
	}
	if err := badWorker.Connect(context.Background(), addr); err == nil {
		t.Fatal("expected handshake failure with wrong pairingSecret")
	}

	// 2. Valid secret succeeds and exchanges AEAD-encrypted control messages
	connectedCh := make(chan *WorkerSession, 1)
	hostSrv.SetCallbacks(func(ws *WorkerSession) {
		connectedCh <- ws
	}, nil)

	goodWorker := &WorkerClient{
		WorkerID:      "and-mna-al00",
		Meta:          WorkerMetadata{DeviceName: "MNA-AL00", OS: "android", Version: "6.5.0"},
		PairingSecret: goodSecret,
	}
	if err := goodWorker.Connect(context.Background(), addr); err != nil {
		t.Fatalf("valid worker connect failed: %v", err)
	}
	defer goodWorker.Close()

	var hostWs *WorkerSession
	select {
	case hostWs = <-connectedCh:
	case <-time.After(3 * time.Second):
		t.Fatal("host did not register worker session")
	}

	ctrlMsg := []byte(`{"type":"path_probe","wanMbps":120}`)
	if err := goodWorker.Mux().SendControl(ctrlMsg); err != nil {
		t.Fatalf("SendControl failed: %v", err)
	}
	select {
	case got := <-hostWs.Mux.ControlMessages():
		if !bytes.Equal(got, ctrlMsg) {
			t.Fatalf("control mismatch: got %q", got)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("host did not receive control message")
	}
}

func TestWorkerToHostMuxTunnelSocks5TCPAndUDPAndSSRF(t *testing.T) {
	store, err := pairing.NewTrustStore("")
	if err != nil {
		t.Fatal(err)
	}
	rec, err := store.ApprovePeer("and-m2105k81ac", "M2105K81AC", "android", "qr_fallback", "")
	if err != nil {
		t.Fatal(err)
	}
	secret, _ := hex.DecodeString(rec.SecretHex)

	// Start local mock TCP echo server & UDP echo server representing "Internet destinations".
	tcpEchoLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer tcpEchoLn.Close()
	go func() {
		for {
			c, err := tcpEchoLn.Accept()
			if err != nil {
				return
			}
			go func(conn net.Conn) {
				defer conn.Close()
				_, _ = io.Copy(conn, conn)
			}(c)
		}
	}()
	tcpEchoPort := uint16(tcpEchoLn.Addr().(*net.TCPAddr).Port)

	udpEchoConn, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 0})
	if err != nil {
		t.Fatal(err)
	}
	defer udpEchoConn.Close()
	go func() {
		buf := make([]byte, 4096)
		for {
			n, from, err := udpEchoConn.ReadFromUDP(buf)
			if err != nil {
				return
			}
			_, _ = udpEchoConn.WriteToUDP(append([]byte("ECHO:"), buf[:n]...), from)
		}
	}()
	udpEchoPort := uint16(udpEchoConn.LocalAddr().(*net.UDPAddr).Port)

	// Test-only virtual public IP ("93.184.216.34") routed to local mock echo servers by test dialer,
	// while keeping the REAL production Anti-SSRF DefaultPolicy() 100% active on Worker!
	const mockPublicIP = "93.184.216.34"
	workerSocks := socks.NewServer() // Strict DefaultPolicy() ON!
	workerSocks.DialContext = func(ctx context.Context, network, address string) (net.Conn, error) {
		h, p, _ := net.SplitHostPort(address)
		if h == mockPublicIP {
			return (&net.Dialer{Timeout: 3 * time.Second}).DialContext(ctx, network, net.JoinHostPort("127.0.0.1", p))
		}
		return (&net.Dialer{Timeout: 3 * time.Second}).DialContext(ctx, network, address)
	}
	workerSocks.ListenPacket = func(ctx context.Context, network, address string) (net.PacketConn, error) {
		rawPC, err := (&net.ListenConfig{}).ListenPacket(ctx, "udp4", "127.0.0.1:0")
		if err != nil {
			return nil, err
		}
		return &redirectPacketConn{PacketConn: rawPC, virtualIP: net.ParseIP(mockPublicIP)}, nil
	}

	hostSrv := NewHostServer(store.GetSecret)
	hostAddr, err := hostSrv.Start("127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer hostSrv.Close()

	readyCh := make(chan *WorkerSession, 1)
	hostSrv.SetCallbacks(func(ws *WorkerSession) { readyCh <- ws }, nil)

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	// Worker initiates outbound connection to Host; ZERO public listening sockets on Worker!
	worker := &WorkerClient{
		WorkerID:      "and-m2105k81ac",
		Meta:          WorkerMetadata{DeviceName: "M2105K81AC", OS: "android", Version: "6.5.0"},
		PairingSecret: secret,
		SocksServer:   workerSocks,
	}
	if err := worker.Connect(ctx, hostAddr); err != nil {
		t.Fatalf("Worker connect failed: %v", err)
	}
	defer worker.Close()

	var session *WorkerSession
	select {
	case session = <-readyCh:
	case <-time.After(3 * time.Second):
		t.Fatal("timed out waiting for Worker registration on Host")
	}

	// A. Concurrent Multiplexed SOCKS5 TCP CONNECT streams over single Worker->Host tunnel
	var wg sync.WaitGroup
	errCh := make(chan error, 8)
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func(idx int) {
			defer wg.Done()
			conn, err := session.DialTCP(mockPublicIP, tcpEchoPort)
			if err != nil {
				errCh <- fmt.Errorf("stream %d DialTCP failed: %w", idx, err)
				return
			}
			defer conn.Close()
			payload := []byte(fmt.Sprintf("duo-multiplex-tcp-stream-%d-payload", idx))
			if _, err := conn.Write(payload); err != nil {
				errCh <- err
				return
			}
			reply := make([]byte, len(payload))
			if _, err := io.ReadFull(conn, reply); err != nil {
				errCh <- err
				return
			}
			if !bytes.Equal(reply, payload) {
				errCh <- fmt.Errorf("stream %d echo mismatch: got %q", idx, reply)
			}
		}(i)
	}
	wg.Wait()
	close(errCh)
	for err := range errCh {
		t.Fatal(err)
	}

	// B. SOCKS5 UDP ASSOCIATE over multiplexed tunnel
	udpRelay, err := session.AssociateUDP()
	if err != nil {
		t.Fatalf("AssociateUDP failed: %v", err)
	}
	defer udpRelay.Close()

	udpMsg := []byte("duo-socks5-udp-associate-hello")
	if err := udpRelay.WriteDatagram(mockPublicIP, udpEchoPort, udpMsg); err != nil {
		t.Fatalf("WriteDatagram failed: %v", err)
	}
	_, srcPort, gotPayload, err := udpRelay.ReadDatagram()
	if err != nil {
		t.Fatalf("ReadDatagram failed: %v", err)
	}
	if srcPort != udpEchoPort || string(gotPayload) != "ECHO:"+string(udpMsg) {
		t.Fatalf("unexpected UDP echo: port=%d payload=%q", srcPort, gotPayload)
	}

	// C. Live Anti-SSRF over Worker->Host tunnel: MUST block 127.0.0.1 and 192.168.1.1 on BOTH TCP and UDP!
	for _, forbidden := range []string{"127.0.0.1", "192.168.1.1", "10.0.0.1", "169.254.169.254"} {
		_, err := session.DialTCP(forbidden, 80)
		var repErr *socks.ReplyError
		if !errors.As(err, &repErr) || repErr.Code != socks.RepNotAllowed {
			t.Fatalf("live tunnel TCP SSRF check failed for %s: expected RepNotAllowed (0x02), got %v", forbidden, err)
		}
	}

	// UDP ASSOCIATE SSRF check: sending UDP datagram to 127.0.0.1 or 192.168.1.1 MUST terminate stream without forwarding!
	for _, forbidden := range []string{"127.0.0.1", "192.168.1.1"} {
		ssrfUdp, err := session.AssociateUDP()
		if err != nil {
			t.Fatalf("AssociateUDP for SSRF test failed: %v", err)
		}
		_ = ssrfUdp.WriteDatagram(forbidden, udpEchoPort, []byte("forbidden-udp"))
		_, _, _, readErr := ssrfUdp.ReadDatagram()
		_ = ssrfUdp.Close()
		if readErr == nil {
			t.Fatalf("expected UDP SSRF rejection (stream closed / EOF) for %s, got reply!", forbidden)
		}
	}
}

func TestLiveWireReplayAttackRejectedOnTunnel(t *testing.T) {
	store, err := pairing.NewTrustStore("")
	if err != nil {
		t.Fatal(err)
	}
	rec, err := store.ApprovePeer("and-replay-test", "ReplayTest", "android", "host_consent", "")
	if err != nil {
		t.Fatal(err)
	}
	secret, _ := hex.DecodeString(rec.SecretHex)

	cConn, sConn := net.Pipe()
	defer cConn.Close()
	defer sConn.Close()

	var hostRes *HandshakeResult
	var hostErr error
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		hostRes, hostErr = HandshakeHost(sConn, store.GetSecret)
	}()

	workerRes, err := HandshakeWorker(cConn, "and-replay-test", WorkerMetadata{DeviceName: "ReplayTest", OS: "android"}, secret)
	if err != nil {
		t.Fatalf("worker handshake failed: %v", err)
	}
	wg.Wait()
	if hostErr != nil {
		t.Fatalf("host handshake failed: %v", hostErr)
	}

	// Seal one valid encrypted wire frame and deliver it twice over the channel.
	wireFrame, _, err := workerRes.Channel.SealFrame(FrameControl, []byte(`{"hello":"secure"}`))
	if err != nil {
		t.Fatal(err)
	}
	if _, _, plain, err := hostRes.Channel.OpenFrame(wireFrame); err != nil || string(plain) != `{"hello":"secure"}` {
		t.Fatalf("first delivery failed: %v", err)
	}
	if _, _, _, err := hostRes.Channel.OpenFrame(wireFrame); !errors.Is(err, duocrypto.ErrReplayDuplicate) {
		t.Fatalf("replayed wire frame MUST be rejected with ErrReplayDuplicate, got: %v", err)
	}
}

// redirectPacketConn redirects mockPublicIP -> 127.0.0.1 ONLY inside unit tests while keeping DefaultPolicy() intact.
type redirectPacketConn struct {
	net.PacketConn
	virtualIP net.IP
}

func (r *redirectPacketConn) WriteTo(p []byte, addr net.Addr) (int, error) {
	if ua, ok := addr.(*net.UDPAddr); ok && ua.IP.Equal(r.virtualIP) {
		return r.PacketConn.WriteTo(p, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: ua.Port})
	}
	return r.PacketConn.WriteTo(p, addr)
}
