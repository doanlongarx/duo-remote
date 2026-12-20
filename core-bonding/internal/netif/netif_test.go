package netif

import (
	"net"
	"testing"
)

func TestClassifyTransportAndVirtualFiltering(t *testing.T) {
	cases := []struct {
		name    string
		flags   net.Flags
		want    TransportKind
		virtual bool
	}{
		{"Wi-Fi", net.FlagUp, TransportWiFi, false},
		{"wlan0", net.FlagUp, TransportWiFi, false},
		{"Ethernet", net.FlagUp, TransportEthernet, false},
		{"eth0", net.FlagUp, TransportEthernet, false},
		{"Remote NDIS based Internet Sharing Device", net.FlagUp, TransportUSBTethering, false},
		{"rndis0", net.FlagUp, TransportUSBTethering, false},
		{"rmnet_data0", net.FlagUp, TransportCellular, false},
		{"Wintun DUO Adapter", net.FlagUp, TransportOther, true},
		{"vEthernet (WSL)", net.FlagUp, TransportOther, true},
		{"Loopback Pseudo-Interface 1", net.FlagUp | net.FlagLoopback, TransportOther, true},
	}
	for _, tc := range cases {
		got, virt := ClassifyTransport(tc.name, tc.flags)
		if got != tc.want || virt != tc.virtual {
			t.Fatalf("ClassifyTransport(%q) = (%s, %v), want (%s, %v)", tc.name, got, virt, tc.want, tc.virtual)
		}
	}
}

func TestInterfaceManagerHotPlugDoesNotDisruptExistingPaths(t *testing.T) {
	mgr := NewInterfaceManager(0)
	var addedIDs, removedIDs []string
	mgr.SetCallbacks(ChangeCallbacks{
		OnAdded:   func(i InterfaceInfo) { addedIDs = append(addedIDs, i.PathID()) },
		OnRemoved: func(i InterfaceInfo) { removedIDs = append(removedIDs, i.PathID()) },
	})

	wifi := InterfaceInfo{Name: "Wi-Fi", Index: 5, IPv4: "192.168.1.212", Gateway: "192.168.1.1", Transport: TransportWiFi, IsUp: true}
	usb := InterfaceInfo{Name: "USB RNDIS", Index: 12, IPv4: "192.168.42.100", Gateway: "192.168.42.129", Transport: TransportUSBTethering, IsUp: true}

	// Step 1: Host starts on Wi-Fi only
	mgr.ApplySnapshot([]InterfaceInfo{wifi})
	if len(addedIDs) != 1 || addedIDs[0] != wifi.PathID() || len(removedIDs) != 0 {
		t.Fatalf("unexpected initial events: added=%v removed=%v", addedIDs, removedIDs)
	}

	// Step 2: Plug USB Tethering -> ONLY USB is added; Wi-Fi must NOT be removed/re-added
	addedIDs, removedIDs = nil, nil
	mgr.ApplySnapshot([]InterfaceInfo{wifi, usb})
	if len(addedIDs) != 1 || addedIDs[0] != usb.PathID() || len(removedIDs) != 0 {
		t.Fatalf("plugging USB should only add USB without touching Wi-Fi: added=%v removed=%v", addedIDs, removedIDs)
	}
	if len(mgr.Snapshot()) != 2 {
		t.Fatalf("expected 2 active local paths, got %d", len(mgr.Snapshot()))
	}

	// Step 3: Unplug USB Tethering -> ONLY USB is removed; Wi-Fi remains untouched
	addedIDs, removedIDs = nil, nil
	mgr.ApplySnapshot([]InterfaceInfo{wifi})
	if len(addedIDs) != 0 || len(removedIDs) != 1 || removedIDs[0] != usb.PathID() {
		t.Fatalf("unplugging USB should only remove USB: added=%v removed=%v", addedIDs, removedIDs)
	}
	if snap := mgr.Snapshot(); len(snap) != 1 || snap[0].PathID() != wifi.PathID() {
		t.Fatalf("Wi-Fi should remain intact after USB unplug: %+v", snap)
	}
}

func TestExternalAndroidSnapshotOverridesEmptyOSInterfaces(t *testing.T) {
	mgr := NewInterfaceManager(0)
	var added []InterfaceInfo
	mgr.SetCallbacks(ChangeCallbacks{
		OnAdded: func(i InterfaceInfo) { added = append(added, i) },
	})

	// Simulate Android 11+ (API 30+) ConnectivityManager.getLinkProperties() snapshot
	// including a virtual tun0 entry that must be filtered out automatically.
	ext := []InterfaceInfo{
		{Name: "wlan0", IPv4: "192.168.43.22", Subnet: "192.168.43.22/24", Gateway: "192.168.43.1", Transport: TransportWiFi, IsUp: true},
		{Name: "rmnet_data0", IPv4: "10.82.14.9", Subnet: "10.82.14.9/30", Gateway: "10.82.14.10", Transport: TransportCellular, IsUp: true},
		{Name: "tun0", IPv4: "10.250.0.1", Subnet: "10.250.0.1/24", Transport: TransportOther, IsUp: true},
	}
	mgr.SetExternalSnapshot(ext)

	// Refresh() MUST return the external Android snapshot (never wiping it even if net.Interfaces() fails/empty)
	list, err := mgr.Refresh()
	if err != nil {
		t.Fatalf("Refresh with external Android snapshot failed: %v", err)
	}
	if len(list) != 2 {
		t.Fatalf("expected 2 physical Android interfaces (wlan0 + rmnet_data0, excluding tun0), got %+v", list)
	}
	if list[0].Name != "wlan0" || list[0].IPv4 != "192.168.43.22" || list[0].Gateway != "192.168.43.1" {
		t.Fatalf("unexpected primary Wi-Fi entry: %+v", list[0])
	}
	if list[1].Name != "rmnet_data0" || list[1].Transport != TransportCellular {
		t.Fatalf("unexpected Cellular entry: %+v", list[1])
	}
	if len(added) != 2 {
		t.Fatalf("expected 2 OnAdded events from SetExternalSnapshot, got %d", len(added))
	}
}
