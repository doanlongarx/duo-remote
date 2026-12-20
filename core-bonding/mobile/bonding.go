package bonding

import (
	"encoding/json"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/engine"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/pairing"
)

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

// EmergencyOff immediately stops all active bonding tunnels and returns 0.
func EmergencyOff() int {
	return int(engine.EmergencyOff())
}
