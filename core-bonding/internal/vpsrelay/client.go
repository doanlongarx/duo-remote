package vpsrelay

import (
	"context"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"fmt"
	"net"
	"sync"
	"sync/atomic"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/netif"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/striping"
)

// DownlinkHandler receives authenticated, decrypted IPv4 packets returned from duo-vps-relay.
type DownlinkHandler func(pathID uint16, seq uint64, ipv4Packet []byte)

// ClientPath represents one Host-side path (Path 0 = Local Path direct to VPS, Path 1..N = Worker Raw UDP Forwarder).
type ClientPath struct {
	PathID        uint16
	NextHop       *net.UDPAddr
	Conn          *net.UDPConn
	LastRTTMs     atomic.Int64 // stored in microseconds for precision; helper converts to ms
	KeepalivesRx  atomic.Uint64
	PacketsTx     atomic.Uint64
	PacketsRx     atomic.Uint64
}

// HostClientOptions configures a Host-side encrypted multi-path VPS tunnel client.
type HostClientOptions struct {
	PSKHex           string
	HandshakeTimeout time.Duration
	OnDownlink       DownlinkHandler
}

// HostClient manages the Host<->VPS HKDF+Cookie handshake, AEAD session cipher,
// multi-path registration (Local Path + N Worker Forwarders), and periodic keepalives.
type HostClient struct {
	psk              []byte
	handshakeTimeout time.Duration
	onDownlink       DownlinkHandler

	mu        sync.RWMutex
	sessionID uint64
	cipher    *striping.SessionCipher
	paths     map[uint16]*ClientPath
	closed    bool

	uplinkSched     *striping.StripingScheduler
	downlinkReorder *striping.ReorderBuffer

	keepaliveStop chan struct{}
	keepaliveOnce sync.Once

	// Channel used to wake up WaitForPathKeepalive callers during registration/tests.
	kaNotifyMu sync.Mutex
	kaWaiters  map[uint16]chan time.Duration
}

// NewHostClient constructs an unconnected HostClient.
func NewHostClient(opts HostClientOptions) (*HostClient, error) {
	psk, err := hex.DecodeString(opts.PSKHex)
	if err != nil || len(psk) != striping.PSKBytes {
		return nil, striping.ErrInvalidPSK
	}
	timeout := opts.HandshakeTimeout
	if timeout <= 0 {
		timeout = 5 * time.Second
	}
	return &HostClient{
		psk:              psk,
		handshakeTimeout: timeout,
		onDownlink:       opts.OnDownlink,
		paths:            make(map[uint16]*ClientPath),
		uplinkSched:      striping.NewStripingScheduler(striping.DefaultStripingSchedulerConfig()),
		downlinkReorder:  striping.NewReorderBuffer(striping.DefaultReorderConfig()),
		keepaliveStop:    make(chan struct{}),
		kaWaiters:        make(map[uint16]chan time.Duration),
	}, nil
}

// Connect performs the full 2-round-trip HKDF + Cookie Challenge + Mutual Auth handshake
// over the primary path (typically PathID 0 = Host Local Path direct to VPS).
func (c *HostClient) Connect(primaryPathID uint16, nextHopAddr string, localIfIndex int, fdBinder netif.FdBinder) (uint64, error) {
	conn, dst, err := openBoundUDP(nextHopAddr, localIfIndex, fdBinder)
	if err != nil {
		return 0, err
	}

	nonceBytes, err := striping.RandomBytes(striping.NonceSize)
	if err != nil {
		_ = conn.Close()
		return 0, err
	}
	var hostNonce [striping.NonceSize]byte
	copy(hostNonce[:], nonceBytes)

	deadline := time.Now().Add(c.handshakeTimeout)
	_ = conn.SetReadDeadline(deadline)

	// Step 1: Send ClientHello without cookie -> expect CookieReply (or ServerHello).
	hello1, err := striping.MarshalClientHello(c.psk, primaryPathID, striping.ClientHelloPayload{
		HostNonce: hostNonce,
	})
	if err != nil {
		_ = conn.Close()
		return 0, err
	}
	if _, err := conn.WriteToUDP(hello1, dst); err != nil {
		_ = conn.Close()
		return 0, fmt.Errorf("vpsrelay: send ClientHello #1: %w", err)
	}

	buf := make([]byte, 2048)
	var serverHello striping.ServerHelloPayload
	gotServerHello := false

	for attempts := 0; attempts < 3 && !gotServerHello; attempts++ {
		n, _, err := conn.ReadFromUDP(buf)
		if err != nil {
			_ = conn.Close()
			return 0, fmt.Errorf("vpsrelay: handshake read: %w", err)
		}
		pkt := buf[:n]

		// Case A: VPS issued a CookieReply -> immediately retry ClientHello with the cookie.
		if _, cookieReply, err := striping.UnmarshalCookieReply(c.psk, pkt); err == nil {
			if string(cookieReply.HostNoncePrefix[:]) != string(hostNonce[:16]) {
				continue
			}
			hello2, err := striping.MarshalClientHello(c.psk, primaryPathID, striping.ClientHelloPayload{
				HostNonce: hostNonce,
				Cookie:    cookieReply.Cookie,
			})
			if err != nil {
				_ = conn.Close()
				return 0, err
			}
			if _, err := conn.WriteToUDP(hello2, dst); err != nil {
				_ = conn.Close()
				return 0, fmt.Errorf("vpsrelay: send ClientHello #2 (with cookie): %w", err)
			}
			continue
		}

		// Case B: VPS returned ServerHello with SessionID + VPSNonce + ServerProof.
		if _, sh, err := striping.UnmarshalServerHello(c.psk, pkt); err == nil {
			if sh.HostNonce != hostNonce {
				continue
			}
			serverHello = sh
			gotServerHello = true
			break
		}
	}

	if !gotServerHello {
		_ = conn.Close()
		return 0, errors.New("vpsrelay: handshake did not receive valid ServerHello")
	}

	// Step 2: Derive HKDF-SHA256 session keys & verify ServerProof.
	keys, err := striping.DeriveVPSSessionKeys(c.psk, hostNonce, serverHello.VPSNonce, serverHello.SessionID)
	if err != nil {
		_ = conn.Close()
		return 0, err
	}
	if err := striping.VerifyHandshakeProof(keys.AuthKey, striping.HandshakeRoleVPS, serverHello.SessionID, hostNonce, serverHello.VPSNonce, serverHello.ServerProof[:]); err != nil {
		_ = conn.Close()
		return 0, fmt.Errorf("vpsrelay: server proof failed: %w", err)
	}

	cipher, err := striping.NewSessionCipher(serverHello.SessionID, keys, true)
	if err != nil {
		_ = conn.Close()
		return 0, err
	}

	// Step 3: Send AEAD-encrypted ClientFinish carrying ClientProof.
	clientProof := striping.ComputeHandshakeProof(keys.AuthKey, striping.HandshakeRoleHost, serverHello.SessionID, hostNonce, serverHello.VPSNonce)
	finPlain := striping.EncodeClientFinishPlaintext(striping.ClientFinishPayload{ClientProof: clientProof})
	finPkt, _, err := cipher.SealPacket(striping.FlagControl, primaryPathID, finPlain)
	if err != nil {
		_ = conn.Close()
		return 0, err
	}
	if _, err := conn.WriteToUDP(finPkt, dst); err != nil {
		_ = conn.Close()
		return 0, fmt.Errorf("vpsrelay: send ClientFinish: %w", err)
	}

	// Step 4: Wait for VPS authenticated Keepalive ACK.
	n, _, err := conn.ReadFromUDP(buf)
	if err != nil {
		_ = conn.Close()
		return 0, fmt.Errorf("vpsrelay: wait handshake ack: %w", err)
	}
	ackHdr, _, err := cipher.OpenPacket(buf[:n])
	if err != nil || !ackHdr.HasFlag(striping.FlagKeepalive) {
		_ = conn.Close()
		return 0, fmt.Errorf("vpsrelay: invalid handshake ack: %w", err)
	}

	// Clear read deadline and start normal receive loop.
	_ = conn.SetReadDeadline(time.Time{})

	cp := &ClientPath{
		PathID:  primaryPathID,
		NextHop: dst,
		Conn:    conn,
	}
	c.mu.Lock()
	c.sessionID = serverHello.SessionID
	c.cipher = cipher
	c.paths[primaryPathID] = cp
	c.mu.Unlock()

	go c.pathReadLoop(cp)
	go c.reorderFlushLoop()
	return serverHello.SessionID, nil
}

// AddPath attaches an additional path (e.g., Worker Raw UDP Forwarder LAN endpoint) to the active SessionID
// and sends an encrypted Keepalive so duo-vps-relay registers the path endpoint immediately.
func (c *HostClient) AddPath(pathID uint16, nextHopAddr string, localIfIndex int, fdBinder netif.FdBinder) error {
	c.mu.RLock()
	if c.closed || c.cipher == nil {
		c.mu.RUnlock()
		return errors.New("vpsrelay: client not connected")
	}
	c.mu.RUnlock()

	conn, dst, err := openBoundUDP(nextHopAddr, localIfIndex, fdBinder)
	if err != nil {
		return err
	}

	cp := &ClientPath{
		PathID:  pathID,
		NextHop: dst,
		Conn:    conn,
	}

	c.mu.Lock()
	if old, exists := c.paths[pathID]; exists && old.Conn != nil {
		_ = old.Conn.Close()
	}
	c.paths[pathID] = cp
	c.mu.Unlock()

	go c.pathReadLoop(cp)
	return c.SendKeepalive(pathID)
}

// SendKeepalive sends an authenticated Keepalive carrying an 8-byte nanosecond timestamp over pathID.
func (c *HostClient) SendKeepalive(pathID uint16) error {
	c.mu.RLock()
	cipher := c.cipher
	cp, ok := c.paths[pathID]
	c.mu.RUnlock()
	if cipher == nil || !ok {
		return fmt.Errorf("vpsrelay: unknown pathID %d", pathID)
	}
	var ts [8]byte
	binary.BigEndian.PutUint64(ts[:], uint64(time.Now().UnixNano()))
	pkt, _, err := cipher.SealPacket(striping.FlagKeepalive, pathID, ts[:])
	if err != nil {
		return err
	}
	if _, err := cp.Conn.WriteToUDP(pkt, cp.NextHop); err != nil {
		return err
	}
	cp.PacketsTx.Add(1)
	return nil
}

// SendKeepaliveAndWait sends an authenticated Keepalive on pathID and waits for the VPS echo, returning measured RTT.
func (c *HostClient) SendKeepaliveAndWait(pathID uint16, timeout time.Duration) (time.Duration, error) {
	ch := make(chan time.Duration, 1)
	c.kaNotifyMu.Lock()
	c.kaWaiters[pathID] = ch
	c.kaNotifyMu.Unlock()
	defer func() {
		c.kaNotifyMu.Lock()
		if c.kaWaiters[pathID] == ch {
			delete(c.kaWaiters, pathID)
		}
		c.kaNotifyMu.Unlock()
	}()

	if err := c.SendKeepalive(pathID); err != nil {
		return 0, err
	}
	select {
	case rtt := <-ch:
		return rtt, nil
	case <-time.After(timeout):
		return 0, fmt.Errorf("vpsrelay: keepalive timeout on path %d", pathID)
	}
}

// StartKeepalives launches a periodic keepalive loop across all registered paths (default 15s for 4G/5G NAT).
func (c *HostClient) StartKeepalives(interval time.Duration) {
	if interval <= 0 {
		interval = DefaultKeepaliveInterval
	}
	go func() {
		ticker := time.NewTicker(interval)
		defer ticker.Stop()
		for {
			select {
			case <-c.keepaliveStop:
				return
			case <-ticker.C:
				c.mu.RLock()
				ids := make([]uint16, 0, len(c.paths))
				for id := range c.paths {
					ids = append(ids, id)
				}
				c.mu.RUnlock()
				for _, id := range ids {
					_ = c.SendKeepalive(id)
				}
			}
		}
	}()
}

// SendPacket encrypts ipv4Packet with H2VKey and sends it over pathID.
func (c *HostClient) SendPacket(pathID uint16, ipv4Packet []byte) (uint64, error) {
	c.mu.RLock()
	cipher := c.cipher
	cp, ok := c.paths[pathID]
	c.mu.RUnlock()
	if cipher == nil || !ok {
		return 0, fmt.Errorf("vpsrelay: path %d not available", pathID)
	}
	pkt, seq, err := cipher.SealPacket(striping.FlagData, pathID, ipv4Packet)
	if err != nil {
		return 0, err
	}
	if _, err := cp.Conn.WriteToUDP(pkt, cp.NextHop); err != nil {
		return 0, err
	}
	cp.PacketsTx.Add(1)
	return seq, nil
}

// SetPathMetrics configures StripingScheduler telemetry for pathID and updates
// the Downlink Adaptive Reordering Buffer window T_hold (10-30ms).
func (c *HostClient) SetPathMetrics(m striping.StripingPathMetrics) {
	c.uplinkSched.UpsertPath(m, time.Now())
	if minRTT, maxRTT, maxJitter, ok := c.uplinkSched.RTTStats(); ok {
		c.downlinkReorder.UpdateNetworkStats(minRTT, maxRTT, maxJitter)
	}
}

// SendPacketStriped classifies ipv4Packet (Layer 1 lowest-RTT vs Layer 2 EDF + w_i + 90% TokenBucket),
// paces smoothly if required, and sends it encrypted over the selected PathID.
func (c *HostClient) SendPacketStriped(ipv4Packet []byte) (uint16, uint64, error) {
	sel, ok := c.uplinkSched.SelectPath(ipv4Packet, time.Now())
	if !ok {
		return 0, 0, errors.New("vpsrelay: no active striping paths")
	}
	if sel.PaceWait > 0 {
		wait := sel.PaceWait
		if wait > 10*time.Millisecond {
			wait = 10 * time.Millisecond
		}
		paceSleep(wait)
	}
	seq, err := c.SendPacket(sel.PathID, ipv4Packet)
	return sel.PathID, seq, err
}

func paceSleep(d time.Duration) {
	if d <= 0 {
		return
	}
	deadline := time.Now().Add(d)
	if d > 2*time.Millisecond {
		time.Sleep(d - time.Millisecond)
	}
	for time.Now().Before(deadline) {
		time.Sleep(250 * time.Microsecond)
	}
}

// UplinkSchedulerSnapshot returns per-path striping telemetry.
func (c *HostClient) UplinkSchedulerSnapshot() []striping.StripingPathMetrics {
	return c.uplinkSched.Snapshot()
}

// DownlinkReorderStats returns the Host-side Adaptive Reordering Buffer telemetry.
func (c *HostClient) DownlinkReorderStats() striping.ReorderStats {
	return c.downlinkReorder.Stats()
}

func (c *HostClient) reorderFlushLoop() {
	ticker := time.NewTicker(2 * time.Millisecond)
	defer ticker.Stop()
	for {
		select {
		case <-c.keepaliveStop:
			return
		case now := <-ticker.C:
			flushed := c.downlinkReorder.FlushExpired(now)
			if len(flushed) > 0 && c.onDownlink != nil {
				for _, p := range flushed {
					c.onDownlink(0, 0, p)
				}
			}
		}
	}
}

// SendRawSealedPacket transmits an already-sealed wire packet on pathID (helper for replay/tamper security tests).
func (c *HostClient) SendRawSealedPacket(pathID uint16, raw []byte) error {
	c.mu.RLock()
	cp, ok := c.paths[pathID]
	c.mu.RUnlock()
	if !ok {
		return fmt.Errorf("vpsrelay: path %d not available", pathID)
	}
	_, err := cp.Conn.WriteToUDP(raw, cp.NextHop)
	return err
}

// SealDataPacket produces an encrypted wire packet without transmitting it (useful for security tests).
func (c *HostClient) SealDataPacket(pathID uint16, ipv4Packet []byte) ([]byte, uint64, error) {
	c.mu.RLock()
	cipher := c.cipher
	c.mu.RUnlock()
	if cipher == nil {
		return nil, 0, errors.New("vpsrelay: client not connected")
	}
	return cipher.SealPacket(striping.FlagData, pathID, ipv4Packet)
}

// SessionID returns the active 64-bit SessionID assigned by duo-vps-relay.
func (c *HostClient) SessionID() uint64 {
	c.mu.RLock()
	defer c.mu.RUnlock()
	return c.sessionID
}

// PathKeepalivesRx returns the number of keepalive echoes received on pathID.
func (c *HostClient) PathKeepalivesRx(pathID uint16) uint64 {
	c.mu.RLock()
	cp, ok := c.paths[pathID]
	c.mu.RUnlock()
	if !ok {
		return 0
	}
	return cp.KeepalivesRx.Load()
}

// Close shuts down all path sockets and stops keepalives.
func (c *HostClient) Close() error {
	c.keepaliveOnce.Do(func() {
		close(c.keepaliveStop)
	})
	c.mu.Lock()
	c.closed = true
	conns := make([]*net.UDPConn, 0, len(c.paths))
	for _, cp := range c.paths {
		if cp.Conn != nil {
			conns = append(conns, cp.Conn)
		}
	}
	c.paths = make(map[uint16]*ClientPath)
	c.mu.Unlock()
	for _, conn := range conns {
		_ = conn.Close()
	}
	return nil
}

func (c *HostClient) pathReadLoop(cp *ClientPath) {
	buf := make([]byte, 2048)
	for {
		n, _, err := cp.Conn.ReadFromUDP(buf)
		if err != nil {
			return
		}
		c.mu.RLock()
		cipher := c.cipher
		c.mu.RUnlock()
		if cipher == nil {
			continue
		}
		hdr, plain, err := cipher.OpenPacket(buf[:n])
		if err != nil {
			// Silent drop on tampered/replayed downlink datagrams.
			continue
		}
		cp.PacketsRx.Add(1)

		if hdr.HasFlag(striping.FlagKeepalive) {
			cp.KeepalivesRx.Add(1)
			var rtt time.Duration
			if len(plain) == 8 {
				sentNs := int64(binary.BigEndian.Uint64(plain))
				if d := time.Since(time.Unix(0, sentNs)); d >= 0 && d < 30*time.Second {
					rtt = d
					cp.LastRTTMs.Store(d.Microseconds())
					c.uplinkSched.UpdatePathRTT(hdr.PathID, float64(d.Microseconds())/1000.0, time.Now())
					if minRTT, maxRTT, maxJitter, ok := c.uplinkSched.RTTStats(); ok {
						c.downlinkReorder.UpdateNetworkStats(minRTT, maxRTT, maxJitter)
					}
				}
			}
			if flushed := c.downlinkReorder.MarkNonData(hdr.GlobalSeq, time.Now()); len(flushed) > 0 && c.onDownlink != nil {
				for _, p := range flushed {
					c.onDownlink(hdr.PathID, hdr.GlobalSeq, p)
				}
			}
			c.kaNotifyMu.Lock()
			if ch, ok := c.kaWaiters[hdr.PathID]; ok {
				select {
				case ch <- rtt:
				default:
				}
			}
			c.kaNotifyMu.Unlock()
			continue
		}

		if hdr.HasFlag(striping.FlagData) {
			ready := c.downlinkReorder.Insert(hdr.GlobalSeq, plain, time.Now())
			if c.onDownlink != nil {
				for _, p := range ready {
					c.onDownlink(hdr.PathID, hdr.GlobalSeq, p)
				}
			}
		}
	}
}

func openBoundUDP(nextHopAddr string, localIfIndex int, fdBinder netif.FdBinder) (*net.UDPConn, *net.UDPAddr, error) {
	dst, err := net.ResolveUDPAddr("udp", nextHopAddr)
	if err != nil {
		return nil, nil, fmt.Errorf("vpsrelay: resolve nextHop %q: %w", nextHopAddr, err)
	}
	bindAddr := "0.0.0.0:0"
	if dst.IP != nil && dst.IP.IsLoopback() {
		bindAddr = "127.0.0.1:0"
	}
	lc := netif.NewBoundListenConfig(localIfIndex, fdBinder)
	pc, err := lc.ListenPacket(context.Background(), "udp4", bindAddr)
	if err != nil {
		return nil, nil, fmt.Errorf("vpsrelay: bind udp socket: %w", err)
	}
	conn, ok := pc.(*net.UDPConn)
	if !ok {
		_ = pc.Close()
		return nil, nil, errors.New("vpsrelay: packet conn is not *net.UDPConn")
	}
	_ = conn.SetReadBuffer(4 * 1024 * 1024)
	_ = conn.SetWriteBuffer(4 * 1024 * 1024)
	return conn, dst, nil
}
