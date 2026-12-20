package netif

import (
	"context"
	"net"
	"sort"
	"sync"
	"time"
)

// ChangeCallbacks receives hot-plug notifications without disrupting existing interfaces.
type ChangeCallbacks struct {
	OnAdded   func(InterfaceInfo)
	OnRemoved func(InterfaceInfo)
	OnUpdated func([]InterfaceInfo)
}

// InterfaceManager dynamically discovers physical Host/Worker interfaces (Wi-Fi, LAN, USB Tethering)
// and emits non-disruptive plug/unplug diffs so Local Paths sit as peers alongside Workers.
// On Android 11+ (API 30+), where SELinux blocks Go net.Interfaces(), Kotlin pushes live
// ConnectivityManager.getLinkProperties() snapshots via SetExternalSnapshot().
type InterfaceManager struct {
	mu           sync.RWMutex
	current      map[string]InterfaceInfo // keyed by PathID()
	externalSnap []InterfaceInfo
	useExternal  bool
	cb           ChangeCallbacks
	interval     time.Duration
	cancel       context.CancelFunc
}

// NewInterfaceManager constructs an InterfaceManager with the given polling interval (default 1.5s).
func NewInterfaceManager(interval time.Duration) *InterfaceManager {
	if interval <= 0 {
		interval = 1500 * time.Millisecond
	}
	return &InterfaceManager{
		current:  make(map[string]InterfaceInfo),
		interval: interval,
	}
}

// SetCallbacks registers hot-plug event callbacks.
func (m *InterfaceManager) SetCallbacks(cb ChangeCallbacks) {
	m.mu.Lock()
	m.cb = cb
	m.mu.Unlock()
}

// Start begins periodic non-disruptive interface monitoring in the background.
func (m *InterfaceManager) Start(parent context.Context) {
	m.Stop()
	ctx, cancel := context.WithCancel(parent)
	m.mu.Lock()
	m.cancel = cancel
	m.mu.Unlock()

	// Initial synchronous snapshot.
	_, _ = m.Refresh()

	go func() {
		ticker := time.NewTicker(m.interval)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				_, _ = m.Refresh()
			}
		}
	}()
}

// Stop halts background polling (never alters OS interfaces or routing).
func (m *InterfaceManager) Stop() {
	m.mu.Lock()
	cancel := m.cancel
	m.cancel = nil
	m.mu.Unlock()
	if cancel != nil {
		cancel()
	}
}

// SetExternalSnapshot accepts OS-native interface snapshots (e.g. Android ConnectivityManager
// LinkProperties + NetworkCapabilities on API 30+ where SELinux restricts Go net.Interfaces()).
// Automatically classifies missing transports, filters virtual/TUN adapters, and triggers
// the exact same non-disruptive hot-plug callbacks as OS discovery.
func (m *InterfaceManager) SetExternalSnapshot(raw []InterfaceInfo) (added []InterfaceInfo, removed []InterfaceInfo) {
	filtered := make([]InterfaceInfo, 0, len(raw))
	for i, item := range raw {
		if item.IPv4 == "" || item.IsVirtual {
			continue
		}
		if item.Index <= 0 {
			item.Index = i + 1
		}
		if item.Transport == "" || item.Transport == TransportOther {
			kind, isVirt := ClassifyTransport(item.Name, net.FlagUp)
			if isVirt {
				continue
			}
			if kind != TransportOther {
				item.Transport = kind
			} else if item.Transport == "" {
				item.Transport = TransportOther
			}
		} else {
			// Still filter obvious virtual adapter names (tun0, wintun, etc.)
			if _, isVirt := ClassifyTransport(item.Name, net.FlagUp); isVirt {
				continue
			}
		}
		if item.LinkSpeedBps <= 0 {
			item.LinkSpeedBps = DefaultLinkSpeedBps(item.Transport)
		}
		item.IsUp = true
		item.IsVirtual = false
		filtered = append(filtered, item)
	}
	sortInterfaces(filtered)

	m.mu.Lock()
	m.externalSnap = append([]InterfaceInfo(nil), filtered...)
	m.useExternal = true
	m.mu.Unlock()

	return m.ApplySnapshot(filtered)
}

// Refresh inspects OS interfaces, updates Local Path inventory, and emits only actual add/remove diffs.
// When an external Android ConnectivityManager snapshot is active (or OS net.Interfaces() returns empty/error),
// the external snapshot is used as the authoritative Local Path & WAN Deduplication source.
func (m *InterfaceManager) Refresh() ([]InterfaceInfo, error) {
	m.mu.RLock()
	useExt := m.useExternal
	extCopy := append([]InterfaceInfo(nil), m.externalSnap...)
	m.mu.RUnlock()

	if useExt {
		m.ApplySnapshot(extCopy)
		return m.Snapshot(), nil
	}

	snap, err := DiscoverPhysicalInterfaces()
	if err != nil || len(snap) == 0 {
		if len(extCopy) > 0 {
			m.ApplySnapshot(extCopy)
			return m.Snapshot(), nil
		}
		if err != nil {
			return nil, err
		}
	}
	m.ApplySnapshot(snap)
	return snap, nil
}

// ApplySnapshot diffs a new interface snapshot against the current table (also used by unit tests).
// Unchanged interfaces are preserved intact so active connections on Wi-Fi/LAN/USB are NEVER disrupted.
func (m *InterfaceManager) ApplySnapshot(snap []InterfaceInfo) (added []InterfaceInfo, removed []InterfaceInfo) {
	next := make(map[string]InterfaceInfo, len(snap))
	for _, info := range snap {
		next[info.PathID()] = info
	}

	m.mu.Lock()
	cb := m.cb
	for id, info := range next {
		if prev, exists := m.current[id]; !exists {
			added = append(added, info)
		} else if prev.IPv4 != info.IPv4 || prev.Gateway != info.Gateway {
			// Updated IP/Gateway on existing path without tearing down unaffected paths.
			added = append(added, info)
		}
	}
	for id, prev := range m.current {
		if _, exists := next[id]; !exists {
			removed = append(removed, prev)
		}
	}
	m.current = next
	m.mu.Unlock()

	if len(added) > 0 || len(removed) > 0 {
		for _, r := range removed {
			if cb.OnRemoved != nil {
				cb.OnRemoved(r)
			}
		}
		for _, a := range added {
			if cb.OnAdded != nil {
				cb.OnAdded(a)
			}
		}
		if cb.OnUpdated != nil {
			cb.OnUpdated(m.Snapshot())
		}
	}
	return added, removed
}

// Snapshot returns all currently tracked physical Local Paths sorted deterministically
// (priority: wifi, ethernet, usb_tethering, cellular, other).
func (m *InterfaceManager) Snapshot() []InterfaceInfo {
	m.mu.RLock()
	out := make([]InterfaceInfo, 0, len(m.current))
	for _, v := range m.current {
		out = append(out, v)
	}
	m.mu.RUnlock()
	sortInterfaces(out)
	return out
}

// DiscoverPhysicalInterfaces enumerates active non-virtual IPv4 physical NICs (read-only).
func DiscoverPhysicalInterfaces() ([]InterfaceInfo, error) {
	ifaces, err := net.Interfaces()
	if err != nil {
		return nil, err
	}
	gateways := readDefaultGateways()
	out := make([]InterfaceInfo, 0, len(ifaces))

	for _, ifc := range ifaces {
		if ifc.Flags&net.FlagUp == 0 {
			continue
		}
		kind, isVirtual := ClassifyTransport(ifc.Name, ifc.Flags)
		if isVirtual {
			continue
		}
		addrs, err := ifc.Addrs()
		if err != nil {
			continue
		}
		var ipv4, subnet string
		for _, a := range addrs {
			ipNet, ok := a.(*net.IPNet)
			if !ok || ipNet.IP == nil {
				continue
			}
			v4 := ipNet.IP.To4()
			if v4 == nil || v4.IsLoopback() || v4.IsLinkLocalUnicast() {
				continue
			}
			ipv4 = v4.String()
			subnet = ipNet.String()
			break
		}
		if ipv4 == "" {
			continue
		}
		out = append(out, InterfaceInfo{
			Name:         ifc.Name,
			Index:        ifc.Index,
			HardwareAddr: ifc.HardwareAddr.String(),
			IPv4:         ipv4,
			Subnet:       subnet,
			Gateway:      gateways[ifc.Index],
			Transport:    kind,
			IsUp:         true,
			IsVirtual:    false,
			LinkSpeedBps: DefaultLinkSpeedBps(kind),
		})
	}
	sortInterfaces(out)
	return out, nil
}

func transportPriority(t TransportKind) int {
	switch t {
	case TransportWiFi:
		return 1
	case TransportEthernet:
		return 2
	case TransportUSBTethering:
		return 3
	case TransportCellular:
		return 4
	default:
		return 5
	}
}

func sortInterfaces(list []InterfaceInfo) {
	sort.Slice(list, func(i, j int) bool {
		pi, pj := transportPriority(list[i].Transport), transportPriority(list[j].Transport)
		if pi != pj {
			return pi < pj
		}
		if list[i].Name != list[j].Name {
			return list[i].Name < list[j].Name
		}
		return list[i].Index < list[j].Index
	})
}
