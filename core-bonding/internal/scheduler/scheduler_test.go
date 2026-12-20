package scheduler

import (
	"math"
	"testing"
	"time"
)

func TestComputeWeightFormula(t *testing.T) {
	// w_i = min(WAN_i, Link_i) * (1 - loss_i) * (1 / RTT_i)
	m := PathMetrics{
		PathID:          "worker-1",
		Kind:            PathWorker,
		Active:          true,
		WANBytesPerSec:  10_000_000, // 10 MB/s
		LinkBytesPerSec: 6_000_000,  // bottleneck at 6 MB/s
		LossRate:        0.05,       // 5% loss -> 0.95
		CurrentRTTMs:    20.0,       // 20 ms -> 1/20
		ThermalCapPct:   1.0,
	}
	got := ComputeWeight(m)
	want := 6_000_000.0 * 0.95 * (1.0 / 20.0) // 285000
	if math.Abs(got-want) > 1e-6 {
		t.Fatalf("ComputeWeight = %.6f, want %.6f", got, want)
	}

	// Verify Thermal Guard 55% scales weight down proportionally
	m.ThermalCapPct = 0.55
	gotThermal := ComputeWeight(m)
	wantThermal := want * 0.55
	if math.Abs(gotThermal-wantThermal) > 1e-6 {
		t.Fatalf("ComputeWeight(thermal=0.55) = %.6f, want %.6f", gotThermal, wantThermal)
	}

	// Verify DataCapReached zeroes weight
	m.DataCapReached = true
	if w := ComputeWeight(m); w != 0 {
		t.Fatalf("expected 0 weight when DataCapReached=true, got %.2f", w)
	}
}

func TestTwoLayerSchedulerRoutingAndWeights(t *testing.T) {
	now := time.Unix(1700000000, 0)
	sc := NewScheduler(DefaultGuardConfig(), 750*time.Millisecond)

	// Host Local Path: lower bandwidth (5 MB/s) but ultra-low RTT (10 ms) -> w_local = 5e6 * 1.0 / 10 = 500,000
	sc.UpsertPath(PathMetrics{
		PathID:          "local:wifi:Wi-Fi",
		Kind:            PathLocal,
		Transport:       "wifi",
		Active:          true,
		WANBytesPerSec:  5_000_000,
		LinkBytesPerSec: 30_000_000,
		BaselineRTTMs:   10,
		CurrentRTTMs:    10,
		LossRate:        0.0,
	}, now)

	// Worker 1 (5G): high bandwidth (20 MB/s), higher RTT (20 ms) -> w_w1 = 20e6 * 1.0 / 20 = 1,000,000 (2x local)
	sc.UpsertPath(PathMetrics{
		PathID:          "worker:and-mna-01",
		Kind:            PathWorker,
		Transport:       "cellular",
		Active:          true,
		WANBytesPerSec:  20_000_000,
		LinkBytesPerSec: 25_000_000,
		BaselineRTTMs:   20,
		CurrentRTTMs:    20,
		LossRate:        0.0,
	}, now)

	// Worker 2 (4G): 10 MB/s, 20 ms -> w_w2 = 10e6 / 20 = 500,000 (1x local)
	sc.UpsertPath(PathMetrics{
		PathID:          "worker:and-pad-02",
		Kind:            PathWorker,
		Transport:       "cellular",
		Active:          true,
		WANBytesPerSec:  10_000_000,
		LinkBytesPerSec: 20_000_000,
		BaselineRTTMs:   20,
		CurrentRTTMs:    20,
		LossRate:        0.0,
	}, now)

	// Layer 1 (DNS / gaming / VoIP): MUST always choose lowest RTT path (local:wifi:Wi-Fi at 10ms)
	if ClassifyFlow(FlowHint{Protocol: "udp", DstPort: 53}) != ClassLatencySensitive {
		t.Fatal("DNS must classify as Layer 1")
	}
	if ClassifyFlow(FlowHint{Protocol: "tcp", DstPort: 443}) != ClassBulkThroughput {
		t.Fatal("HTTPS bulk transfer must classify as Layer 2")
	}

	for i := 0; i < 20; i++ {
		p, ok := sc.SelectPath(ClassLatencySensitive, 0, now)
		if !ok || p.PathID != "local:wifi:Wi-Fi" {
			t.Fatalf("Layer 1 must route to lowest-RTT path local:wifi:Wi-Fi, got %+v", p)
		}
	}

	// Layer 2 (Bulk): weights ratio is 1 : 2 : 1 (local : mna : pad) -> over 400 picks expect ~100 : ~200 : ~100
	counts := map[string]int{}
	for i := 0; i < 400; i++ {
		p, ok := sc.SelectPath(ClassBulkThroughput, 0, now)
		if !ok {
			t.Fatal("SelectPath Layer 2 returned false")
		}
		counts[p.PathID]++
	}
	if counts["local:wifi:Wi-Fi"] != 100 || counts["worker:and-mna-01"] != 200 || counts["worker:and-pad-02"] != 100 {
		t.Fatalf("unexpected Layer 2 SWRR distribution: %+v (want 100:200:100)", counts)
	}
}

func TestDynamicTokenBucketBufferbloatGuardClampsTo90PctAtPlus20ms(t *testing.T) {
	baseTime := time.Unix(1700000000, 0)
	peakBps := 10_000_000.0 // 10 MB/s measured peak goodput
	cfg := DefaultGuardConfig() // 90% cap, 18ms threshold
	tb := NewDynamicTokenBucket(cfg, peakBps, baseTime)

	// 1. Baseline RTT = 20ms, Current RTT = 22ms (+2ms) -> no bloat
	capBps, bloat := tb.UpdateFromTelemetry(peakBps, 20.0, 22.0, 1.0, baseTime)
	if bloat {
		t.Fatal("expected bloat=false at +2ms RTT delta")
	}
	if math.Abs(capBps-9_000_000.0) > 1.0 {
		t.Fatalf("expected 90%% cap (9,000,000 B/s), got %.2f", capBps)
	}

	// 2. RTT spikes +20ms above baseline (20ms -> 40ms) -> Bufferbloat Guard MUST activate and clamp at <= 90%
	t1 := baseTime.Add(500 * time.Millisecond)
	capBps, bloat = tb.UpdateFromTelemetry(peakBps, 20.0, 40.0, 1.0, t1)
	if !bloat {
		t.Fatal("expected Bufferbloat Guard to activate at +20ms RTT spike")
	}
	if capBps > peakBps*0.90+1.0 {
		t.Fatalf("expected effective cap <= 90%% peak (9,000,000 B/s), got %.2f", capBps)
	}

	// 3. Simulate 2 seconds of sustained traffic in 10ms ticks -> delivered throughput must stay <= 90% (+initial 100ms burst)
	var allowedBytes int64
	chunk := 10_000 // 10 KB per check
	simNow := t1
	// Drain initial burst first so we measure steady-state sustained rate
	for tb.Allow(chunk, simNow) {
	}
	for ms := 10; ms <= 2000; ms += 10 {
		simNow = t1.Add(time.Duration(ms) * time.Millisecond)
		for tb.Allow(chunk, simNow) {
			allowedBytes += int64(chunk)
		}
	}
	sustainedBps := float64(allowedBytes) / 2.0
	if sustainedBps > peakBps*0.91 || sustainedBps < peakBps*0.85 {
		t.Fatalf("sustained rate under +20ms bloat = %.0f B/s, expected ~90%% of %.0f B/s (9,000,000 B/s)", sustainedBps, peakBps)
	}

	// 4. Verify Thermal Guard (55%) combines with 90% cap cleanly
	t2 := simNow.Add(500 * time.Millisecond)
	capThermal, _ := tb.UpdateFromTelemetry(peakBps, 20.0, 40.0, 0.55, t2)
	wantThermalCap := peakBps * 0.90 * 0.55
	if math.Abs(capThermal-wantThermalCap) > 1.0 {
		t.Fatalf("expected thermal+bloat cap %.0f B/s, got %.0f B/s", wantThermalCap, capThermal)
	}
}
