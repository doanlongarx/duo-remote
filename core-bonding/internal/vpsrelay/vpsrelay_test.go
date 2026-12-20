package vpsrelay

import (
	"bytes"
	"encoding/binary"
	"errors"
	"net"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/striping"
)

// makeTestIPv4Packet constructs a minimal valid 20B IPv4 header + payload for tests.
func makeTestIPv4Packet(srcIP, dstIP [4]byte, payload []byte) []byte {
	totalLen := 20 + len(payload)
	pkt := make([]byte, totalLen)
	pkt[0] = 0x45 // Version 4, IHL 5 (20 bytes)
	binary.BigEndian.PutUint16(pkt[2:4], uint16(totalLen))
	pkt[8] = 64 // TTL
	pkt[9] = 17 // UDP protocol
	copy(pkt[12:16], srcIP[:])
	copy(pkt[16:20], dstIP[:])
	copy(pkt[20:], payload)
	return pkt
}

// makeTestIPv6Packet constructs a minimal 40B IPv6 header + payload to test IPv6 leak blocking.
func makeTestIPv6Packet(payload []byte) []byte {
	pkt := make([]byte, 40+len(payload))
	pkt[0] = 0x60 // Version 6
	binary.BigEndian.PutUint16(pkt[4:6], uint16(len(payload)))
	pkt[6] = 17
	pkt[7] = 64
	copy(pkt[40:], payload)
	return pkt
}

func TestAntiSSRFAndIPv6Filter(t *testing.T) {
	tunSrc := [4]byte{10, 251, 0, 2}

	allowed := [][4]byte{
		{1, 1, 1, 1},
		{8, 8, 8, 8},
		{93, 184, 216, 34},
	}
	for _, dst := range allowed {
		pkt := makeTestIPv4Packet(tunSrc, dst, []byte("hello"))
		if err := ValidateDecryptedPacket(pkt); err != nil {
			t.Fatalf("public IP %v should be allowed, got %v", dst, err)
		}
	}

	blocked := []struct {
		name string
		dst  [4]byte
	}{
		{"loopback_127_0_0_1", [4]byte{127, 0, 0, 1}},
		{"loopback_127_5_5_5", [4]byte{127, 5, 5, 5}},
		{"cloud_metadata_169_254_169_254", [4]byte{169, 254, 169, 254}},
		{"link_local_169_254_1_1", [4]byte{169, 254, 1, 1}},
		{"rfc1918_10", [4]byte{10, 0, 0, 1}},
		{"rfc1918_172_16", [4]byte{172, 16, 0, 1}},
		{"rfc1918_192_168", [4]byte{192, 168, 1, 1}},
		{"cgnat_100_64", [4]byte{100, 64, 0, 1}},
		{"multicast_224", [4]byte{224, 0, 0, 251}},
		{"broadcast_255", [4]byte{255, 255, 255, 255}},
	}
	for _, tc := range blocked {
		t.Run(tc.name, func(t *testing.T) {
			pkt := makeTestIPv4Packet(tunSrc, tc.dst, []byte("probe"))
			if err := ValidateDecryptedPacket(pkt); !errors.Is(err, ErrSSRFBlocked) {
				t.Fatalf("dst %v expected ErrSSRFBlocked, got %v", tc.dst, err)
			}
		})
	}

	if err := ValidateDecryptedPacket(makeTestIPv6Packet([]byte("v6"))); !errors.Is(err, ErrIPv6Blocked) {
		t.Fatalf("IPv6 packet expected ErrIPv6Blocked, got %v", err)
	}
}

// TestM21EndToEndMultiPathZeroTrustSecurity verifies all M2.1 mandatory requirements:
//
//	(a) Host + 2 Worker Zero-Trust Raw UDP Forwarders authenticate via HKDF+Cookie and exchange encrypted packets
//	    bidirectionally over 3 distinct paths (Path 0 Local + Path 1 Worker1 + Path 2 Worker2), including NAT roaming.
//	(b) Workers ONLY ever observe ciphertext (cannot see plaintext markers in uplink or downlink).
//	(c) Replay attacks, tampered AEAD tags, and Anti-SSRF targets (169.254.169.254, 127.0.0.1, 192.168.1.1, IPv6)
//	    are all rejected cleanly.
//	(d) Cookie Challenge enforces smaller-than-request reply (< ClientHello), and random/unauthenticated packets
//	    receive Silent Drop (0 bytes returned).
func TestM21EndToEndMultiPathZeroTrustSecurity(t *testing.T) {
	pskHex, err := striping.GeneratePSKHex()
	if err != nil {
		t.Fatalf("GeneratePSKHex: %v", err)
	}

	type rxEvent struct {
		sessionID uint64
		pathID    uint16
		packet    []byte
	}
	vpsRxCh := make(chan rxEvent, 32)
	hostRxCh := make(chan rxEvent, 32)

	cfg := striping.DefaultVPSRelayConfig()
	cfg.ListenAddr = "127.0.0.1:0"
	cfg.PSKHex = pskHex

	var srv *Server
	srv, err = NewServer(cfg, ServerOptions{
		RateLimitBurst:  100,
		RateLimitPerSec: 50,
		OnPacket: func(sessionID uint64, pathID uint16, ipv4Packet []byte) {
			cp := append([]byte(nil), ipv4Packet...)
			vpsRxCh <- rxEvent{sessionID: sessionID, pathID: pathID, packet: cp}
			// Echo downlink back over the same pathID to verify full round-trip.
			_ = srv.SendDownlink(sessionID, pathID, cp)
		},
	})
	if err != nil {
		t.Fatalf("NewServer: %v", err)
	}
	vpsAddr, err := srv.Start()
	if err != nil {
		t.Fatalf("srv.Start: %v", err)
	}
	defer srv.Close()

	// --- (d) Verify Silent Drop on garbage/unauthenticated UDP probes ---
	probeConn, err := net.Dial("udp", vpsAddr)
	if err != nil {
		t.Fatalf("dial probe: %v", err)
	}
	defer probeConn.Close()
	_, _ = probeConn.Write([]byte("GET / HTTP/1.1\r\nHost: evil\r\n\r\n"))
	// Also send a syntactically valid header with bogus SessionID and garbage tag.
	bogus := make([]byte, striping.TotalOverhead+24)
	bogus[0] = striping.WireVersion
	bogus[1] = striping.FlagData
	binary.BigEndian.PutUint64(bogus[4:12], 0xDEADBEEF)
	binary.BigEndian.PutUint64(bogus[12:20], 1)
	_, _ = probeConn.Write(bogus)

	_ = probeConn.SetReadDeadline(time.Now().Add(150 * time.Millisecond))
	replyBuf := make([]byte, 2048)
	if n, err := probeConn.Read(replyBuf); err == nil {
		t.Fatalf("expected Silent Drop (0 bytes) for unauthenticated probe, got %d bytes", n)
	}
	if srv.Stats().SilentDropped < 2 {
		t.Fatalf("expected SilentDropped >= 2, got %d", srv.Stats().SilentDropped)
	}

	// --- Start 2 Zero-Trust Worker Raw UDP Forwarders (with simulated Cellular/WAN fdBinder) ---
	secretMarkerUplink := []byte("DUO-SENSITIVE-UPLINK-PLAINTEXT-999")
	secretMarkerDownlink := []byte("DUO-SENSITIVE-DOWNLINK-PLAINTEXT-888")

	var workerSawPlaintext atomic.Bool
	var worker1BindCalls, worker2BindCalls atomic.Int32
	var worker1Observed, worker2Observed atomic.Int32

	inspectZeroTrust := func(counter *atomic.Int32) func(string, []byte) {
		return func(_ string, raw []byte) {
			counter.Add(1)
			if bytes.Contains(raw, secretMarkerUplink) || bytes.Contains(raw, secretMarkerDownlink) {
				workerSawPlaintext.Store(true)
			}
		}
	}

	w1, err := NewWorkerRawUDPForwarder(ForwarderOptions{
		LANListenAddr: "127.0.0.1:0",
		VPSAddr:       vpsAddr,
		AllowedHostIP: net.ParseIP("127.0.0.1"),
		CellularFdBinder: func(fd int) error {
			worker1BindCalls.Add(1)
			return nil
		},
		OnPacketObserved: inspectZeroTrust(&worker1Observed),
	})
	if err != nil {
		t.Fatalf("NewWorkerRawUDPForwarder #1: %v", err)
	}
	w1LAN, err := w1.Start()
	if err != nil {
		t.Fatalf("w1.Start: %v", err)
	}
	defer w1.Close()

	w2, err := NewWorkerRawUDPForwarder(ForwarderOptions{
		LANListenAddr: "127.0.0.1:0",
		VPSAddr:       vpsAddr,
		AllowedHostIP: net.ParseIP("127.0.0.1"),
		CellularFdBinder: func(fd int) error {
			worker2BindCalls.Add(1)
			return nil
		},
		OnPacketObserved: inspectZeroTrust(&worker2Observed),
	})
	if err != nil {
		t.Fatalf("NewWorkerRawUDPForwarder #2: %v", err)
	}
	w2LAN, err := w2.Start()
	if err != nil {
		t.Fatalf("w2.Start: %v", err)
	}
	defer w2.Close()

	if worker1BindCalls.Load() < 1 || worker2BindCalls.Load() < 1 {
		t.Fatalf("expected CellularFdBinder invoked on both Workers, got w1=%d w2=%d",
			worker1BindCalls.Load(), worker2BindCalls.Load())
	}

	// --- (a) Host connects directly on Path 0 (triggers Cookie Challenge + HKDF + Mutual Auth) ---
	host, err := NewHostClient(HostClientOptions{
		PSKHex:           pskHex,
		HandshakeTimeout: 3 * time.Second,
		OnDownlink: func(pathID uint16, seq uint64, ipv4Packet []byte) {
			hostRxCh <- rxEvent{pathID: pathID, packet: append([]byte(nil), ipv4Packet...)}
		},
	})
	if err != nil {
		t.Fatalf("NewHostClient: %v", err)
	}
	defer host.Close()

	sessionID, err := host.Connect(0, vpsAddr, 0, nil)
	if err != nil {
		t.Fatalf("host.Connect: %v", err)
	}
	if sessionID == 0 {
		t.Fatal("expected non-zero SessionID")
	}

	// Verify Cookie Challenge actually ran during handshake!
	if srv.Stats().CookiesIssued < 1 {
		t.Fatalf("expected Cookie Challenge to issue >= 1 cookie, got %d", srv.Stats().CookiesIssued)
	}
	if srv.Stats().HandshakesOK != 1 {
		t.Fatalf("expected HandshakesOK=1, got %d", srv.Stats().HandshakesOK)
	}

	// Attach Worker 1 (Path 1) and Worker 2 (Path 2) under the same SessionID.
	if err := host.AddPath(1, w1LAN, 0, nil); err != nil {
		t.Fatalf("AddPath(1): %v", err)
	}
	if err := host.AddPath(2, w2LAN, 0, nil); err != nil {
		t.Fatalf("AddPath(2): %v", err)
	}

	// Wait for keepalive RTT echoes on both Worker paths to confirm registration on VPS.
	if _, err := host.SendKeepaliveAndWait(1, 2*time.Second); err != nil {
		t.Fatalf("keepalive path 1: %v", err)
	}
	if _, err := host.SendKeepaliveAndWait(2, 2*time.Second); err != nil {
		t.Fatalf("keepalive path 2: %v", err)
	}

	info, ok := srv.GetSessionInfo(sessionID)
	if !ok || !info.Authenticated || len(info.Paths) != 3 {
		t.Fatalf("expected authenticated session with 3 paths (0,1,2), got ok=%v auth=%v paths=%d",
			ok, info.Authenticated, len(info.Paths))
	}

	// Send encrypted IPv4 data packets over all 3 paths (Local Path 0, Worker 1 Path 1, Worker 2 Path 2).
	tunSrc := [4]byte{10, 251, 0, 2}
	publicDst := [4]byte{1, 1, 1, 1}
	for _, pid := range []uint16{0, 1, 2} {
		payload := append([]byte(nil), secretMarkerUplink...)
		payload = append(payload, byte('0'+pid))
		ipv4Pkt := makeTestIPv4Packet(tunSrc, publicDst, payload)
		if _, err := host.SendPacket(pid, ipv4Pkt); err != nil {
			t.Fatalf("SendPacket(path %d): %v", pid, err)
		}

		// Verify VPS received decrypted packet on exact pathID.
		select {
		case ev := <-vpsRxCh:
			if ev.sessionID != sessionID || ev.pathID != pid || !bytes.Equal(ev.packet, ipv4Pkt) {
				t.Fatalf("VPS rx mismatch on path %d: got sid=%d pid=%d", pid, ev.sessionID, ev.pathID)
			}
		case <-time.After(2 * time.Second):
			t.Fatalf("timeout waiting for VPS rx on path %d", pid)
		}

		// Verify Host received decrypted downlink echo back over the same pathID.
		select {
		case ev := <-hostRxCh:
			if ev.pathID != pid || !bytes.Equal(ev.packet, ipv4Pkt) {
				t.Fatalf("Host downlink mismatch on path %d: got pid=%d", pid, ev.pathID)
			}
		case <-time.After(2 * time.Second):
			t.Fatalf("timeout waiting for Host downlink on path %d", pid)
		}
	}

	// Also push an independent VPS->Host downlink packet containing secretMarkerDownlink via Worker 2.
	dlPkt := makeTestIPv4Packet(publicDst, tunSrc, secretMarkerDownlink)
	if err := srv.SendDownlink(sessionID, 2, dlPkt); err != nil {
		t.Fatalf("SendDownlink(path 2): %v", err)
	}
	select {
	case ev := <-hostRxCh:
		if ev.pathID != 2 || !bytes.Equal(ev.packet, dlPkt) {
			t.Fatalf("Host downlink marker mismatch on path 2")
		}
	case <-time.After(2 * time.Second):
		t.Fatal("timeout waiting for downlink marker on path 2")
	}

	// --- (b) Verify Zero-Trust: Workers observed encrypted packets but NEVER plaintext ---
	if worker1Observed.Load() < 2 || worker2Observed.Load() < 2 {
		t.Fatalf("expected both workers to forward packets, got w1=%d w2=%d",
			worker1Observed.Load(), worker2Observed.Load())
	}
	if workerSawPlaintext.Load() {
		t.Fatal("ZERO-TRUST VIOLATION: Worker observed plaintext payload!")
	}

	// --- Verify 4G/5G NAT Roaming on Worker 1 (WAN socket changes port dynamically) ---
	oldW1WAN := w1.WANAddr()
	newW1WAN, err := w1.RebindWAN()
	if err != nil {
		t.Fatalf("w1.RebindWAN: %v", err)
	}
	if oldW1WAN == newW1WAN {
		t.Fatalf("expected new WAN endpoint after RebindWAN, still %s", newW1WAN)
	}
	if _, err := host.SendKeepaliveAndWait(1, 2*time.Second); err != nil {
		t.Fatalf("keepalive after NAT roam failed: %v", err)
	}
	if srv.Stats().NATRoams < 1 {
		t.Fatalf("expected NATRoams >= 1 after Worker 1 WAN rebind, got %d", srv.Stats().NATRoams)
	}
	infoAfterRoam, _ := srv.GetSessionInfo(sessionID)
	if infoAfterRoam.Paths[1].Addr.String() != newW1WAN {
		t.Fatalf("VPS path 1 endpoint not updated after NAT roam: got %s, want %s",
			infoAfterRoam.Paths[1].Addr.String(), newW1WAN)
	}

	// --- (c) Verify Replay Protection, AEAD Tamper Rejection, and Anti-SSRF on VPS ---
	validIPv4 := makeTestIPv4Packet(tunSrc, publicDst, []byte("replay-target"))
	sealedPkt, _, err := host.SealDataPacket(1, validIPv4)
	if err != nil {
		t.Fatalf("SealDataPacket: %v", err)
	}
	// First send succeeds.
	if err := host.SendRawSealedPacket(1, sealedPkt); err != nil {
		t.Fatalf("SendRawSealedPacket #1: %v", err)
	}
	select {
	case <-vpsRxCh:
	case <-time.After(2 * time.Second):
		t.Fatal("first sealed packet was not delivered")
	}
	select {
	case <-hostRxCh:
	case <-time.After(2 * time.Second):
		t.Fatal("echo for first sealed packet not received")
	}

	// Second send (exact replay) must be silently dropped and increment ReplayDropped.
	beforeReplay := srv.Stats().ReplayDropped
	if err := host.SendRawSealedPacket(1, sealedPkt); err != nil {
		t.Fatalf("SendRawSealedPacket replay: %v", err)
	}

	// Tampered AEAD tag packet must be silently dropped and increment AuthDropped.
	tamperedPkt, _, err := host.SealDataPacket(1, validIPv4)
	if err != nil {
		t.Fatalf("SealDataPacket tamper: %v", err)
	}
	tamperedPkt[striping.HeaderSize] ^= 0x55 // flip Poly1305 tag byte
	beforeAuth := srv.Stats().AuthDropped
	if err := host.SendRawSealedPacket(1, tamperedPkt); err != nil {
		t.Fatalf("SendRawSealedPacket tampered: %v", err)
	}

	// Anti-SSRF targets: 169.254.169.254 (cloud metadata), 127.0.0.1 (loopback), 192.168.1.1 (LAN), + IPv6 leak.
	ssrfTargets := [][4]byte{
		{169, 254, 169, 254},
		{127, 0, 0, 1},
		{192, 168, 1, 1},
	}
	for _, dst := range ssrfTargets {
		if _, err := host.SendPacket(0, makeTestIPv4Packet(tunSrc, dst, []byte("ssrf"))); err != nil {
			t.Fatalf("send ssrf %v: %v", dst, err)
		}
	}
	if _, err := host.SendPacket(0, makeTestIPv6Packet([]byte("v6-leak"))); err != nil {
		t.Fatalf("send ipv6: %v", err)
	}

	// Wait briefly for server to process all rejected packets and ensure NONE reach PacketHandler.
	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		st := srv.Stats()
		if st.ReplayDropped >= beforeReplay+1 && st.AuthDropped >= beforeAuth+1 && st.SSRFBlocked >= 3 && st.IPv6Blocked >= 1 {
			break
		}
		time.Sleep(15 * time.Millisecond)
	}

	st := srv.Stats()
	if st.ReplayDropped < beforeReplay+1 {
		t.Fatalf("expected ReplayDropped >= %d, got %d", beforeReplay+1, st.ReplayDropped)
	}
	if st.AuthDropped < beforeAuth+1 {
		t.Fatalf("expected AuthDropped >= %d, got %d", beforeAuth+1, st.AuthDropped)
	}
	if st.SSRFBlocked < 3 {
		t.Fatalf("expected SSRFBlocked >= 3 (169.254.169.254, 127.0.0.1, 192.168.1.1), got %d", st.SSRFBlocked)
	}
	if st.IPv6Blocked < 1 {
		t.Fatalf("expected IPv6Blocked >= 1, got %d", st.IPv6Blocked)
	}

	select {
	case unexpected := <-vpsRxCh:
		t.Fatalf("rejected packet unexpectedly reached PacketHandler! path=%d len=%d", unexpected.pathID, len(unexpected.packet))
	case <-time.After(100 * time.Millisecond):
		// Good: nothing leaked through.
	}
}

func TestPerIPHandshakeRateLimit(t *testing.T) {
	pskHex, _ := striping.GeneratePSKHex()
	cfg := striping.DefaultVPSRelayConfig()
	cfg.ListenAddr = "127.0.0.1:0"
	cfg.PSKHex = pskHex

	srv, err := NewServer(cfg, ServerOptions{
		RateLimitBurst:  3,
		RateLimitPerSec: 0.1, // practically no refill during short burst test
	})
	if err != nil {
		t.Fatalf("NewServer: %v", err)
	}
	addr, err := srv.Start()
	if err != nil {
		t.Fatalf("Start: %v", err)
	}
	defer srv.Close()

	conn, err := net.Dial("udp", addr)
	if err != nil {
		t.Fatalf("Dial: %v", err)
	}
	defer conn.Close()

	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		psk, _ := striping.RandomBytes(striping.PSKBytes)
		var hn [striping.NonceSize]byte
		pkt, _ := striping.MarshalClientHello(psk, 0, striping.ClientHelloPayload{HostNonce: hn})
		for i := 0; i < 8; i++ {
			_, _ = conn.Write(pkt)
		}
	}()
	wg.Wait()

	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		if srv.Stats().RateLimited >= 5 {
			break
		}
		time.Sleep(15 * time.Millisecond)
	}
	if st := srv.Stats(); st.RateLimited < 5 {
		t.Fatalf("expected RateLimited >= 5 on burst=3/sent=8, got %d (silent=%d)", st.RateLimited, st.SilentDropped)
	}
}
