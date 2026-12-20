package netif

import (
	"net"
	"strings"
)

// TransportKind categorizes a network interface's physical link medium.
type TransportKind string

const (
	TransportWiFi         TransportKind = "wifi"
	TransportEthernet     TransportKind = "ethernet"
	TransportUSBTethering TransportKind = "usb_tethering"
	TransportCellular     TransportKind = "cellular"
	TransportOther        TransportKind = "other"
)

// InterfaceInfo describes one discovered physical network interface on Host or Worker.
type InterfaceInfo struct {
	Name         string        `json:"name"`
	Index        int           `json:"index"`
	HardwareAddr string        `json:"hardwareAddr,omitempty"`
	IPv4         string        `json:"ipv4"`
	Subnet       string        `json:"subnet,omitempty"`
	Gateway      string        `json:"gateway,omitempty"`
	Transport    TransportKind `json:"transport"`
	IsUp         bool          `json:"isUp"`
	IsVirtual    bool          `json:"isVirtual"`
	LinkSpeedBps float64       `json:"linkSpeedBps,omitempty"`
}

// PathID returns a stable local path identifier for Scheduler registration.
func (i InterfaceInfo) PathID() string {
	return "local:" + string(i.Transport) + ":" + i.Name
}

// FdBinder binds a raw OS socket file descriptor to a specific network (e.g. Android Network.bindSocket).
type FdBinder func(fd int) error

// ClassifyTransport classifies an interface name (Windows/Android/Linux) into TransportKind + isVirtual.
func ClassifyTransport(name string, flags net.Flags) (TransportKind, bool) {
	lower := strings.ToLower(strings.TrimSpace(name))
	if flags&net.FlagLoopback != 0 || lower == "lo" || strings.Contains(lower, "loopback") {
		return TransportOther, true
	}

	// Exclude virtual/TUN/hypervisor adapters so Host Local Paths only list physical NICs.
	virtualTokens := []string{
		"wintun", "tun", "tap", "wg", "wireguard", "tailscale", "zerotier",
		"vethernet", "hyper-v", "wsl", "docker", "veth", "br-", "virbr",
		"vmware", "vmnet", "virtualbox", "vbox", "teredo", "isatap", "vpn", "duo-tun",
	}
	for _, tok := range virtualTokens {
		if strings.Contains(lower, tok) {
			return TransportOther, true
		}
	}

	// USB Tethering (Windows RNDIS / Apple Mobile / Android rndis0 / usb0 / ncm0)
	usbTokens := []string{
		"rndis", "usb", "ncm", "tether", "mobile broadband", "apple mobile", "remote ndis",
	}
	for _, tok := range usbTokens {
		if strings.Contains(lower, tok) {
			return TransportUSBTethering, false
		}
	}

	// Cellular (Android rmnet_data*, ccmni*, wwan*, pdp*, Windows Cellular/WWAN)
	cellTokens := []string{
		"rmnet", "ccmni", "wwan", "cellular", "lte", "5g", "pdp", "seth_lte", "clat",
	}
	for _, tok := range cellTokens {
		if strings.Contains(lower, tok) {
			return TransportCellular, false
		}
	}

	// Wi-Fi (Windows Wi-Fi / WLAN, Android wlan0 / swlan0)
	wifiTokens := []string{
		"wi-fi", "wifi", "wlan", "wireless", "ath", "wlp",
	}
	for _, tok := range wifiTokens {
		if strings.Contains(lower, tok) {
			return TransportWiFi, false
		}
	}

	// Wired LAN / Ethernet (Windows Ethernet, Linux eth0 / enp* / eno*)
	ethTokens := []string{
		"ethernet", "eth", "enp", "eno", "ens", "lan", "local area",
	}
	for _, tok := range ethTokens {
		if strings.Contains(lower, tok) {
			return TransportEthernet, false
		}
	}

	return TransportOther, false
}

// DefaultLinkSpeedBps provides a conservative initial Link_i estimate before probing completes.
func DefaultLinkSpeedBps(kind TransportKind) float64 {
	switch kind {
	case TransportEthernet:
		return 125_000_000 // 1 Gbps -> 125 MB/s
	case TransportUSBTethering:
		return 40_000_000 // ~320 Mbps USB 2.0/3.0 effective
	case TransportWiFi:
		return 37_500_000 // ~300 Mbps effective LAN Wi-Fi
	case TransportCellular:
		return 18_750_000 // ~150 Mbps nominal 4G+/5G
	default:
		return 12_500_000 // ~100 Mbps
	}
}
