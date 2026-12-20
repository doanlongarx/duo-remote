package tunwin

import (
	"encoding/json"
	"errors"
	"fmt"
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
	for _, r := range existing {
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
	seen := make(map[string]bool)
	addBypass := func(cidr, kind string) {
		if cidr == "" || seen[cidr] || cfg.OriginalDefaultIfIndex <= 0 {
			return
		}
		seen[cidr] = true
		state.AppliedRoutes = append(state.AppliedRoutes, RouteEntry{
			Prefix:  cidr,
			NextHop: cfg.OriginalDefaultGateway,
			IfIndex: cfg.OriginalDefaultIfIndex,
			Metric:  4,
			Kind:    kind,
		})
	}

	for _, cidr := range DefaultLANBypassCIDRs() {
		addBypass(cidr, "bypass_lan")
	}
	for _, cidr := range cfg.ExtraBypassCIDRs {
		addBypass(cidr, "bypass_lan")
	}
	for _, ip := range cfg.WorkerIPs {
		if ip != "" {
			addBypass(ip+"/32", "bypass_worker")
		}
	}
	for _, ip := range cfg.ControlEndpoints {
		if ip != "" {
			addBypass(ip+"/32", "bypass_control")
		}
	}
	for _, ip := range cfg.VPSIPs {
		if ip != "" {
			addBypass(ip+"/32", "bypass_vps")
		}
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
