package engine

import (
	"context"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net"
	"os"
	"sync"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
	duocrypto "github.com/doanlongarx/duo-remote/core-bonding/internal/crypto"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/dedup"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/netif"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/packetengine"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/pairing"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/scheduler"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/socks"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/tunnel"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/tunwin"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/vpsrelay"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/watchdog"
)

// WorkerTunnelOptions configures dual-interface binding & telemetry metadata for a Worker.
type WorkerTunnelOptions struct {
	HostAddr       string  `json:"hostAddr"`
	WorkerID       string  `json:"workerId"`
	DeviceName     string  `json:"deviceName"`
	DeviceModel    string  `json:"deviceModel"`
	OSName         string  `json:"osName"`
	SecretHex      string  `json:"secretHex"`
	HostIfIndex    int     `json:"hostIfIndex"`    // Windows: optional LAN/Wi-Fi ifIndex toward Host
	WANIfIndex     int     `json:"wanIfIndex"`     // Windows: IP_UNICAST_IF index for independent WAN card
	WANTransport   string  `json:"wanTransport"`   // "cellular" | "wifi" | "ethernet" | "usb_tethering"
	PublicIP       string  `json:"publicIp"`       // Worker WAN public IP
	DefaultGateway string  `json:"defaultGateway"` // Worker WAN gateway
	SelfTestOK     bool    `json:"selfTestOk"`     // Dual-NIC self-test pass/fail
	SelfTestReason string  `json:"selfTestReason"` // Diagnostic reason per model
	ThermalCapPct  float64 `json:"thermalCapPct"`  // 1.0 normal, 0.50-0.60 thermal throttled
	DataCapReached bool    `json:"dataCapReached"` // Cellular Data Cap flag
}

// Controller manages Pairing TrustStore, Host/Worker multiplexed tunnels,
// Host Local Path InterfaceManager, CGNAT-safe WAN Deduplication, and 2-Layer Scheduler + Bufferbloat Guard.
// Milestone 2 strictly contains NO Wintun, NO VpnService, and NO OS routing table mutations.
type Controller struct {
	mu           sync.Mutex
	store        *pairing.TrustStore
	hostServer   *tunnel.HostServer
	workerClient *tunnel.WorkerClient
	workerCancel context.CancelFunc
	hostCancel   context.CancelFunc
	role         string // "idle" | "host" | "worker"

	// Milestone 2 components
	ifMgr          *netif.InterfaceManager
	sched          *scheduler.Scheduler
	hostWAN        dedup.HostWANInfo
	dedupDecisions map[string]dedup.Decision

	// Android dual-interface socket binders (injected via gomobile)
	wifiFdBinder       netif.FdBinder
	cellularFdBinder   netif.FdBinder
	hostDirectFdBinder netif.FdBinder

	// Milestone 3 TUN + gVisor netstack + Windows /1 routes & Watchdog state
	// Guarded by tunMu (strictly independent from Scheduler locks for Emergency Off!)
	tunMu             sync.Mutex
	packetEngine      *packetengine.Engine
	tunCloser         io.Closer
	tunCancel         context.CancelFunc
	winRouteMgr       *tunwin.RouteManager
	winRouteStatePath string
	winHeartbeatPath  string

	// Phase 2 True Bonding via VPS state (strictly OFF unless DUO_TRUE_BONDING_VPS_ENABLED=true)
	vpsMu              sync.Mutex
	vpsClient          *vpsrelay.HostClient
	vpsFallback        *vpsrelay.FallbackMonitor
	vpsCancel          context.CancelFunc
	vpsAddr            string
	vpsHostIP          string
	vpsPSKHex          string
	vpsWorkerForwarder *vpsrelay.WorkerRawUDPForwarder
	vpsWorkerLANAddr   string
	vpsWorkerTarget    string
}

var defaultController = newController()

func newController() *Controller {
	guard := scheduler.DefaultGuardConfig()
	guard.GoodputCapPct = config.DefaultGoodputCapPct
	guard.BloatThresholdMs = float64(config.DefaultBloatThresholdMs)
	c := &Controller{
		role:           "idle",
		ifMgr:          netif.NewInterfaceManager(1500 * time.Millisecond),
		sched:          scheduler.NewScheduler(guard, time.Duration(config.DefaultSchedulerIntervalMs)*time.Millisecond),
		dedupDecisions: make(map[string]dedup.Decision),
	}
	c.ifMgr.SetCallbacks(netif.ChangeCallbacks{
		OnAdded: func(info netif.InterfaceInfo) {
			c.registerLocalPath(info)
		},
		OnRemoved: func(info netif.InterfaceInfo) {
			c.sched.RemovePath(info.PathID())
		},
	})
	return c
}

// DefaultController returns the process-wide engine controller.
func DefaultController() *Controller {
	return defaultController
}

// SetAndroidSocketBinders registers Android Network.bindSocket() callbacks:
// wifiBinder binds the Worker->Host tunnel onto TRANSPORT_WIFI;
// cellularBinder binds all SOCKS5 WAN sockets onto TRANSPORT_CELLULAR.
func (c *Controller) SetAndroidSocketBinders(wifiBinder, cellularBinder netif.FdBinder) {
	c.mu.Lock()
	c.wifiFdBinder = wifiBinder
	c.cellularFdBinder = cellularBinder
	c.mu.Unlock()
}

// SetAndroidHostSocketProtector registers Android VpnService.protect()+bindSocket() for Host mode.
func (c *Controller) SetAndroidHostSocketProtector(protector netif.FdBinder) {
	c.mu.Lock()
	c.hostDirectFdBinder = protector
	c.mu.Unlock()
}

// StopHostTun immediately stops gVisor netstack, closes Wintun/VpnService TUN, and restores /1 routes.
// Strictly independent of Scheduler locks so Emergency Off never blocks!
func (c *Controller) StopHostTun() {
	c.tunMu.Lock()
	eng := c.packetEngine
	closer := c.tunCloser
	cancel := c.tunCancel
	rm := c.winRouteMgr
	statePath := c.winRouteStatePath
	hbPath := c.winHeartbeatPath
	c.packetEngine = nil
	c.tunCloser = nil
	c.tunCancel = nil
	c.winRouteMgr = nil
	c.tunMu.Unlock()

	if cancel != nil {
		cancel()
	}
	if hbPath != "" {
		_ = watchdog.WriteHeartbeat(hbPath, watchdog.HeartbeatPayload{
			EnginePID:      os.Getpid(),
			UpdatedAtMs:    time.Now().UnixMilli(),
			Active:         false,
			RouteStatePath: statePath,
		})
	}
	if rm != nil && statePath != "" {
		_, _ = rm.RestoreOriginalRoutes(statePath)
	}
	if eng != nil {
		eng.Close()
	}
	if closer != nil {
		_ = closer.Close()
	}
}

// GetPacketEngineStatsJSON returns live gVisor netstack counters (MTU, MSS, IPv6Blocked, TCP/UDP/DNS counts).
func (c *Controller) GetPacketEngineStatsJSON() string {
	c.tunMu.Lock()
	eng := c.packetEngine
	c.tunMu.Unlock()
	if eng == nil {
		return `{"active":false}`
	}
	b, _ := json.Marshal(map[string]any{
		"active": true,
		"stats":  eng.Stats(),
	})
	return string(b)
}

// SetHostWANInfo updates Host's detected WAN Public IP / Gateway for CGNAT-safe deduplication.
func (c *Controller) SetHostWANInfo(info dedup.HostWANInfo) {
	c.mu.Lock()
	c.hostWAN = info
	c.mu.Unlock()
}

// RefreshHostInterfaces discovers active physical Host NICs (Wi-Fi, LAN, USB Tethering)
// without disrupting any active connection and registers them as Local Paths in Scheduler.
func (c *Controller) RefreshHostInterfaces() ([]netif.InterfaceInfo, error) {
	list, err := c.ifMgr.Refresh()
	if err != nil {
		return nil, err
	}
	c.syncHostWANFromLocalPaths(list)
	return list, nil
}

// UpdateAndroidLocalInterfacesJSON ingests live interface + gateway snapshots collected from
// Android ConnectivityManager.getLinkProperties() / NetworkCapabilities (required on Android 11+
// API 30+ where SELinux restricts Go net.Interfaces()), updating Local Paths and Host WAN Dedup.
func (c *Controller) UpdateAndroidLocalInterfacesJSON(ifacesJSON string) error {
	var list []netif.InterfaceInfo
	if err := json.Unmarshal([]byte(ifacesJSON), &list); err != nil {
		return err
	}
	c.ifMgr.SetExternalSnapshot(list)
	c.syncHostWANFromLocalPaths(c.ifMgr.Snapshot())
	return nil
}

func (c *Controller) syncHostWANFromLocalPaths(list []netif.InterfaceInfo) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if len(list) == 0 {
		return
	}
	for _, ifc := range list {
		if ifc.Gateway != "" {
			c.hostWAN.DefaultGateway = ifc.Gateway
			c.hostWAN.Transport = string(ifc.Transport)
			return
		}
	}
	if c.hostWAN.Transport == "" {
		c.hostWAN.Transport = string(list[0].Transport)
	}
}

// ListHostLocalPathsJSON returns currently discovered physical Host Local Paths as JSON.
func (c *Controller) ListHostLocalPathsJSON() string {
	list, _ := c.RefreshHostInterfaces()
	if list == nil {
		list = []netif.InterfaceInfo{}
	}
	b, _ := json.Marshal(list)
	return string(b)
}

func (c *Controller) registerLocalPath(info netif.InterfaceInfo) {
	linkBps := info.LinkSpeedBps
	if linkBps <= 0 {
		linkBps = netif.DefaultLinkSpeedBps(info.Transport)
	}
	// Seed conservative initial WAN estimate until first probe/real traffic updates EWMA.
	wanBps := linkBps * 0.5
	if wanBps > 25_000_000 {
		wanBps = 25_000_000
	}
	c.sched.UpsertPath(scheduler.PathMetrics{
		PathID:          info.PathID(),
		Kind:            scheduler.PathLocal,
		DisplayName:     "Host " + info.Name,
		Transport:       string(info.Transport),
		Active:          info.IsUp,
		WANBytesPerSec:  wanBps,
		LinkBytesPerSec: linkBps,
		PeakGoodputBps:  wanBps,
		BaselineRTTMs:   12.0,
		CurrentRTTMs:    12.0,
		LossRate:        0.0,
		ThermalCapPct:   1.0,
	}, time.Now())
}

// EvaluateWorkerDedup evaluates a Worker against Host WAN identity using CGNAT-safe rules.
func (c *Controller) EvaluateWorkerDedup(host dedup.HostWANInfo, worker dedup.WorkerWANInfo) dedup.Decision {
	if host.DefaultGateway == "" && host.PublicIP == "" {
		c.mu.Lock()
		host = c.hostWAN
		c.mu.Unlock()
	}
	dec := dedup.EvaluateWorker(host, worker)
	c.mu.Lock()
	c.dedupDecisions[worker.WorkerID] = dec
	c.mu.Unlock()
	return dec
}

// SetSchedulerConfig dynamically updates GoodputCapPct (default 0.90) and BloatThresholdMs (default 18ms).
func (c *Controller) SetSchedulerConfig(goodputCapPct float64, bloatThresholdMs float64) {
	c.sched.UpdateGuardConfig(goodputCapPct, bloatThresholdMs)
}

// UpdateWorkerThermalAndCap updates a Worker's thermal throttle cap (0.50-1.0) and Cellular Data Cap status.
func (c *Controller) UpdateWorkerThermalAndCap(workerID string, thermalCapPct float64, dataCapReached bool) {
	c.sched.SetThermalAndDataCap("worker:"+workerID, thermalCapPct, dataCapReached, time.Now())
}

// GetSchedulerSnapshotJSON returns live paths (Local Paths + Workers), dynamic weights, dedup decisions, and guard config.
func (c *Controller) GetSchedulerSnapshotJSON() string {
	c.mu.Lock()
	decisions := make(map[string]dedup.Decision, len(c.dedupDecisions))
	for k, v := range c.dedupDecisions {
		decisions[k] = v
	}
	hostWAN := c.hostWAN
	role := c.role
	c.mu.Unlock()

	payload := map[string]any{
		"role":           role,
		"hostWan":        hostWAN,
		"guardConfig":    c.sched.GuardConfigSnapshot(),
		"paths":          c.sched.Snapshot(),
		"dedupDecisions": decisions,
	}
	b, _ := json.Marshal(payload)
	return string(b)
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
	c.sched.RemovePath("worker:" + peerID)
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

// StartHostTunnel starts listening for inbound Worker->Host AEAD multiplexed tunnels,
// activates Host Local Path dynamic discovery, and wires WAN Deduplication + Scheduler.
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
	hs.SetCallbacks(
		func(ws *tunnel.WorkerSession) {
			c.onWorkerConnected(ws)
		},
		func(workerID string) {
			c.sched.RemovePath("worker:" + workerID)
		},
	)
	bound, err := hs.Start(listenAddr)
	if err != nil {
		return "", err
	}

	hostCtx, hostCancel := context.WithCancel(context.Background())
	c.hostServer = hs
	c.hostCancel = hostCancel
	c.role = "host"

	c.ifMgr.Start(hostCtx)
	c.sched.Start(hostCtx)
	return bound, nil
}

func (c *Controller) onWorkerConnected(ws *tunnel.WorkerSession) {
	meta := ws.Meta
	// Default SelfTestOK=true for legacy/unspecified Milestone 1 tests unless explicitly failed.
	selfTestOK := meta.SelfTestOK || (meta.SelfTestReason == "" && meta.WANTransport == "")
	wanTransport := meta.WANTransport
	if wanTransport == "" {
		wanTransport = "cellular"
	}

	dec := c.EvaluateWorkerDedup(dedup.HostWANInfo{}, dedup.WorkerWANInfo{
		WorkerID:       ws.WorkerID,
		DeviceModel:    meta.DeviceModel,
		WANTransport:   wanTransport,
		PublicIP:       meta.PublicIP,
		DefaultGateway: meta.DefaultGateway,
		SelfTestOK:     selfTestOK,
		SelfTestReason: meta.SelfTestReason,
	})

	wanBps := meta.WANSpeedBps
	if wanBps <= 0 {
		wanBps = 5_000_000 // Conservative 40 Mbps initial prior before live traffic EWMA
	}
	linkBps := meta.LinkSpeedBps
	if linkBps <= 0 {
		linkBps = 25_000_000 // Local Wi-Fi Host<->Worker link estimate
	}
	rttMs := meta.InitialRTTMs
	if rttMs <= 0 {
		rttMs = 30.0
	}
	thermal := meta.ThermalCapPct
	if thermal <= 0 {
		thermal = 1.0
	}

	c.sched.UpsertPath(scheduler.PathMetrics{
		PathID:          "worker:" + ws.WorkerID,
		Kind:            scheduler.PathWorker,
		DisplayName:     meta.DeviceName,
		Transport:       wanTransport,
		Active:          dec.Accepted,
		ExcludedReason:  func() string { if !dec.Accepted { return dec.Reason }; return "" }(),
		WANBytesPerSec:  wanBps,
		LinkBytesPerSec: linkBps,
		PeakGoodputBps:  wanBps,
		BaselineRTTMs:   rttMs,
		CurrentRTTMs:    rttMs,
		LossRate:        0.0,
		ThermalCapPct:   thermal,
		DataCapReached:  meta.DataCapReached,
	}, time.Now())
}

// StopHostTunnel stops the Host tunnel listener, InterfaceManager, and Scheduler.
func (c *Controller) StopHostTunnel() error {
	c.mu.Lock()
	hs := c.hostServer
	hostCancel := c.hostCancel
	c.hostServer = nil
	c.hostCancel = nil
	if c.role == "host" {
		c.role = "idle"
	}
	c.mu.Unlock()

	if hostCancel != nil {
		hostCancel()
	}
	c.ifMgr.Stop()
	c.sched.Stop()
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
	return c.StartWorkerTunnelWithOptions(WorkerTunnelOptions{
		HostAddr:     hostAddr,
		WorkerID:     workerID,
		DeviceName:   deviceName,
		OSName:       osName,
		SecretHex:    secretHex,
		WANTransport: "cellular",
		SelfTestOK:   true,
		ThermalCapPct: 1.0,
	}, allowWhenFlagOff)
}

// StartWorkerTunnelWithOptions dials Host outbound (bound to Wi-Fi on Android or HostIfIndex on Windows)
// and serves in-tunnel anti-SSRF SOCKS5 with every outbound Internet socket bound to Cellular (Android)
// or WANIfIndex via IP_UNICAST_IF (Windows).
func (c *Controller) StartWorkerTunnelWithOptions(opts WorkerTunnelOptions, allowWhenFlagOff bool) error {
	if !allowWhenFlagOff && !config.IsFlagEnabledFromEnv() {
		return errors.New("DUO_ADAPTIVE_BONDING_ENABLED is false")
	}
	secret, err := hex.DecodeString(opts.SecretHex)
	if err != nil || len(secret) < duocrypto.SecretSize {
		return duocrypto.ErrInvalidSecret
	}
	c.StopWorkerTunnel()

	c.mu.Lock()
	wifiBinder := c.wifiFdBinder
	cellBinder := c.cellularFdBinder
	c.mu.Unlock()

	socksSrv := socks.NewServer()
	// Bind SOCKS5 WAN egress to independent WAN NIC (Windows IP_UNICAST_IF or Android TRANSPORT_CELLULAR).
	socksSrv.BindWAN(opts.WANIfIndex, cellBinder)

	var dialHost func(ctx context.Context, addr string) (net.Conn, error)
	if opts.HostIfIndex > 0 || wifiBinder != nil {
		d := netif.NewBoundDialer(opts.HostIfIndex, wifiBinder, tunnel.HandshakeTimeout)
		dialHost = func(ctx context.Context, addr string) (net.Conn, error) {
			return d.DialContext(ctx, "tcp", addr)
		}
	}

	thermal := opts.ThermalCapPct
	if thermal <= 0 {
		thermal = 1.0
	}

	ctx, cancel := context.WithCancel(context.Background())
	wc := &tunnel.WorkerClient{
		WorkerID: opts.WorkerID,
		Meta: tunnel.WorkerMetadata{
			DeviceName:     opts.DeviceName,
			DeviceModel:    opts.DeviceModel,
			OS:             opts.OSName,
			Version:        config.CoreVersion,
			WANTransport:   opts.WANTransport,
			PublicIP:       opts.PublicIP,
			DefaultGateway: opts.DefaultGateway,
			SelfTestOK:     opts.SelfTestOK,
			SelfTestReason: opts.SelfTestReason,
			ThermalCapPct:  thermal,
			DataCapReached: opts.DataCapReached,
		},
		PairingSecret: secret,
		SocksServer:   socksSrv,
		DialHost:      dialHost,
	}
	if err := wc.Connect(ctx, opts.HostAddr); err != nil {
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

// ShutdownAll immediately tears down Phase 2 VPS, TUN, restores /1 + /32 VPS routes,
// and closes any Host/Worker tunnel (Emergency Off).
func (c *Controller) ShutdownAll() {
	c.ForceVPSEmergencyOff()
	c.StopWorkerVPSForwarder()
	c.StopHostTun()
	_ = c.StopHostTunnel()
	c.StopWorkerTunnel()
}
