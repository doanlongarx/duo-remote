package dedup

import "testing"

func TestWANDeduplicationCGNATSafety(t *testing.T) {
	host := HostWANInfo{
		PublicIP:       "113.160.45.10",
		DefaultGateway: "192.168.1.1",
		Transport:      "wifi",
	}

	t.Run("keep_cellular_worker_even_with_same_cgnat_public_ip", func(t *testing.T) {
		d := EvaluateWorker(host, WorkerWANInfo{
			WorkerID:       "and-mna-01",
			DeviceModel:    "MNA-AL00",
			WANTransport:   "cellular",
			PublicIP:       "113.160.45.10", // Same CGNAT carrier exit IP as Host
			DefaultGateway: "10.120.0.1",
			SelfTestOK:     true,
		})
		if !d.Accepted || d.Code != CodeAcceptedCellularCGNATSafe {
			t.Fatalf("expected Cellular worker with shared CGNAT IP to be ACCEPTED, got %+v", d)
		}
	})

	t.Run("reject_wifi_worker_with_same_public_ip", func(t *testing.T) {
		d := EvaluateWorker(host, WorkerWANInfo{
			WorkerID:       "win-w2",
			WANTransport:   "wifi",
			PublicIP:       "113.160.45.10",
			DefaultGateway: "192.168.50.1",
			SelfTestOK:     true,
		})
		if d.Accepted || d.Code != CodeRejectedSameWiFiLANWAN {
			t.Fatalf("expected Wi-Fi worker sharing Host PublicIP to be REJECTED, got %+v", d)
		}
	})

	t.Run("reject_lan_worker_with_same_default_gateway", func(t *testing.T) {
		d := EvaluateWorker(host, WorkerWANInfo{
			WorkerID:       "win-w3",
			WANTransport:   "ethernet",
			PublicIP:       "", // Even if public IP lookup failed
			DefaultGateway: "192.168.1.1",
			SelfTestOK:     true,
		})
		if d.Accepted || d.Code != CodeRejectedSameWiFiLANWAN {
			t.Fatalf("expected LAN worker sharing Host DefaultGateway to be REJECTED, got %+v", d)
		}
	})

	t.Run("keep_wifi_worker_on_separate_isp", func(t *testing.T) {
		d := EvaluateWorker(host, WorkerWANInfo{
			WorkerID:       "win-w4",
			WANTransport:   "wifi",
			PublicIP:       "42.114.200.88",
			DefaultGateway: "192.168.88.1",
			SelfTestOK:     true,
		})
		if !d.Accepted || d.Code != CodeAcceptedDistinctWAN {
			t.Fatalf("expected Wi-Fi worker on distinct ISP to be ACCEPTED, got %+v", d)
		}
	})

	t.Run("reject_worker_failing_dual_nic_selftest", func(t *testing.T) {
		d := EvaluateWorker(host, WorkerWANInfo{
			WorkerID:       "and-pad-02",
			DeviceModel:    "M2105K81AC",
			WANTransport:   "cellular",
			PublicIP:       "171.255.1.2",
			SelfTestOK:     false,
			SelfTestReason: "ROM ngắt Wi-Fi khi bật Cellular requestNetwork",
		})
		if d.Accepted || d.Code != CodeRejectedSelfTestFailed {
			t.Fatalf("expected worker failing self-test to be REJECTED, got %+v", d)
		}
	})
}
