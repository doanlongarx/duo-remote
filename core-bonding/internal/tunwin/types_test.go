package tunwin

import (
	"path/filepath"
	"testing"
)

type memRouteBackend struct {
	routes []RouteEntry
}

func (m *memRouteBackend) AddRoute(r RouteEntry) error {
	m.routes = append(m.routes, r)
	return nil
}

func (m *memRouteBackend) DeleteRoute(r RouteEntry) error {
	out := make([]RouteEntry, 0, len(m.routes))
	for _, x := range m.routes {
		if x.Prefix == r.Prefix && x.IfIndex == r.IfIndex && x.NextHop == r.NextHop {
			continue
		}
		out = append(out, x)
	}
	m.routes = out
	return nil
}

func (m *memRouteBackend) ListRoutes() ([]RouteEntry, error) {
	return append([]RouteEntry(nil), m.routes...), nil
}

func (m *memRouteBackend) CloseAdapter(string) error { return nil }

func TestSlash21OnLinkSubnetBypassSkipsSelfAndLocalPeers(t *testing.T) {
	backend := &memRouteBackend{
		routes: []RouteEntry{
			{Prefix: "0.0.0.0/0", NextHop: "10.77.16.1", IfIndex: 5, Metric: 50},
		},
	}
	rm := NewRouteManager(backend)
	statePath := filepath.Join(t.TempDir(), "state.json")
	_, err := rm.ApplySplitRoutes(ApplyConfig{
		StateFilePath:          statePath,
		EnginePID:              1234,
		TunAdapterName:         "DUO-Bonding",
		TunIfIndex:             55,
		TunIPv4:                "10.250.0.1",
		OriginalDefaultIfIndex: 5,
		OriginalDefaultGateway: "10.77.16.1",
		OriginalLocalIP:        "10.77.23.71",
		OriginalSubnet:         "10.77.23.71/21",
		WorkerIPs:              []string{"10.77.16.138", "10.77.23.216", "192.168.1.96"},
		ControlEndpoints:       []string{"10.77.23.71"},
		VPSIPs:                 []string{"203.0.113.10"},
	})
	if err != nil {
		t.Fatalf("ApplySplitRoutes: %v", err)
	}

	find := func(prefix string) (RouteEntry, bool) {
		for _, r := range backend.routes {
			if r.Prefix == prefix {
				return r, true
			}
		}
		return RouteEntry{}, false
	}

	// Must have 10.77.16.0/21 strictly On-link (NextHop="0.0.0.0")
	onLink, ok := find("10.77.16.0/21")
	if !ok || onLink.NextHop != "0.0.0.0" || onLink.IfIndex != 5 {
		t.Fatalf("expected 10.77.16.0/21 On-link on ifIndex=5, got ok=%v route=%+v", ok, onLink)
	}
	// Must NOT add /32 gateway routes for Host self IP or on-link /21 peers
	for _, forbidden := range []string{"10.77.23.71/32", "10.77.16.138/32", "10.77.23.216/32"} {
		if r, exists := find(forbidden); exists {
			t.Fatalf("forbidden /32 gateway route %s was added: %+v", forbidden, r)
		}
	}
	// Off-subnet worker & VPS MUST still get /32 gateway bypass
	for _, required := range []string{"192.168.1.96/32", "203.0.113.10/32"} {
		if r, exists := find(required); !exists || r.NextHop != "10.77.16.1" {
			t.Fatalf("expected off-subnet /32 gateway route %s via 10.77.16.1, got exists=%v route=%+v", required, exists, r)
		}
	}
	// Original default 0.0.0.0/0 must remain untouched alongside /1 split routes
	if _, ok := find("0.0.0.0/0"); !ok {
		t.Fatal("original 0.0.0.0/0 default route missing")
	}
	if _, ok := find("0.0.0.0/1"); !ok {
		t.Fatal("missing 0.0.0.0/1 split route")
	}
	if _, ok := find("128.0.0.0/1"); !ok {
		t.Fatal("missing 128.0.0.0/1 split route")
	}
}

func TestRestoreNeverDeletesPreExistingNativeSubnetRoute(t *testing.T) {
	backend := &memRouteBackend{
		routes: []RouteEntry{
			{Prefix: "0.0.0.0/0", NextHop: "10.88.179.191", IfIndex: 5, Metric: 35},
			{Prefix: "10.88.179.0/24", NextHop: "0.0.0.0", IfIndex: 5, Metric: 291}, // Native DHCP On-link!
		},
	}
	rm := NewRouteManager(backend)
	statePath := filepath.Join(t.TempDir(), "state.json")

	_, err := rm.ApplySplitRoutes(ApplyConfig{
		StateFilePath:          statePath,
		EnginePID:              4321,
		TunAdapterName:         "DUO-Bonding",
		TunIfIndex:             55,
		TunIPv4:                "10.250.0.1",
		OriginalDefaultIfIndex: 5,
		OriginalDefaultGateway: "10.88.179.191",
		OriginalLocalIP:        "10.88.179.81",
		OriginalSubnet:         "10.88.179.81/24",
		WorkerIPs:              []string{"10.88.179.12"},
	})
	if err != nil {
		t.Fatalf("ApplySplitRoutes: %v", err)
	}

	// RestoreOriginalRoutes (Emergency Off / Watchdog Fail-Open) MUST preserve native 10.88.179.0/24!
	if _, err := rm.RestoreOriginalRoutes(statePath); err != nil {
		t.Fatalf("RestoreOriginalRoutes: %v", err)
	}

	var hasDefault, hasNativeSubnet, hasSlash1 bool
	for _, r := range backend.routes {
		if r.Prefix == "0.0.0.0/0" {
			hasDefault = true
		}
		if r.Prefix == "10.88.179.0/24" && r.NextHop == "0.0.0.0" {
			hasNativeSubnet = true
		}
		if r.Prefix == "0.0.0.0/1" || r.Prefix == "128.0.0.0/1" {
			hasSlash1 = true
		}
	}
	if !hasDefault || !hasNativeSubnet || hasSlash1 {
		t.Fatalf("unexpected routes after restore: default=%v nativeSubnet=%v slash1=%v routes=%+v",
			hasDefault, hasNativeSubnet, hasSlash1, backend.routes)
	}
}

func TestDynamicVPSBypassRouteAndEmergencyOffCleanup(t *testing.T) {
	backend := &memRouteBackend{
		routes: []RouteEntry{
			{Prefix: "0.0.0.0/0", NextHop: "10.88.179.191", IfIndex: 5, Metric: 35},
			{Prefix: "10.88.179.0/24", NextHop: "0.0.0.0", IfIndex: 5, Metric: 291}, // Native DHCP On-link!
		},
	}
	rm := NewRouteManager(backend)
	statePath := filepath.Join(t.TempDir(), "route-backup.json")

	// Phase 1: Wintun active with /1 split routes.
	_, err := rm.ApplySplitRoutes(ApplyConfig{
		StateFilePath:          statePath,
		EnginePID:              9999,
		TunAdapterName:         "DUO-Bonding",
		TunIfIndex:             55,
		TunIPv4:                "10.250.0.1",
		OriginalDefaultIfIndex: 5,
		OriginalDefaultGateway: "10.88.179.191",
		OriginalLocalIP:        "10.88.179.81",
		OriginalSubnet:         "10.88.179.81/24",
	})
	if err != nil {
		t.Fatalf("ApplySplitRoutes: %v", err)
	}

	// Phase 2: Dynamically enable VPS -> adds 203.0.113.55/32 via physical gateway & persists to statePath.
	added, err := rm.AddDynamicBypassIP(statePath, "203.0.113.55", "bypass_vps")
	if err != nil || !added {
		t.Fatalf("AddDynamicBypassIP failed: added=%v err=%v", added, err)
	}

	var hasVPSRoute bool
	for _, r := range backend.routes {
		if r.Prefix == "203.0.113.55/32" && r.NextHop == "10.88.179.191" && r.IfIndex == 5 {
			hasVPSRoute = true
		}
	}
	if !hasVPSRoute {
		t.Fatalf("expected 203.0.113.55/32 bypass route via gateway 10.88.179.191, routes=%+v", backend.routes)
	}

	// Emergency Off / Watchdog Fail-Open MUST remove BOTH /1 routes AND 203.0.113.55/32,
	// while preserving original 0.0.0.0/0 AND native DHCP 10.88.179.0/24!
	if _, err := rm.RestoreOriginalRoutes(statePath); err != nil {
		t.Fatalf("RestoreOriginalRoutes: %v", err)
	}

	var hasDefault, hasNativeSubnet, hasSlash1, hasStaleVPS bool
	for _, r := range backend.routes {
		switch r.Prefix {
		case "0.0.0.0/0":
			hasDefault = true
		case "10.88.179.0/24":
			if r.NextHop == "0.0.0.0" {
				hasNativeSubnet = true
			}
		case "0.0.0.0/1", "128.0.0.0/1":
			hasSlash1 = true
		case "203.0.113.55/32":
			hasStaleVPS = true
		}
	}
	if !hasDefault || !hasNativeSubnet || hasSlash1 || hasStaleVPS {
		t.Fatalf("unexpected routes after Emergency Off: default=%v nativeSubnet=%v slash1=%v staleVPS=%v routes=%+v",
			hasDefault, hasNativeSubnet, hasSlash1, hasStaleVPS, backend.routes)
	}
}
