package dedup

import (
	"fmt"
	"strings"
)

const (
	CodeAcceptedCellularCGNATSafe = "accepted_cellular_cgnat_safe"
	CodeAcceptedDistinctWAN       = "accepted_distinct_wan"
	CodeRejectedSameWiFiLANWAN    = "rejected_same_wifi_lan_wan"
	CodeRejectedSelfTestFailed    = "rejected_self_test_failed"
)

// HostWANInfo captures the Host's active WAN identity for deduplication.
type HostWANInfo struct {
	PublicIP       string `json:"publicIp"`
	DefaultGateway string `json:"defaultGateway"`
	Transport      string `json:"transport"` // "wifi" | "ethernet" | "usb_tethering" | "cellular"
}

// WorkerWANInfo captures a Worker's WAN transport, public IP, gateway, and dual-NIC self-test status.
type WorkerWANInfo struct {
	WorkerID       string `json:"workerId"`
	DeviceModel    string `json:"deviceModel,omitempty"`
	WANTransport   string `json:"wanTransport"` // "cellular" | "wifi" | "ethernet" | "lan" | "usb_tethering"
	PublicIP       string `json:"publicIp"`
	DefaultGateway string `json:"defaultGateway"`
	SelfTestOK     bool   `json:"selfTestOk"`
	SelfTestReason string `json:"selfTestReason,omitempty"`
}

// Decision describes whether a Worker is eligible to aggregate WAN bandwidth for Host.
type Decision struct {
	WorkerID string `json:"workerId"`
	Accepted bool   `json:"accepted"`
	Code     string `json:"code"`
	Reason   string `json:"reason"`
}

func normalizeTransport(t string) string {
	return strings.ToLower(strings.TrimSpace(t))
}

func normalizeIP(ip string) string {
	return strings.TrimSpace(ip)
}

func isWiFiOrLAN(t string) bool {
	switch normalizeTransport(t) {
	case "wifi", "wi-fi", "wlan", "lan", "ethernet", "eth":
		return true
	default:
		return false
	}
}

func isCellular(t string) bool {
	switch normalizeTransport(t) {
	case "cellular", "4g", "5g", "lte", "mobile", "transport_cellular":
		return true
	default:
		return false
	}
}

// EvaluateWorker enforces CGNAT-safe WAN Deduplication:
//  1. If Android dual-interface self-test failed, exclude Worker with explicit model/reason.
//  2. If Worker WAN is bound to TRANSPORT_CELLULAR (4G/5G), ALWAYS KEEP even if PublicIP matches Host (CGNAT-safe).
//  3. Reject ONLY when BOTH hold simultaneously:
//     (a) Worker WAN transport is Wi-Fi/LAN, AND
//     (b) PublicIP matches Host PublicIP OR DefaultGateway matches Host DefaultGateway.
//  4. Otherwise keep as an independent WAN path.
func EvaluateWorker(host HostWANInfo, worker WorkerWANInfo) Decision {
	if !worker.SelfTestOK {
		reason := strings.TrimSpace(worker.SelfTestReason)
		if reason == "" {
			reason = "Thiết bị không vượt qua Self-Test giữ đồng thời Wi-Fi + 4G/5G"
		}
		if worker.DeviceModel != "" && !strings.Contains(reason, worker.DeviceModel) {
			reason = fmt.Sprintf("[%s] %s", worker.DeviceModel, reason)
		}
		return Decision{
			WorkerID: worker.WorkerID,
			Accepted: false,
			Code:     CodeRejectedSelfTestFailed,
			Reason:   reason,
		}
	}

	if isCellular(worker.WANTransport) {
		return Decision{
			WorkerID: worker.WorkerID,
			Accepted: true,
			Code:     CodeAcceptedCellularCGNATSafe,
			Reason:   "Giữ Worker vì WAN đang bind TRANSPORT_CELLULAR (miễn trừ trùng Public IP CGNAT)",
		}
	}

	hostPub := normalizeIP(host.PublicIP)
	hostGW := normalizeIP(host.DefaultGateway)
	workerPub := normalizeIP(worker.PublicIP)
	workerGW := normalizeIP(worker.DefaultGateway)

	if isWiFiOrLAN(worker.WANTransport) {
		samePublicIP := hostPub != "" && workerPub != "" && hostPub == workerPub
		sameGateway := hostGW != "" && workerGW != "" && hostGW == workerGW
		if samePublicIP || sameGateway {
			detail := "trùng Public IP"
			if samePublicIP && sameGateway {
				detail = fmt.Sprintf("trùng Public IP (%s) và Default Gateway (%s)", workerPub, workerGW)
			} else if sameGateway {
				detail = fmt.Sprintf("trùng Default Gateway (%s)", workerGW)
			} else {
				detail = fmt.Sprintf("trùng Public IP (%s)", workerPub)
			}
			return Decision{
				WorkerID: worker.WorkerID,
				Accepted: false,
				Code:     CodeRejectedSameWiFiLANWAN,
				Reason:   fmt.Sprintf("Loại Worker vì dùng Wi-Fi/LAN và %s với Host", detail),
			}
		}
	}

	return Decision{
		WorkerID: worker.WorkerID,
		Accepted: true,
		Code:     CodeAcceptedDistinctWAN,
		Reason:   "Giữ Worker vì có đường WAN độc lập với Host",
	}
}
