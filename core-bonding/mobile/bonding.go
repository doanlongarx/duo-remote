package bonding

import (
	"encoding/json"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/dedup"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/engine"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/pairing"
)

// SocketBinder is implemented in Android Kotlin using ConnectivityManager Network.bindSocket().
// BindWifiFD binds Worker->Host tunnel sockets to TRANSPORT_WIFI.
// BindCellularFD binds SOCKS5 outbound WAN sockets to TRANSPORT_CELLULAR.
type SocketBinder interface {
	BindWifiFD(fd int) error
	BindCellularFD(fd int) error
}

// HostSocketProtector is implemented in Android DuoBondingVpnService using VpnService.protect() + network.bindSocket().
type HostSocketProtector interface {
	ProtectAndBindDirectFD(fd int) error
}

// SetAndroidHostSocketProtector registers Android Host VpnService socket protection callback.
func SetAndroidHostSocketProtector(protector HostSocketProtector) {
	if protector == nil {
		engine.DefaultController().SetAndroidHostSocketProtector(nil)
		return
	}
	engine.DefaultController().SetAndroidHostSocketProtector(func(fd int) error {
		return protector.ProtectAndBindDirectFD(fd)
	})
}

// SetAndroidSocketBinder registers Android dual-interface socket binding callbacks into Go core.
func SetAndroidSocketBinder(binder SocketBinder) {
	if binder == nil {
		engine.DefaultController().SetAndroidSocketBinders(nil, nil)
		return
	}
	engine.DefaultController().SetAndroidSocketBinders(
		func(fd int) error { return binder.BindWifiFD(fd) },
		func(fd int) error { return binder.BindCellularFD(fd) },
	)
}

func wrapJson(ok bool, data any, err error) string {
	m := map[string]any{"ok": ok}
	if data != nil {
		m["data"] = data
	}
	if err != nil {
		m["error"] = err.Error()
	}
	b, _ := json.Marshal(m)
	return string(b)
}

// GetVersion returns the core-bonding engine version string.
func GetVersion() string {
	return config.CoreVersion
}

// IsEnabledDefault returns the compile-time default feature flag (false).
func IsEnabledDefault() bool {
	return config.DefaultAdaptiveBondingEnabled
}

// GetStatusJson returns the core status as JSON.
func GetStatusJson() string {
	return engine.StatusJSON()
}

// InitTrustStore initializes persistent pairing trust storage on Android.
func InitTrustStore(filePath string) string {
	err := engine.DefaultController().InitTrustStore(filePath)
	return wrapJson(err == nil, nil, err)
}

// ApprovePeer approves a peer on Android Host and generates a 32-byte pairingSecret.
func ApprovePeer(peerID, deviceName, osName, method, existingSecretHex string) string {
	rec, err := engine.DefaultController().ApprovePeer(peerID, deviceName, osName, method, existingSecretHex)
	return wrapJson(err == nil, rec, err)
}

// CreateQRFallback creates a short-lived fallback QR pairing URI.
func CreateQRFallback(hostIP string, port int, hostID, hostName string, ttlSec int) string {
	qr, err := engine.DefaultController().CreateQRFallback(hostIP, port, hostID, hostName, ttlSec)
	return wrapJson(err == nil, qr, err)
}

// RedeemQR validates a fallback QR token on Host.
func RedeemQR(tokenID, peerID, deviceName, osName string) string {
	rec, err := engine.DefaultController().RedeemQR(tokenID, peerID, deviceName, osName)
	return wrapJson(err == nil, rec, err)
}

// ParseQRURI parses a scanned `duo-pair://v1?...` URI on Worker.
func ParseQRURI(uri string) string {
	qr, err := pairing.ParseQRURI(uri)
	return wrapJson(err == nil, qr, err)
}

// RevokePeer revokes a paired peer.
func RevokePeer(peerID string) string {
	err := engine.DefaultController().RevokePeer(peerID)
	return wrapJson(err == nil, nil, err)
}

// ListPairedPeersJson returns redacted paired peer list.
func ListPairedPeersJson() string {
	return engine.DefaultController().ListPairedPeersJSON()
}

// StartHostTunnel starts the Host listener for inbound Worker->Host tunnels (guarded by enabled flag).
func StartHostTunnel(listenAddr string, featureEnabled bool) string {
	if !featureEnabled {
		return wrapJson(false, nil, nil)
	}
	addr, err := engine.DefaultController().StartHostTunnel(listenAddr, true)
	return wrapJson(err == nil, map[string]string{"addr": addr}, err)
}

// StopHostTunnel stops the Host tunnel listener.
func StopHostTunnel() string {
	err := engine.DefaultController().StopHostTunnel()
	return wrapJson(err == nil, nil, err)
}

// StartWorkerTunnel opens an outbound authenticated tunnel from Worker -> Host with anti-SSRF SOCKS5.
func StartWorkerTunnel(hostAddr, workerID, deviceName, osName, secretHex string, featureEnabled bool) string {
	if !featureEnabled {
		return wrapJson(false, nil, nil)
	}
	err := engine.DefaultController().StartWorkerTunnel(hostAddr, workerID, deviceName, osName, secretHex, true)
	return wrapJson(err == nil, nil, err)
}

// StopWorkerTunnel disconnects the Worker tunnel cleanly.
func StopWorkerTunnel() {
	engine.DefaultController().StopWorkerTunnel()
}

// StartWorkerTunnelWithOptionsJson opens Worker->Host tunnel with dual-NIC metadata, self-test & thermal cap.
func StartWorkerTunnelWithOptionsJson(optsJson string, featureEnabled bool) string {
	if !featureEnabled {
		return wrapJson(false, nil, nil)
	}
	var opts engine.WorkerTunnelOptions
	if err := json.Unmarshal([]byte(optsJson), &opts); err != nil {
		return wrapJson(false, nil, err)
	}
	err := engine.DefaultController().StartWorkerTunnelWithOptions(opts, true)
	return wrapJson(err == nil, nil, err)
}

// ListHostLocalPathsJson returns physical local interfaces discovered on Android Host.
func ListHostLocalPathsJson() string {
	return engine.DefaultController().ListHostLocalPathsJSON()
}

// UpdateAndroidLocalInterfacesJson pushes live ConnectivityManager LinkProperties interfaces
// from Android Kotlin into Go InterfaceManager & Scheduler (bypasses Android 11+ SELinux netlink block).
func UpdateAndroidLocalInterfacesJson(ifacesJson string) string {
	err := engine.DefaultController().UpdateAndroidLocalInterfacesJSON(ifacesJson)
	return wrapJson(err == nil, nil, err)
}

// GetSchedulerSnapshotJson returns current 2-layer scheduler paths, dynamic weights & guard config.
func GetSchedulerSnapshotJson() string {
	return engine.DefaultController().GetSchedulerSnapshotJSON()
}

// SetSchedulerConfig updates GoodputCapPct (default 0.90) and BloatThresholdMs (default 18).
func SetSchedulerConfig(goodputCapPct float64, bloatThresholdMs float64) {
	engine.DefaultController().SetSchedulerConfig(goodputCapPct, bloatThresholdMs)
}

// EvaluateWorkerDedupJson runs CGNAT-safe WAN deduplication check.
func EvaluateWorkerDedupJson(hostJson, workerJson string) string {
	var host dedup.HostWANInfo
	var worker dedup.WorkerWANInfo
	if err := json.Unmarshal([]byte(hostJson), &host); err != nil {
		return wrapJson(false, nil, err)
	}
	if err := json.Unmarshal([]byte(workerJson), &worker); err != nil {
		return wrapJson(false, nil, err)
	}
	dec := engine.DefaultController().EvaluateWorkerDedup(host, worker)
	return wrapJson(true, dec, nil)
}

// UpdateWorkerThermalAndCap updates a Worker's thermal throttle cap (0.50-1.0) and Cellular Data Cap state.
func UpdateWorkerThermalAndCap(workerID string, thermalCapPct float64, dataCapReached bool) {
	engine.DefaultController().UpdateWorkerThermalAndCap(workerID, thermalCapPct, dataCapReached)
}

// StartAndroidHostTun attaches Android VpnService TUN fd into gVisor netstack (guarded by feature flag).
func StartAndroidHostTun(tunFd int, mtu int, featureEnabled bool) string {
	if !featureEnabled {
		return wrapJson(false, nil, nil)
	}
	err := engine.DefaultController().StartAndroidHostTun(tunFd, mtu, true)
	return wrapJson(err == nil, nil, err)
}

// StopAndroidHostTun stops gVisor netstack and releases Android TUN fd cleanly (Fail-Open).
func StopAndroidHostTun() {
	engine.DefaultController().StopHostTun()
}

// GetPacketEngineStatsJson returns live gVisor netstack telemetry JSON.
func GetPacketEngineStatsJson() string {
	return engine.DefaultController().GetPacketEngineStatsJSON()
}

// IsVPSEnabledDefault returns the compile-time Phase 2 feature flag default (false).
func IsVPSEnabledDefault() bool {
	return config.DefaultTrueBondingVPSEnabled
}

// StartVPSTrueBondingJson starts Phase 2 True Bonding via VPS on Android Host (guarded by featureEnabled).
func StartVPSTrueBondingJson(optsJson string, featureEnabled bool) string {
	if !featureEnabled {
		return wrapJson(false, nil, nil)
	}
	var opts engine.VPSTrueBondingOptions
	if err := json.Unmarshal([]byte(optsJson), &opts); err != nil {
		return wrapJson(false, nil, err)
	}
	opts.AllowWhenFlagOff = true
	st, err := engine.DefaultController().StartVPSTrueBonding(opts)
	return wrapJson(err == nil, st, err)
}

// StopVPSTrueBonding stops Phase 2 VPS True Bonding cleanly.
func StopVPSTrueBonding() string {
	engine.DefaultController().StopVPSTrueBonding()
	return wrapJson(true, engine.DefaultController().GetVPSStatus(), nil)
}

// GetVPSStatusJson returns live Phase 2 VPS & Worker Forwarder telemetry JSON.
func GetVPSStatusJson() string {
	return engine.DefaultController().GetVPSStatusJSON()
}

// StartWorkerVPSForwarderJson starts the Zero-Trust Raw UDP Forwarder on Android Worker
// (binds WAN via TRANSPORT_CELLULAR, LAN via TRANSPORT_WIFI; never decrypts payload).
func StartWorkerVPSForwarderJson(optsJson string, featureEnabled bool) string {
	if !featureEnabled {
		return wrapJson(false, nil, nil)
	}
	var opts engine.WorkerVPSForwarderOptions
	if err := json.Unmarshal([]byte(optsJson), &opts); err != nil {
		return wrapJson(false, nil, err)
	}
	opts.AllowWhenFlagOff = true
	lanAddr, err := engine.DefaultController().StartWorkerVPSForwarder(opts)
	return wrapJson(err == nil, map[string]string{"lanAddr": lanAddr}, err)
}

// StopWorkerVPSForwarder stops the Android Worker Zero-Trust Raw UDP Forwarder.
func StopWorkerVPSForwarder() {
	engine.DefaultController().StopWorkerVPSForwarder()
}

// EmergencyOff immediately stops all active bonding tunnels and returns 0.
func EmergencyOff() int {
	return int(engine.EmergencyOff())
}
