package vpsrelay

import (
	"encoding/hex"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"time"

	duocrypto "github.com/doanlongarx/duo-remote/core-bonding/internal/crypto"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/striping"
)

const (
	// DefaultKeepaliveInterval is the recommended NAT-binding keepalive interval for 4G/5G CGNAT.
	DefaultKeepaliveInterval = 15 * time.Second
	pendingSessionTTL        = 15 * time.Second
)

// PacketHandler is invoked for every authenticated, Anti-SSRF-validated IPv4 packet arriving from a Host.
type PacketHandler func(sessionID uint64, pathID uint16, ipv4Packet []byte)

// PathEndpoint records the latest NAT-roamed UDP endpoint for one PathID within a Session.
type PathEndpoint struct {
	PathID    uint16
	Addr      *net.UDPAddr
	LastSeen  time.Time
	PacketsRx uint64
	PacketsTx uint64
	RoamCount uint64
}

// SessionInfo is a thread-safe read-only snapshot of an active VPS relay session.
type SessionInfo struct {
	SessionID     uint64
	Authenticated bool
	CreatedAt     time.Time
	LastSeen      time.Time
	Paths         map[uint16]PathEndpoint
}

// StatsSnapshot reports security, handshake, and multi-path counters for duo-vps-relay.
type StatsSnapshot struct {
	HandshakesOK   uint64
	CookiesIssued  uint64
	RateLimited    uint64
	SilentDropped  uint64
	ReplayDropped  uint64
	AuthDropped    uint64
	SSRFBlocked    uint64
	IPv6Blocked    uint64
	KeepalivesRx   uint64
	DataRx         uint64
	DataTx         uint64
	NATRoams       uint64
	ActiveSessions int
}

type sessionState struct {
	mu            sync.RWMutex
	id            uint64
	authenticated bool
	cipher        *striping.SessionCipher
	authKey       [striping.SessionKeySize]byte
	hostNonce     [striping.NonceSize]byte
	vpsNonce      [striping.NonceSize]byte
	createdAt     time.Time
	lastSeen      time.Time
	paths         map[uint16]*PathEndpoint
	uplinkReorder *striping.ReorderBuffer
	downlinkSched *striping.StripingScheduler
}

// Server is the M2.1 encrypted multi-path UDP relay server (`duo-vps-relay`).
// It enforces:
//   - PSK MAC1 + rotating WireGuard-style Cookie Challenge + per-IP rate limiting
//   - HKDF-SHA256 session keys + ChaCha20-Poly1305 AEAD + 1024-bit Replay Window
//   - Silent drop on every unauthenticated, tampered, or replayed datagram
//   - Multi-path endpoint registration & dynamic NAT roaming per (SessionID, PathID)
//   - Anti-SSRF and Anti-IPv6-leak filtering on every decrypted packet
type Server struct {
	cfg           striping.VPSRelayConfig
	psk           []byte
	cookies       *CookieManager
	limiter       *IPRateLimiter
	packetHandler PacketHandler

	mu       sync.RWMutex
	conn     *net.UDPConn
	closed   bool
	sessions map[uint64]*sessionState
	stopCh   chan struct{}
	stopOnce sync.Once

	// Atomic telemetry counters
	handshakesOK  atomic.Uint64
	cookiesIssued atomic.Uint64
	rateLimited   atomic.Uint64
	silentDropped atomic.Uint64
	replayDropped atomic.Uint64
	authDropped   atomic.Uint64
	ssrfBlocked   atomic.Uint64
	ipv6Blocked   atomic.Uint64
	keepalivesRx  atomic.Uint64
	dataRx        atomic.Uint64
	dataTx        atomic.Uint64
	natRoams      atomic.Uint64
}

// ServerOptions configures optional callbacks and rate limits for Server.
type ServerOptions struct {
	OnPacket        PacketHandler
	RateLimitBurst  int
	RateLimitPerSec float64
}

// NewServer validates cfg and constructs a Server ready to Start().
func NewServer(cfg striping.VPSRelayConfig, opts ServerOptions) (*Server, error) {
	if err := cfg.Validate(); err != nil {
		return nil, err
	}
	psk, err := hex.DecodeString(cfg.PSKHex)
	if err != nil || len(psk) != striping.PSKBytes {
		return nil, striping.ErrInvalidPSK
	}
	cm, err := NewCookieManager()
	if err != nil {
		return nil, err
	}
	return &Server{
		cfg:           cfg,
		psk:           psk,
		cookies:       cm,
		limiter:       NewIPRateLimiter(opts.RateLimitBurst, opts.RateLimitPerSec),
		packetHandler: opts.OnPacket,
		sessions:      make(map[uint64]*sessionState),
		stopCh:        make(chan struct{}),
	}, nil
}

// Start binds cfg.ListenAddr on UDP and starts processing packets. Returns the bound address.
func (s *Server) Start() (string, error) {
	udpAddr, err := net.ResolveUDPAddr("udp", s.cfg.ListenAddr)
	if err != nil {
		return "", fmt.Errorf("vpsrelay: resolve listenAddr: %w", err)
	}
	conn, err := net.ListenUDP("udp", udpAddr)
	if err != nil {
		return "", fmt.Errorf("vpsrelay: listen udp: %w", err)
	}
	_ = conn.SetReadBuffer(4 * 1024 * 1024)
	_ = conn.SetWriteBuffer(4 * 1024 * 1024)

	s.mu.Lock()
	if s.closed {
		s.mu.Unlock()
		_ = conn.Close()
		return "", errors.New("vpsrelay: server already closed")
	}
	s.conn = conn
	s.mu.Unlock()

	go s.readLoop(conn)
	go s.reorderFlushLoop()
	return conn.LocalAddr().String(), nil
}

// Addr returns the bound UDP listen address or empty string if not started.
func (s *Server) Addr() string {
	s.mu.RLock()
	defer s.mu.RUnlock()
	if s.conn == nil {
		return ""
	}
	return s.conn.LocalAddr().String()
}

// Close shuts down the UDP listener and clears active sessions.
func (s *Server) Close() error {
	s.stopOnce.Do(func() {
		close(s.stopCh)
	})
	s.mu.Lock()
	s.closed = true
	conn := s.conn
	s.conn = nil
	s.sessions = make(map[uint64]*sessionState)
	s.mu.Unlock()
	if conn != nil {
		return conn.Close()
	}
	return nil
}

// Stats returns a point-in-time snapshot of server counters.
func (s *Server) Stats() StatsSnapshot {
	s.mu.RLock()
	active := 0
	for _, sess := range s.sessions {
		sess.mu.RLock()
		if sess.authenticated {
			active++
		}
		sess.mu.RUnlock()
	}
	s.mu.RUnlock()

	return StatsSnapshot{
		HandshakesOK:   s.handshakesOK.Load(),
		CookiesIssued:  s.cookiesIssued.Load(),
		RateLimited:    s.rateLimited.Load(),
		SilentDropped:  s.silentDropped.Load(),
		ReplayDropped:  s.replayDropped.Load(),
		AuthDropped:    s.authDropped.Load(),
		SSRFBlocked:    s.ssrfBlocked.Load(),
		IPv6Blocked:    s.ipv6Blocked.Load(),
		KeepalivesRx:   s.keepalivesRx.Load(),
		DataRx:         s.dataRx.Load(),
		DataTx:         s.dataTx.Load(),
		NATRoams:       s.natRoams.Load(),
		ActiveSessions: active,
	}
}

// GetSessionInfo returns a snapshot of a session and its registered paths.
func (s *Server) GetSessionInfo(sessionID uint64) (SessionInfo, bool) {
	s.mu.RLock()
	sess, ok := s.sessions[sessionID]
	s.mu.RUnlock()
	if !ok {
		return SessionInfo{}, false
	}
	sess.mu.RLock()
	defer sess.mu.RUnlock()
	paths := make(map[uint16]PathEndpoint, len(sess.paths))
	for id, ep := range sess.paths {
		cp := *ep
		if ep.Addr != nil {
			addrCopy := *ep.Addr
			addrCopy.IP = append(net.IP(nil), ep.Addr.IP...)
			cp.Addr = &addrCopy
		}
		paths[id] = cp
	}
	return SessionInfo{
		SessionID:     sess.id,
		Authenticated: sess.authenticated,
		CreatedAt:     sess.createdAt,
		LastSeen:      sess.lastSeen,
		Paths:         paths,
	}, true
}

// SendDownlink encrypts ipv4Packet under sessionID's V2HKey and sends it to the latest endpoint of pathID.
func (s *Server) SendDownlink(sessionID uint64, pathID uint16, ipv4Packet []byte) error {
	s.mu.RLock()
	conn := s.conn
	sess, ok := s.sessions[sessionID]
	s.mu.RUnlock()
	if conn == nil {
		return errors.New("vpsrelay: server not running")
	}
	if !ok {
		return errors.New("vpsrelay: unknown session")
	}

	sess.mu.Lock()
	if !sess.authenticated {
		sess.mu.Unlock()
		return errors.New("vpsrelay: session not authenticated")
	}
	ep, hasPath := sess.paths[pathID]
	if !hasPath || ep.Addr == nil {
		sess.mu.Unlock()
		return fmt.Errorf("vpsrelay: unknown pathID %d for session %d", pathID, sessionID)
	}
	dstAddr := ep.Addr
	ep.PacketsTx++
	sess.mu.Unlock()

	sealed, _, err := sess.cipher.SealPacket(striping.FlagData, pathID, ipv4Packet)
	if err != nil {
		return err
	}
	if _, err := conn.WriteToUDP(sealed, dstAddr); err != nil {
		return err
	}
	s.dataTx.Add(1)
	return nil
}

// SetDownlinkPathMetrics configures StripingScheduler telemetry for a session path and updates
// the session's Uplink ReorderBuffer adaptive hold window T_hold (10-30ms).
func (s *Server) SetDownlinkPathMetrics(sessionID uint64, m striping.StripingPathMetrics) error {
	s.mu.RLock()
	sess, ok := s.sessions[sessionID]
	s.mu.RUnlock()
	if !ok {
		return errors.New("vpsrelay: unknown session")
	}
	now := time.Now()
	sess.downlinkSched.UpsertPath(m, now)
	if minRTT, maxRTT, maxJitter, ok := sess.downlinkSched.RTTStats(); ok {
		sess.uplinkReorder.UpdateNetworkStats(minRTT, maxRTT, maxJitter)
	}
	return nil
}

// SendDownlinkStriped selects the optimal downlink path via StripingScheduler (Layer 1 lowest-RTT,
// Layer 2 EDF + w_i + 90% DynamicTokenBucket), paces if required, and transmits the encrypted packet.
func (s *Server) SendDownlinkStriped(sessionID uint64, ipv4Packet []byte) (uint16, error) {
	s.mu.RLock()
	sess, ok := s.sessions[sessionID]
	s.mu.RUnlock()
	if !ok {
		return 0, errors.New("vpsrelay: unknown session")
	}

	sel, ok := sess.downlinkSched.SelectPath(ipv4Packet, time.Now())
	if !ok {
		// Fallback to any known path if metrics have not been populated yet.
		sess.mu.RLock()
		var fallbackID uint16
		found := false
		for pid := range sess.paths {
			fallbackID = pid
			found = true
			break
		}
		sess.mu.RUnlock()
		if !found {
			return 0, errors.New("vpsrelay: no downlink paths registered")
		}
		return fallbackID, s.SendDownlink(sessionID, fallbackID, ipv4Packet)
	}
	if sel.PaceWait > 0 {
		wait := sel.PaceWait
		if wait > 10*time.Millisecond {
			wait = 10 * time.Millisecond
		}
		paceSleep(wait)
	}
	return sel.PathID, s.SendDownlink(sessionID, sel.PathID, ipv4Packet)
}

// GetUplinkReorderStats returns the Adaptive Reordering Buffer telemetry for sessionID.
func (s *Server) GetUplinkReorderStats(sessionID uint64) (striping.ReorderStats, bool) {
	s.mu.RLock()
	sess, ok := s.sessions[sessionID]
	s.mu.RUnlock()
	if !ok {
		return striping.ReorderStats{}, false
	}
	return sess.uplinkReorder.Stats(), true
}

// GetDownlinkSchedulerSnapshot returns per-path striping telemetry for sessionID.
func (s *Server) GetDownlinkSchedulerSnapshot(sessionID uint64) ([]striping.StripingPathMetrics, bool) {
	s.mu.RLock()
	sess, ok := s.sessions[sessionID]
	s.mu.RUnlock()
	if !ok {
		return nil, false
	}
	return sess.downlinkSched.Snapshot(), true
}

func (s *Server) reorderFlushLoop() {
	ticker := time.NewTicker(2 * time.Millisecond)
	defer ticker.Stop()
	for {
		select {
		case <-s.stopCh:
			return
		case now := <-ticker.C:
			s.mu.RLock()
			if len(s.sessions) == 0 {
				s.mu.RUnlock()
				continue
			}
			list := make([]*sessionState, 0, len(s.sessions))
			for _, sess := range s.sessions {
				list = append(list, sess)
			}
			s.mu.RUnlock()

			for _, sess := range list {
				flushed := sess.uplinkReorder.FlushExpired(now)
				if len(flushed) > 0 && s.packetHandler != nil {
					for _, p := range flushed {
						s.packetHandler(sess.id, 0, p)
					}
				}
			}
		}
	}
}

func (s *Server) readLoop(conn *net.UDPConn) {
	buf := make([]byte, 2048)
	for {
		n, remote, err := conn.ReadFromUDP(buf)
		if err != nil {
			return
		}
		if n < striping.TotalOverhead {
			s.silentDropped.Add(1)
			continue
		}
		// Copy slice per packet to keep handling isolated and safe.
		pkt := make([]byte, n)
		copy(pkt, buf[:n])
		s.handleDatagram(conn, pkt, remote)
	}
}

func (s *Server) handleDatagram(conn *net.UDPConn, pkt []byte, remote *net.UDPAddr) {
	hdr, err := striping.DecodeHeader(pkt[:striping.HeaderSize])
	if err != nil {
		s.silentDropped.Add(1)
		return
	}

	// Pre-session handshake packets carry FlagControl with GlobalSeq == 0.
	if hdr.HasFlag(striping.FlagControl) && hdr.GlobalSeq == 0 {
		s.handleClientHello(conn, pkt, remote)
		return
	}

	// All other packets require an existing SessionID.
	s.mu.RLock()
	sess, ok := s.sessions[hdr.SessionID]
	s.mu.RUnlock()
	if !ok {
		s.silentDropped.Add(1)
		return
	}

	// Decrypt + authenticate + check 1024-bit replay window BEFORE mutating any path state!
	decHdr, plain, err := sess.cipher.OpenPacket(pkt)
	if err != nil {
		s.silentDropped.Add(1)
		if errors.Is(err, duocrypto.ErrReplayDuplicate) || errors.Is(err, duocrypto.ErrReplayTooOld) || errors.Is(err, duocrypto.ErrReplayZero) {
			s.replayDropped.Add(1)
		} else {
			s.authDropped.Add(1)
		}
		return
	}

	// Handle authenticated ClientFinish to activate the session.
	if decHdr.HasFlag(striping.FlagControl) {
		s.handleClientFinish(conn, sess, decHdr, plain, remote)
		return
	}

	// Require completed mutual authentication for Keepalive / Data / FEC.
	sess.mu.RLock()
	authed := sess.authenticated
	sess.mu.RUnlock()
	if !authed {
		s.silentDropped.Add(1)
		return
	}

	// Update/register PathID -> remote endpoint (supports multi-path + live 4G/5G NAT roaming).
	s.touchPathEndpoint(sess, decHdr.PathID, remote)

	if decHdr.HasFlag(striping.FlagKeepalive) {
		s.keepalivesRx.Add(1)
		if flushed := sess.uplinkReorder.MarkNonData(decHdr.GlobalSeq, time.Now()); len(flushed) > 0 && s.packetHandler != nil {
			for _, p := range flushed {
				s.packetHandler(sess.id, decHdr.PathID, p)
			}
		}
		// Echo keepalive payload back over the exact same path for RTT measurement.
		reply, _, err := sess.cipher.SealPacket(striping.FlagKeepalive, decHdr.PathID, plain)
		if err == nil {
			_, _ = conn.WriteToUDP(reply, remote)
		}
		return
	}

	if decHdr.HasFlag(striping.FlagData) {
		if err := ValidateDecryptedPacket(plain); err != nil {
			if errors.Is(err, ErrIPv6Blocked) {
				s.ipv6Blocked.Add(1)
			} else if errors.Is(err, ErrSSRFBlocked) {
				s.ssrfBlocked.Add(1)
			} else {
				s.silentDropped.Add(1)
			}
			// Bridge the filtered seq so valid subsequent packets are never stalled waiting for it.
			if flushed := sess.uplinkReorder.MarkNonData(decHdr.GlobalSeq, time.Now()); len(flushed) > 0 && s.packetHandler != nil {
				for _, p := range flushed {
					s.packetHandler(sess.id, decHdr.PathID, p)
				}
			}
			return
		}
		s.dataRx.Add(1)
		ready := sess.uplinkReorder.Insert(decHdr.GlobalSeq, plain, time.Now())
		if s.packetHandler != nil {
			for _, p := range ready {
				s.packetHandler(sess.id, decHdr.PathID, p)
			}
		}
		return
	}
}

func (s *Server) handleClientHello(conn *net.UDPConn, pkt []byte, remote *net.UDPAddr) {
	srcIP, ok := netip.AddrFromSlice(remote.IP)
	if !ok {
		s.silentDropped.Add(1)
		return
	}
	if !s.limiter.Allow(srcIP) {
		s.rateLimited.Add(1)
		s.silentDropped.Add(1)
		return
	}

	hdr, hello, err := striping.UnmarshalClientHello(s.psk, pkt)
	if err != nil {
		// Wrong PSK / malformed / scanner garbage -> silent drop (0 bytes sent).
		s.silentDropped.Add(1)
		return
	}

	// Enforce WireGuard-style Cookie Challenge to prevent spoofed-IP DDoS amplification.
	if !s.cookies.Verify(srcIP, hello.HostNonce, hello.Cookie) {
		cookie := s.cookies.Issue(srcIP, hello.HostNonce)
		var prefix [16]byte
		copy(prefix[:], hello.HostNonce[:16])
		reply, err := striping.MarshalCookieReply(s.psk, hdr.PathID, striping.CookieReplyPayload{
			Cookie:          cookie,
			HostNoncePrefix: prefix,
		})
		if err == nil {
			// Sanity guard: never send a reply larger than the received ClientHello.
			if len(reply) < len(pkt) {
				_, _ = conn.WriteToUDP(reply, remote)
				s.cookiesIssued.Add(1)
			}
		}
		return
	}

	// Cookie verified: prune stale unauthenticated sessions and check MaxClients.
	now := time.Now()
	s.mu.Lock()
	for id, existing := range s.sessions {
		existing.mu.RLock()
		stalePending := !existing.authenticated && now.Sub(existing.createdAt) > pendingSessionTTL
		existing.mu.RUnlock()
		if stalePending {
			delete(s.sessions, id)
		}
	}
	if len(s.sessions) >= s.cfg.MaxClients {
		s.mu.Unlock()
		s.silentDropped.Add(1)
		return
	}

	var sessionID uint64
	for {
		sid, err := striping.RandomUint64NonZero()
		if err != nil {
			s.mu.Unlock()
			return
		}
		if _, exists := s.sessions[sid]; !exists {
			sessionID = sid
			break
		}
	}

	vpsNonceBytes, err := striping.RandomBytes(striping.NonceSize)
	if err != nil {
		s.mu.Unlock()
		return
	}
	var vpsNonce [striping.NonceSize]byte
	copy(vpsNonce[:], vpsNonceBytes)

	keys, err := striping.DeriveVPSSessionKeys(s.psk, hello.HostNonce, vpsNonce, sessionID)
	if err != nil {
		s.mu.Unlock()
		return
	}
	cipher, err := striping.NewSessionCipher(sessionID, keys, false)
	if err != nil {
		s.mu.Unlock()
		return
	}

	serverProof := striping.ComputeHandshakeProof(keys.AuthKey, striping.HandshakeRoleVPS, sessionID, hello.HostNonce, vpsNonce)
	reply, err := striping.MarshalServerHello(s.psk, hdr.PathID, striping.ServerHelloPayload{
		SessionID:   sessionID,
		HostNonce:   hello.HostNonce,
		VPSNonce:    vpsNonce,
		ServerProof: serverProof,
	})
	if err != nil || len(reply) > len(pkt) {
		s.mu.Unlock()
		return
	}

	rcfg := striping.DefaultReorderConfig()
	if s.cfg.ReorderMinMs > 0 {
		rcfg.MinHold = time.Duration(s.cfg.ReorderMinMs) * time.Millisecond
	}
	if s.cfg.ReorderMaxMs >= s.cfg.ReorderMinMs && s.cfg.ReorderMaxMs > 0 {
		rcfg.MaxHold = time.Duration(s.cfg.ReorderMaxMs) * time.Millisecond
	}

	s.sessions[sessionID] = &sessionState{
		id:            sessionID,
		authenticated: false,
		cipher:        cipher,
		authKey:       keys.AuthKey,
		hostNonce:     hello.HostNonce,
		vpsNonce:      vpsNonce,
		createdAt:     now,
		lastSeen:      now,
		paths:         make(map[uint16]*PathEndpoint),
		uplinkReorder: striping.NewReorderBuffer(rcfg),
		downlinkSched: striping.NewStripingScheduler(striping.DefaultStripingSchedulerConfig()),
	}
	s.mu.Unlock()

	_, _ = conn.WriteToUDP(reply, remote)
}

func (s *Server) handleClientFinish(conn *net.UDPConn, sess *sessionState, hdr striping.Header, plain []byte, remote *net.UDPAddr) {
	fin, err := striping.DecodeClientFinishPlaintext(plain)
	if err != nil {
		s.silentDropped.Add(1)
		return
	}

	sess.mu.Lock()
	err = striping.VerifyHandshakeProof(sess.authKey, striping.HandshakeRoleHost, sess.id, sess.hostNonce, sess.vpsNonce, fin.ClientProof[:])
	if err != nil {
		sess.mu.Unlock()
		s.silentDropped.Add(1)
		s.authDropped.Add(1)
		return
	}
	firstAuth := !sess.authenticated
	sess.authenticated = true
	sess.lastSeen = time.Now()
	sess.mu.Unlock()

	if firstAuth {
		s.handshakesOK.Add(1)
	}
	s.touchPathEndpoint(sess, hdr.PathID, remote)

	// Send authenticated Keepalive ack so Host confirms session activation.
	ack, _, err := sess.cipher.SealPacket(striping.FlagKeepalive, hdr.PathID, []byte("OK"))
	if err == nil {
		_, _ = conn.WriteToUDP(ack, remote)
	}
}

func (s *Server) touchPathEndpoint(sess *sessionState, pathID uint16, remote *net.UDPAddr) {
	now := time.Now()
	addrCopy := &net.UDPAddr{
		IP:   append(net.IP(nil), remote.IP...),
		Port: remote.Port,
		Zone: remote.Zone,
	}

	sess.mu.Lock()
	defer sess.mu.Unlock()
	sess.lastSeen = now
	ep, exists := sess.paths[pathID]
	if !exists {
		sess.paths[pathID] = &PathEndpoint{
			PathID:    pathID,
			Addr:      addrCopy,
			LastSeen:  now,
			PacketsRx: 1,
		}
		return
	}
	ep.LastSeen = now
	ep.PacketsRx++
	if ep.Addr == nil || !ep.Addr.IP.Equal(addrCopy.IP) || ep.Addr.Port != addrCopy.Port {
		ep.Addr = addrCopy
		ep.RoamCount++
		s.natRoams.Add(1)
	}
}
