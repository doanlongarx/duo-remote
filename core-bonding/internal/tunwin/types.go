package tunwin

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/netip"
	"os"
	"path/filepath"
	"sync"
	"time"
)

var (
	ErrAdminRequired = errors.New("Cần quyền Administrator (UAC) để bật chế độ Gộp mạng Wintun; giữ nguyên Direct Mode")
	ErrWintunMissing = errors.New("Không tìm thấy wintun.dll trong thư mục ứng dụng; giữ nguyên Direct Mode")
)

// RouteEntry models one IPv4 route managed or backed up by DUO Adaptive Bonding.
type RouteEntry struct {
	Prefix  string `json:"prefix"`            // CIDR, e.g. "0.0.0.0/1", "128.0.0.0/1", "192.168.1.90/32"
	NextHop string `json:"nextHop"`           // Gateway IPv4 or "0.0.0.0" for on-link TUN
	IfIndex int    `json:"ifIndex"`           // OS Interface Index
	Metric  uint32 `json:"metric"`            // Route metric
	Kind    string `json:"kind,omitempty"`    // "original_default" | "split_default" | "bypass_lan" | "bypass_worker" | "bypass_control" | "bypass_vps"
}

// RouteBackupState is persisted atomically BEFORE enabling /1 routes so independent duo-watchdog.exe
// can always restore exact pre-bonding routing even after a hard process kill (taskkill /F / crash).
type RouteBackupState struct {
	Active                 bool         `json:"active"`
	EnginePID              int          `json:"enginePid"`
	CreatedAtMs            int64        `json:"createdAtMs"`
	UpdatedAtMs            int64        `json:"updatedAtMs"`
	TunAdapterName         string       `json:"tunAdapterName"`
	TunIfIndex             int          `json:"tunIfIndex"`
	TunIPv4                string       `json:"tunIpv4"`
	OriginalDefaultIfIndex int          `json:"originalDefaultIfIndex"`
	OriginalDefaultGateway string       `json:"originalDefaultGateway"`
	OriginalDefaultRoutes  []RouteEntry `json:"originalDefaultRoutes"`
	AppliedRoutes          []RouteEntry `json:"appliedRoutes"`
}

// ApplyConfig defines inputs to build split /1 routes + LAN/Worker/Control/VPS bypass routes.
type ApplyConfig struct {
	StateFilePath          string
	EnginePID              int
	TunAdapterName         string
	TunIfIndex             int
	TunIPv4                string
	OriginalDefaultIfIndex int
	OriginalDefaultGateway string
	OriginalLocalIP        string   // Host's own IPv4 on primary NIC (NEVER route /32 via gateway!)
	OriginalSubnet         string   // Host's actual CIDR, e.g. "10.77.23.71/21" -> masked "10.77.16.0/21" On-link!
	WorkerIPs              []string
	ControlEndpoints       []string
	VPSIPs                 []string
	ExtraBypassCIDRs       []string
}

// RouteBackend abstracts OS routing table operations (Windows iphlpapi.dll in production; mock in tests).
type RouteBackend interface {
	AddRoute(r RouteEntry) error
	DeleteRoute(r RouteEntry) error
	ListRoutes() ([]RouteEntry, error)
	CloseAdapter(name string) error
}

// RouteManager manages atomic snapshot + /1 route installation + Fail-Open restoration.
// Guarantee: NEVER modifies or deletes the original 0.0.0.0/0 default route.
type RouteManager struct {
	mu      sync.Mutex
	backend RouteBackend
}

func NewRouteManager(backend RouteBackend) *RouteManager {
	return &RouteManager{backend: backend}
}

// DefaultLANBypassCIDRs covers all RFC1918 LAN + USB tethering/link-local ranges.
func DefaultLANBypassCIDRs() []string {
	return []string{
		"10.0.0.0/8",
		"172.16.0.0/12",
		"192.168.0.0/16",
		"169.254.0.0/16",
	}
}

// SaveState writes RouteBackupState atomically so duo-watchdog.exe never reads a partial file.
func SaveState(filePath string, st RouteBackupState) error {
	if filePath == "" {
		return errors.New("empty route state path")
	}
	if err := os.MkdirAll(filepath.Dir(filePath), 0o755); err != nil {
		return err
	}
	b, err := json.MarshalIndent(st, "", "  ")
	if err != nil {
		return err
	}
	tmp := filePath + ".tmp"
	if err := os.WriteFile(tmp, b, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, filePath)
}

// LoadState reads a previously saved RouteBackupState.
func LoadState(filePath string) (RouteBackupState, error) {
	var st RouteBackupState
	b, err := os.ReadFile(filePath)
	if err != nil {
		return st, err
	}
	if err := json.Unmarshal(b, &st); err != nil {
		return st, err
	}
	return st, nil
}

// ApplySplitRoutes backs up original routes, adds LAN/USB/Worker/Control/VPS bypass routes,
// and installs 0.0.0.0/1 + 128.0.0.0/1 on Wintun WITHOUT touching the original 0.0.0.0/0 default route.
func (rm *RouteManager) ApplySplitRoutes(cfg ApplyConfig) (RouteBackupState, error) {
	rm.mu.Lock()
	defer rm.mu.Unlock()

	if rm.backend == nil {
		return RouteBackupState{}, errors.New("nil RouteBackend")
	}
	if cfg.TunIfIndex <= 0 {
		return RouteBackupState{}, errors.New("invalid TunIfIndex")
	}

	existing, err := rm.backend.ListRoutes()
	if err != nil {
		return RouteBackupState{}, fmt.Errorf("snapshot original routes: %w", err)
	}
	var origDefaults []RouteEntry
	existingKeys := make(map[string]bool, len(existing))
	for _, r := range existing {
		existingKeys[routeKey(r)] = true
		if r.Prefix == "0.0.0.0/0" {
			r.Kind = "original_default"
			origDefaults = append(origDefaults, r)
		}
	}

	nowMs := time.Now().UnixMilli()
	state := RouteBackupState{
		Active:                 true,
		EnginePID:              cfg.EnginePID,
		CreatedAtMs:            nowMs,
		UpdatedAtMs:            nowMs,
		TunAdapterName:         cfg.TunAdapterName,
		TunIfIndex:             cfg.TunIfIndex,
		TunIPv4:                cfg.TunIPv4,
		OriginalDefaultIfIndex: cfg.OriginalDefaultIfIndex,
		OriginalDefaultGateway: cfg.OriginalDefaultGateway,
		OriginalDefaultRoutes:  origDefaults,
	}

	// Build bypass routes FIRST so LAN/USB/Worker/Control/VPS never lose connectivity for even 1ms.
	// CRITICAL: Parse the Host's REAL interface subnet (e.g. 10.77.23.71/21 -> 10.77.16.0/21)
	// and keep it strictly On-link (NextHop="0.0.0.0", metric=3) so LAN peers like 10.77.16.138
	// NEVER detour through the router gateway or Wintun!
	var localPrefix netip.Prefix
	hasLocalPrefix := false
	if cfg.OriginalSubnet != "" {
		if pfx, err := netip.ParsePrefix(cfg.OriginalSubnet); err == nil && pfx.Addr().Is4() {
			localPrefix = pfx.Masked()
			hasLocalPrefix = true
		}
	}
	var hostSelfIP netip.Addr
	hasHostSelfIP := false
	if cfg.OriginalLocalIP != "" {
		if a, err := netip.ParseAddr(cfg.OriginalLocalIP); err == nil && a.Is4() {
			hostSelfIP = a
			hasHostSelfIP = true
		}
	}

	// Only add routes that DO NOT already exist in the OS routing table!
	// CRITICAL: Never add/record a pre-existing native subnet route (e.g. 10.88.179.0/24 On-link)
	// in AppliedRoutes, otherwise RestoreOriginalRoutes would delete Windows' own LAN route!
	seen := make(map[string]bool)
	tryRecord := func(r RouteEntry) {
		if existingKeys[routeKey(r)] {
			return
		}
		state.AppliedRoutes = append(state.AppliedRoutes, r)
	}

	if hasLocalPrefix && cfg.OriginalDefaultIfIndex > 0 {
		cidr := localPrefix.String()
		seen[cidr] = true
		tryRecord(RouteEntry{
			Prefix:  cidr,
			NextHop: "0.0.0.0", // Strictly On-link!
			IfIndex: cfg.OriginalDefaultIfIndex,
			Metric:  3,
			Kind:    "bypass_lan_onlink",
		})
	}

	addGatewayBypassCIDR := func(cidr, kind string) {
		if cidr == "" || seen[cidr] || cfg.OriginalDefaultIfIndex <= 0 {
			return
		}
		seen[cidr] = true
		tryRecord(RouteEntry{
			Prefix:  cidr,
			NextHop: cfg.OriginalDefaultGateway,
			IfIndex: cfg.OriginalDefaultIfIndex,
			Metric:  4,
			Kind:    kind,
		})
	}

	addHostBypassIP := func(rawIP, kind string) {
		if rawIP == "" || cfg.OriginalDefaultIfIndex <= 0 {
			return
		}
		addr, err := netip.ParseAddr(rawIP)
		if err != nil || !addr.Is4() {
			return
		}
		// NEVER route Host's OWN IP or peers already inside Host's On-link subnet (/21, /24, etc.) via gateway!
		if hasHostSelfIP && addr == hostSelfIP {
			return
		}
		if hasLocalPrefix && localPrefix.Contains(addr) {
			return
		}
		addGatewayBypassCIDR(addr.String()+"/32", kind)
	}

	for _, cidr := range DefaultLANBypassCIDRs() {
		addGatewayBypassCIDR(cidr, "bypass_lan")
	}
	for _, cidr := range cfg.ExtraBypassCIDRs {
		addGatewayBypassCIDR(cidr, "bypass_lan")
	}
	for _, ip := range cfg.WorkerIPs {
		addHostBypassIP(ip, "bypass_worker")
	}
	for _, ip := range cfg.ControlEndpoints {
		addHostBypassIP(ip, "bypass_control")
	}
	for _, ip := range cfg.VPSIPs {
		addHostBypassIP(ip, "bypass_vps")
	}

	// Install ONLY the two /1 split-default routes on Wintun (NEVER alter 0.0.0.0/0!).
	state.AppliedRoutes = append(state.AppliedRoutes,
		RouteEntry{
			Prefix:  "0.0.0.0/1",
			NextHop: "0.0.0.0",
			IfIndex: cfg.TunIfIndex,
			Metric:  5,
			Kind:    "split_default",
		},
		RouteEntry{
			Prefix:  "128.0.0.0/1",
			NextHop: "0.0.0.0",
			IfIndex: cfg.TunIfIndex,
			Metric:  5,
			Kind:    "split_default",
		},
	)

	// Persist backup state BEFORE applying any route to OS!
	if cfg.StateFilePath != "" {
		if err := SaveState(cfg.StateFilePath, state); err != nil {
			return state, fmt.Errorf("persist route backup: %w", err)
		}
	}

	var applied []RouteEntry
	for _, r := range state.AppliedRoutes {
		if err := rm.backend.AddRoute(r); err != nil {
			// Roll back cleanly on any failure (Fail-Open guarantee!)
			for i := len(applied) - 1; i >= 0; i-- {
				_ = rm.backend.DeleteRoute(applied[i])
			}
			state.Active = false
			if cfg.StateFilePath != "" {
				_ = SaveState(cfg.StateFilePath, state)
			}
			return state, fmt.Errorf("add route %s: %w", r.Prefix, err)
		}
		applied = append(applied, r)
	}

	return state, nil
}

func routeKey(r RouteEntry) string {
	return fmt.Sprintf("%s|%s|%d", r.Prefix, r.NextHop, r.IfIndex)
}

// RestoreOriginalRoutes removes 0.0.0.0/1, 128.0.0.0/1, and all bypass routes recorded in stateFilePath,
// closes the Wintun adapter, and returns Host cleanly to Direct Mode.
func (rm *RouteManager) RestoreOriginalRoutes(stateFilePath string) (removedCount int, err error) {
	rm.mu.Lock()
	defer rm.mu.Unlock()

	if rm.backend == nil {
		return 0, errors.New("nil RouteBackend")
	}

	st, loadErr := LoadState(stateFilePath)
	if loadErr != nil {
		// Even if state file is missing, attempt defensive cleanup of any stale /1 routes on Wintun.
		if routes, lErr := rm.backend.ListRoutes(); lErr == nil {
			for _, r := range routes {
				if r.Prefix == "0.0.0.0/1" || r.Prefix == "128.0.0.0/1" {
					if rm.backend.DeleteRoute(r) == nil {
						removedCount++
					}
				}
			}
		}
		return removedCount, nil
	}

	// Delete in reverse order: remove 128.0.0.0/1 & 0.0.0.0/1 FIRST so internet immediately returns to Direct Mode!
	for i := len(st.AppliedRoutes) - 1; i >= 0; i-- {
		r := st.AppliedRoutes[i]
		if rm.backend.DeleteRoute(r) == nil {
			removedCount++
		}
	}
	if st.TunAdapterName != "" {
		_ = rm.backend.CloseAdapter(st.TunAdapterName)
	}

	st.Active = false
	st.UpdatedAtMs = time.Now().UnixMilli()
	_ = SaveState(stateFilePath, st)
	return removedCount, nil
}

// AddDynamicBypassIP installs an additional /32 gateway bypass route (e.g. VPS_IP/32 when enabling
// Phase 2 True Bonding while Wintun is already active) and persists it atomically into stateFilePath
// BEFORE mutating the OS routing table so Emergency Off and duo-watchdog.exe always clean it up.
// Never duplicates pre-existing OS routes or Host self-IP routes.
func (rm *RouteManager) AddDynamicBypassIP(stateFilePath, rawIP, kind string) (bool, error) {
	rm.mu.Lock()
	defer rm.mu.Unlock()

	if rm.backend == nil {
		return false, errors.New("nil RouteBackend")
	}
	addr, err := netip.ParseAddr(rawIP)
	if err != nil || !addr.Is4() {
		return false, fmt.Errorf("invalid IPv4 bypass address %q", rawIP)
	}
	st, err := LoadState(stateFilePath)
	if err != nil {
		return false, fmt.Errorf("load active route state: %w", err)
	}
	if !st.Active || st.OriginalDefaultIfIndex <= 0 {
		return false, errors.New("no active Wintun route state")
	}

	prefix := addr.String() + "/32"
	entry := RouteEntry{
		Prefix:  prefix,
		NextHop: st.OriginalDefaultGateway,
		IfIndex: st.OriginalDefaultIfIndex,
		Metric:  4,
		Kind:    kind,
	}
	key := routeKey(entry)

	for _, existing := range st.AppliedRoutes {
		if routeKey(existing) == key {
			return false, nil
		}
	}
	if osRoutes, lErr := rm.backend.ListRoutes(); lErr == nil {
		for _, r := range osRoutes {
			if routeKey(r) == key {
				return false, nil
			}
		}
	}

	// Insert BEFORE the trailing /1 split routes so RestoreOriginalRoutes deletes /1 first, then /32.
	inserted := make([]RouteEntry, 0, len(st.AppliedRoutes)+1)
	added := false
	for _, r := range st.AppliedRoutes {
		if !added && r.Kind == "split_default" {
			inserted = append(inserted, entry)
			added = true
		}
		inserted = append(inserted, r)
	}
	if !added {
		inserted = append(inserted, entry)
	}
	st.AppliedRoutes = inserted
	st.UpdatedAtMs = time.Now().UnixMilli()

	// Persist state BEFORE mutating OS route table (Watchdog Fail-Open guarantee).
	if err := SaveState(stateFilePath, st); err != nil {
		return false, fmt.Errorf("persist updated bypass state: %w", err)
	}
	if err := rm.backend.AddRoute(entry); err != nil {
		return false, fmt.Errorf("add dynamic bypass route %s: %w", prefix, err)
	}
	return true, nil
}

// RemoveDynamicBypassIP removes a previously added dynamic /32 bypass route (e.g. VPS_IP/32)
// and updates stateFilePath atomically without touching /1 split routes or native OS routes.
func (rm *RouteManager) RemoveDynamicBypassIP(stateFilePath, rawIP string) (bool, error) {
	rm.mu.Lock()
	defer rm.mu.Unlock()

	if rm.backend == nil {
		return false, errors.New("nil RouteBackend")
	}
	addr, err := netip.ParseAddr(rawIP)
	if err != nil || !addr.Is4() {
		return false, nil
	}
	st, err := LoadState(stateFilePath)
	if err != nil {
		return false, nil
	}
	targetPrefix := addr.String() + "/32"
	kept := make([]RouteEntry, 0, len(st.AppliedRoutes))
	removed := false
	for _, r := range st.AppliedRoutes {
		if r.Prefix == targetPrefix && r.Kind == "bypass_vps" {
			_ = rm.backend.DeleteRoute(r)
			removed = true
			continue
		}
		kept = append(kept, r)
	}
	if removed {
		st.AppliedRoutes = kept
		st.UpdatedAtMs = time.Now().UnixMilli()
		_ = SaveState(stateFilePath, st)
	}
	return removed, nil
}
