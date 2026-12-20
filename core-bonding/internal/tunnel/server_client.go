package tunnel

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"sync"

	duocrypto "github.com/doanlongarx/duo-remote/core-bonding/internal/crypto"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/socks"
)

// WorkerSession represents one authenticated Worker actively connected into Host.
type WorkerSession struct {
	WorkerID   string
	Meta       WorkerMetadata
	RemoteAddr string
	Mux        *MuxSession
}

// DialTCP opens a multiplexed stream to this Worker and executes SOCKS5 TCP CONNECT.
func (w *WorkerSession) DialTCP(host string, port uint16) (io.ReadWriteCloser, error) {
	st, err := w.Mux.OpenStream()
	if err != nil {
		return nil, err
	}
	return socks.ClientConnect(st, host, port)
}

// AssociateUDP opens a multiplexed stream to this Worker and executes SOCKS5 UDP ASSOCIATE.
func (w *WorkerSession) AssociateUDP() (*socks.UDPRelayConn, error) {
	st, err := w.Mux.OpenStream()
	if err != nil {
		return nil, err
	}
	return socks.ClientUDPAssociate(st)
}

// HostServer listens for inbound authenticated Worker->Host multiplexed tunnels.
// Host NEVER connects back into Worker.
type HostServer struct {
	lookup      SecretLookup
	listener    net.Listener
	mu          sync.RWMutex
	workers     map[string]*WorkerSession
	onConnected func(*WorkerSession)
	onLost      func(workerID string)
}

// NewHostServer creates a Host tunnel listener backed by SecretLookup (TrustStore).
func NewHostServer(lookup SecretLookup) *HostServer {
	return &HostServer{
		lookup:  lookup,
		workers: make(map[string]*WorkerSession),
	}
}

// SetCallbacks registers optional lifecycle notifications.
func (h *HostServer) SetCallbacks(onConnected func(*WorkerSession), onLost func(string)) {
	h.mu.Lock()
	h.onConnected = onConnected
	h.onLost = onLost
	h.mu.Unlock()
}

// Start binds listenAddr (e.g. "0.0.0.0:19846" or "127.0.0.1:0") and accepts Worker tunnels.
func (h *HostServer) Start(listenAddr string) (string, error) {
	ln, err := net.Listen("tcp", listenAddr)
	if err != nil {
		return "", err
	}
	h.mu.Lock()
	h.listener = ln
	h.mu.Unlock()

	go h.acceptLoop(ln)
	return ln.Addr().String(), nil
}

// Addr returns the bound listen address or empty string if stopped.
func (h *HostServer) Addr() string {
	h.mu.RLock()
	defer h.mu.RUnlock()
	if h.listener == nil {
		return ""
	}
	return h.listener.Addr().String()
}

// GetWorker returns an active authenticated WorkerSession by workerID.
func (h *HostServer) GetWorker(workerID string) (*WorkerSession, bool) {
	h.mu.RLock()
	defer h.mu.RUnlock()
	w, ok := h.workers[workerID]
	return w, ok
}

// ListWorkerIDs returns all currently connected Worker IDs.
func (h *HostServer) ListWorkerIDs() []string {
	h.mu.RLock()
	defer h.mu.RUnlock()
	out := make([]string, 0, len(h.workers))
	for id := range h.workers {
		out = append(out, id)
	}
	return out
}

// Close shuts down the listener and disconnects all active Workers.
func (h *HostServer) Close() error {
	h.mu.Lock()
	ln := h.listener
	h.listener = nil
	ws := make([]*WorkerSession, 0, len(h.workers))
	for _, w := range h.workers {
		ws = append(ws, w)
	}
	h.workers = make(map[string]*WorkerSession)
	h.mu.Unlock()

	for _, w := range ws {
		_ = w.Mux.Close()
	}
	if ln != nil {
		return ln.Close()
	}
	return nil
}

func (h *HostServer) acceptLoop(ln net.Listener) {
	for {
		conn, err := ln.Accept()
		if err != nil {
			return
		}
		if tc, ok := conn.(*net.TCPConn); ok {
			_ = tc.SetNoDelay(true)
			_ = tc.SetKeepAlive(true)
		}
		go h.serveWorkerConn(conn)
	}
}

func (h *HostServer) serveWorkerConn(conn net.Conn) {
	res, err := HandshakeHost(conn, h.lookup)
	if err != nil {
		_ = conn.Close()
		return
	}
	mux := NewMuxSession(duocrypto.NewFramedTransport(conn, res.Channel), true)
	ws := &WorkerSession{
		WorkerID:   res.WorkerID,
		Meta:       res.Meta,
		RemoteAddr: conn.RemoteAddr().String(),
		Mux:        mux,
	}

	h.mu.Lock()
	if prev, ok := h.workers[res.WorkerID]; ok {
		_ = prev.Mux.Close()
	}
	h.workers[res.WorkerID] = ws
	cbConn := h.onConnected
	cbLost := h.onLost
	h.mu.Unlock()

	if cbConn != nil {
		cbConn(ws)
	}

	<-mux.Done()

	h.mu.Lock()
	if cur, ok := h.workers[res.WorkerID]; ok && cur == ws {
		delete(h.workers, res.WorkerID)
	}
	h.mu.Unlock()

	if cbLost != nil {
		cbLost(res.WorkerID)
	}
}

// WorkerClient initiates an outbound authenticated tunnel to Host and serves in-tunnel SOCKS5
// strictly over Host-opened multiplexed streams (ZERO listening ports opened on Worker).
type WorkerClient struct {
	WorkerID      string
	Meta          WorkerMetadata
	PairingSecret []byte
	SocksServer   *socks.Server
	DialHost      func(ctx context.Context, addr string) (net.Conn, error)

	mu   sync.Mutex
	mux  *MuxSession
}

// Connect dials Host outbound, completes HKDF+AEAD mutual auth, and begins serving SOCKS5 streams.
func (w *WorkerClient) Connect(ctx context.Context, hostAddr string) error {
	if w.WorkerID == "" {
		return errors.New("empty WorkerID")
	}
	if len(w.PairingSecret) < duocrypto.SecretSize {
		return duocrypto.ErrInvalidSecret
	}
	dialFn := w.DialHost
	if dialFn == nil {
		d := &net.Dialer{Timeout: HandshakeTimeout}
		dialFn = func(c context.Context, a string) (net.Conn, error) {
			return d.DialContext(c, "tcp", a)
		}
	}
	conn, err := dialFn(ctx, hostAddr)
	if err != nil {
		return fmt.Errorf("dial host %s: %w", hostAddr, err)
	}
	if tc, ok := conn.(*net.TCPConn); ok {
		_ = tc.SetNoDelay(true)
		_ = tc.SetKeepAlive(true)
	}

	res, err := HandshakeWorker(conn, w.WorkerID, w.Meta, w.PairingSecret)
	if err != nil {
		_ = conn.Close()
		return err
	}

	srv := w.SocksServer
	if srv == nil {
		srv = socks.NewServer()
	}

	mux := NewMuxSession(duocrypto.NewFramedTransport(conn, res.Channel), false)
	w.mu.Lock()
	if w.mux != nil {
		_ = w.mux.Close()
	}
	w.mux = mux
	w.mu.Unlock()

	go w.acceptStreamsLoop(ctx, mux, srv)
	return nil
}

// Mux returns the active multiplexed session (for control/ping telemetry).
func (w *WorkerClient) Mux() *MuxSession {
	w.mu.Lock()
	defer w.mu.Unlock()
	return w.mux
}

// Close disconnects the Worker from Host.
func (w *WorkerClient) Close() error {
	w.mu.Lock()
	m := w.mux
	w.mux = nil
	w.mu.Unlock()
	if m != nil {
		return m.Close()
	}
	return nil
}

func (w *WorkerClient) acceptStreamsLoop(ctx context.Context, mux *MuxSession, srv *socks.Server) {
	for {
		st, err := mux.AcceptStream(ctx)
		if err != nil {
			return
		}
		go func(stream *MuxStream) {
			_ = srv.ServeStream(ctx, stream)
		}(st)
	}
}
