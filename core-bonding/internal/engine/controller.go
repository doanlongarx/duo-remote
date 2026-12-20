package engine

import (
	"context"
	"encoding/hex"
	"encoding/json"
	"errors"
	"sync"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
	duocrypto "github.com/doanlongarx/duo-remote/core-bonding/internal/crypto"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/pairing"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/tunnel"
)

// Controller manages Milestone 1 Pairing TrustStore + Host/Worker multiplexed tunnels.
// Strictly contains NO Wintun, NO VpnService, and NO routing table mutations.
type Controller struct {
	mu           sync.Mutex
	store        *pairing.TrustStore
	hostServer   *tunnel.HostServer
	workerClient *tunnel.WorkerClient
	workerCancel context.CancelFunc
	role         string // "idle" | "host" | "worker"
}

var defaultController = &Controller{role: "idle"}

// DefaultController returns the process-wide Milestone 1 engine controller.
func DefaultController() *Controller {
	return defaultController
}

func (c *Controller) ensureStoreLocked() (*pairing.TrustStore, error) {
	if c.store == nil {
		st, err := pairing.NewTrustStore("")
		if err != nil {
			return nil, err
		}
		c.store = st
	}
	return c.store, nil
}

// InitTrustStore loads or creates a persistent TrustStore at filePath.
func (c *Controller) InitTrustStore(filePath string) error {
	st, err := pairing.NewTrustStore(filePath)
	if err != nil {
		return err
	}
	c.mu.Lock()
	c.store = st
	c.mu.Unlock()
	return nil
}

// ApprovePeer stores/generates a 32-byte pairingSecret for an approved peer.
func (c *Controller) ApprovePeer(peerID, deviceName, osName, method, secretHex string) (pairing.PairedPeer, error) {
	c.mu.Lock()
	st, err := c.ensureStoreLocked()
	c.mu.Unlock()
	if err != nil {
		return pairing.PairedPeer{}, err
	}
	return st.ApprovePeer(peerID, deviceName, osName, method, secretHex)
}

// CreateQRFallback generates a short-lived fallback QR pairing payload.
func (c *Controller) CreateQRFallback(hostIP string, port int, hostID, hostName string, ttlSec int) (pairing.QRFallbackPayload, error) {
	c.mu.Lock()
	st, err := c.ensureStoreLocked()
	c.mu.Unlock()
	if err != nil {
		return pairing.QRFallbackPayload{}, err
	}
	return st.CreateQRFallback(hostIP, port, hostID, hostName, time.Duration(ttlSec)*time.Second)
}

// RedeemQR validates a fallback QR token and approves the Worker peer.
func (c *Controller) RedeemQR(tokenID, peerID, deviceName, osName string) (pairing.PairedPeer, error) {
	c.mu.Lock()
	st, err := c.ensureStoreLocked()
	c.mu.Unlock()
	if err != nil {
		return pairing.PairedPeer{}, err
	}
	return st.RedeemQR(tokenID, peerID, deviceName, osName)
}

// RevokePeer removes a paired peer and disconnects it if currently connected.
func (c *Controller) RevokePeer(peerID string) error {
	c.mu.Lock()
	st, err := c.ensureStoreLocked()
	hs := c.hostServer
	c.mu.Unlock()
	if err != nil {
		return err
	}
	if err := st.RevokePeer(peerID); err != nil {
		return err
	}
	if hs != nil {
		if ws, ok := hs.GetWorker(peerID); ok {
			_ = ws.Mux.Close()
		}
	}
	return nil
}

// ListPairedPeersJSON returns all trusted peers (without leaking raw secrets).
func (c *Controller) ListPairedPeersJSON() string {
	c.mu.Lock()
	st := c.store
	c.mu.Unlock()
	type redacted struct {
		PeerID     string `json:"peerId"`
		DeviceName string `json:"deviceName"`
		OS         string `json:"os"`
		PairedAtMs int64  `json:"pairedAtMs"`
		Method     string `json:"method"`
	}
	out := []redacted{}
	if st != nil {
		for _, p := range st.ListPeers() {
			out = append(out, redacted{
				PeerID:     p.PeerID,
				DeviceName: p.DeviceName,
				OS:         p.OS,
				PairedAtMs: p.PairedAtMs,
				Method:     p.Method,
			})
		}
	}
	b, _ := json.Marshal(out)
	return string(b)
}

// StartHostTunnel starts listening for inbound Worker->Host AEAD multiplexed tunnels.
// Requires explicit enable (feature flag or explicit test flag).
func (c *Controller) StartHostTunnel(listenAddr string, allowWhenFlagOff bool) (string, error) {
	if !allowWhenFlagOff && !config.IsFlagEnabledFromEnv() {
		return "", errors.New("DUO_ADAPTIVE_BONDING_ENABLED is false")
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	st, err := c.ensureStoreLocked()
	if err != nil {
		return "", err
	}
	if c.hostServer != nil {
		return c.hostServer.Addr(), nil
	}
	if listenAddr == "" {
		listenAddr = "0.0.0.0:19846"
	}
	hs := tunnel.NewHostServer(st.GetSecret)
	bound, err := hs.Start(listenAddr)
	if err != nil {
		return "", err
	}
	c.hostServer = hs
	c.role = "host"
	return bound, nil
}

// StopHostTunnel stops the Host tunnel listener and closes active Worker sessions.
func (c *Controller) StopHostTunnel() error {
	c.mu.Lock()
	hs := c.hostServer
	c.hostServer = nil
	if c.role == "host" {
		c.role = "idle"
	}
	c.mu.Unlock()
	if hs != nil {
		return hs.Close()
	}
	return nil
}

// ConnectedWorkersJSON returns active Worker IDs connected into Host.
func (c *Controller) ConnectedWorkersJSON() string {
	c.mu.Lock()
	hs := c.hostServer
	c.mu.Unlock()
	var ids []string
	if hs != nil {
		ids = hs.ListWorkerIDs()
	} else {
		ids = []string{}
	}
	b, _ := json.Marshal(ids)
	return string(b)
}

// StartWorkerTunnel dials Host outbound and serves in-tunnel anti-SSRF SOCKS5.
func (c *Controller) StartWorkerTunnel(hostAddr, workerID, deviceName, osName, secretHex string, allowWhenFlagOff bool) error {
	if !allowWhenFlagOff && !config.IsFlagEnabledFromEnv() {
		return errors.New("DUO_ADAPTIVE_BONDING_ENABLED is false")
	}
	secret, err := hex.DecodeString(secretHex)
	if err != nil || len(secret) < duocrypto.SecretSize {
		return duocrypto.ErrInvalidSecret
	}
	c.StopWorkerTunnel()

	ctx, cancel := context.WithCancel(context.Background())
	wc := &tunnel.WorkerClient{
		WorkerID:      workerID,
		Meta:          tunnel.WorkerMetadata{DeviceName: deviceName, OS: osName, Version: config.CoreVersion},
		PairingSecret: secret,
	}
	if err := wc.Connect(ctx, hostAddr); err != nil {
		cancel()
		return err
	}
	c.mu.Lock()
	c.workerClient = wc
	c.workerCancel = cancel
	c.role = "worker"
	c.mu.Unlock()
	return nil
}

// StopWorkerTunnel closes the active Worker->Host tunnel.
func (c *Controller) StopWorkerTunnel() {
	c.mu.Lock()
	wc := c.workerClient
	cancel := c.workerCancel
	c.workerClient = nil
	c.workerCancel = nil
	if c.role == "worker" {
		c.role = "idle"
	}
	c.mu.Unlock()
	if cancel != nil {
		cancel()
	}
	if wc != nil {
		_ = wc.Close()
	}
}

// ShutdownAll immediately tears down any active Host or Worker tunnel.
func (c *Controller) ShutdownAll() {
	_ = c.StopHostTunnel()
	c.StopWorkerTunnel()
}
