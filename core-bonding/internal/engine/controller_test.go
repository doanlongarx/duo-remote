package engine

import (
	"encoding/json"
	"path/filepath"
	"testing"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/dedup"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/scheduler"
)

func TestHostLocalPathAndWorkerDedupIntegration(t *testing.T) {
	c := newController()
	defer c.ShutdownAll()

	trustPath := filepath.Join(t.TempDir(), "trust.json")
	if err := c.InitTrustStore(trustPath); err != nil {
		t.Fatalf("InitTrustStore: %v", err)
	}
	c.SetHostWANInfo(dedup.HostWANInfo{
		PublicIP:       "113.160.45.10",
		DefaultGateway: "192.168.1.1",
		Transport:      "wifi",
	})

	// Approve two workers: one Cellular (same CGNAT IP -> must be ACCEPTED), one Wi-Fi (same IP -> must be REJECTED)
	pCell, err := c.ApprovePeer("and-mna-01", "MNA-AL00", "android", "host_consent", "")
	if err != nil {
		t.Fatalf("ApprovePeer cell: %v", err)
	}
	pWifi, err := c.ApprovePeer("win-same-wifi", "Laptop-2", "windows", "host_consent", "")
	if err != nil {
		t.Fatalf("ApprovePeer wifi: %v", err)
	}

	addr, err := c.StartHostTunnel("127.0.0.1:0", true)
	if err != nil {
		t.Fatalf("StartHostTunnel: %v", err)
	}

	// Worker 1 (Cellular, same CGNAT PublicIP) connects outbound to Host
	wCell := newController()
	defer wCell.ShutdownAll()
	if err := wCell.StartWorkerTunnelWithOptions(WorkerTunnelOptions{
		HostAddr:       addr,
		WorkerID:       pCell.PeerID,
		DeviceName:     "MNA-AL00",
		DeviceModel:    "MNA-AL00",
		OSName:         "android",
		SecretHex:      pCell.SecretHex,
		WANTransport:   "cellular",
		PublicIP:       "113.160.45.10",
		DefaultGateway: "10.10.0.1",
		SelfTestOK:     true,
		ThermalCapPct:  1.0,
	}, true); err != nil {
		t.Fatalf("StartWorkerTunnel cell: %v", err)
	}

	// Worker 2 (Wi-Fi, same PublicIP & Gateway) connects outbound to Host
	wWifi := newController()
	defer wWifi.ShutdownAll()
	if err := wWifi.StartWorkerTunnelWithOptions(WorkerTunnelOptions{
		HostAddr:       addr,
		WorkerID:       pWifi.PeerID,
		DeviceName:     "Laptop-2",
		OSName:         "windows",
		SecretHex:      pWifi.SecretHex,
		WANTransport:   "wifi",
		PublicIP:       "113.160.45.10",
		DefaultGateway: "192.168.1.1",
		SelfTestOK:     true,
		ThermalCapPct:  1.0,
	}, true); err != nil {
		t.Fatalf("StartWorkerTunnel wifi: %v", err)
	}

	// Wait briefly for both handshakes & scheduler registrations
	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		var snap struct {
			Paths          []scheduler.PathMetrics   `json:"paths"`
			DedupDecisions map[string]dedup.Decision `json:"dedupDecisions"`
		}
		_ = json.Unmarshal([]byte(c.GetSchedulerSnapshotJSON()), &snap)
		if len(snap.DedupDecisions) >= 2 {
			dCell := snap.DedupDecisions[pCell.PeerID]
			dWifi := snap.DedupDecisions[pWifi.PeerID]
			if !dCell.Accepted || dCell.Code != dedup.CodeAcceptedCellularCGNATSafe {
				t.Fatalf("expected Cellular worker accepted, got %+v", dCell)
			}
			if dWifi.Accepted || dWifi.Code != dedup.CodeRejectedSameWiFiLANWAN {
				t.Fatalf("expected same-Wi-Fi worker rejected, got %+v", dWifi)
			}
			// Verify Local Path is present in Scheduler alongside Workers
			foundLocal := false
			foundActiveCell := false
			foundInactiveWifi := false
			for _, p := range snap.Paths {
				if p.Kind == scheduler.PathLocal && p.Active {
					foundLocal = true
				}
				if p.PathID == "worker:"+pCell.PeerID && p.Active && p.Weight > 0 {
					foundActiveCell = true
				}
				if p.PathID == "worker:"+pWifi.PeerID && !p.Active && p.Weight == 0 {
					foundInactiveWifi = true
				}
			}
			if !foundLocal || !foundActiveCell || !foundInactiveWifi {
				t.Fatalf("unexpected scheduler paths state: local=%v cell=%v wifiInactive=%v paths=%+v",
					foundLocal, foundActiveCell, foundInactiveWifi, snap.Paths)
			}
			return
		}
		time.Sleep(25 * time.Millisecond)
	}
	t.Fatal("timed out waiting for workers to register in scheduler")
}

func TestUpdateAndroidLocalInterfacesJSONPopulatesLocalPathsAndDedup(t *testing.T) {
	c := newController()
	defer c.ShutdownAll()

	androidJSON := `[
		{"name":"wlan0","ipv4":"192.168.43.22","subnet":"192.168.43.22/24","gateway":"192.168.43.1","transport":"wifi","isUp":true,"linkSpeedBps":16500000}
	]`
	if err := c.UpdateAndroidLocalInterfacesJSON(androidJSON); err != nil {
		t.Fatalf("UpdateAndroidLocalInterfacesJSON: %v", err)
	}

	var paths []map[string]any
	if err := json.Unmarshal([]byte(c.ListHostLocalPathsJSON()), &paths); err != nil {
		t.Fatalf("parse ListHostLocalPathsJSON: %v", err)
	}
	if len(paths) != 1 || paths[0]["ipv4"] != "192.168.43.22" || paths[0]["gateway"] != "192.168.43.1" {
		t.Fatalf("expected Android wlan0 local path, got %+v", paths)
	}

	// Verify Host WAN defaultGateway seeded from Android snapshot is used by WAN Deduplication
	decSameWifi := c.EvaluateWorkerDedup(dedup.HostWANInfo{}, dedup.WorkerWANInfo{
		WorkerID:       "same-gw-wifi",
		WANTransport:   "wifi",
		DefaultGateway: "192.168.43.1",
		SelfTestOK:     true,
	})
	if decSameWifi.Accepted || decSameWifi.Code != dedup.CodeRejectedSameWiFiLANWAN {
		t.Fatalf("expected Wi-Fi worker sharing Android Host gateway 192.168.43.1 to be rejected, got %+v", decSameWifi)
	}

	// Verify Scheduler registered local:wifi:wlan0 as active Local Path
	var schedSnap struct {
		Paths []scheduler.PathMetrics `json:"paths"`
	}
	_ = json.Unmarshal([]byte(c.GetSchedulerSnapshotJSON()), &schedSnap)
	if len(schedSnap.Paths) != 1 || schedSnap.Paths[0].PathID != "local:wifi:wlan0" || !schedSnap.Paths[0].Active {
		t.Fatalf("expected active local:wifi:wlan0 in Scheduler, got %+v", schedSnap.Paths)
	}
}
