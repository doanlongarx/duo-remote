package striping

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"testing"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/scheduler"
)

func makeTCPv4Packet(srcPort, dstPort uint16, flags byte, payloadLen int) []byte {
	ihl := 20
	tcpLen := 20
	total := ihl + tcpLen + payloadLen
	pkt := make([]byte, total)
	pkt[0] = 0x45
	binary.BigEndian.PutUint16(pkt[2:4], uint16(total))
	pkt[8] = 64
	pkt[9] = 6 // TCP
	copy(pkt[12:16], []byte{10, 251, 0, 2})
	copy(pkt[16:20], []byte{1, 1, 1, 2})
	binary.BigEndian.PutUint16(pkt[20:22], srcPort)
	binary.BigEndian.PutUint16(pkt[22:24], dstPort)
	pkt[32] = 0x50 // TCP data offset = 5 (20 bytes)
	pkt[33] = flags
	return pkt
}

func makeUDPv4Packet(srcPort, dstPort uint16, payloadLen int) []byte {
	total := 20 + 8 + payloadLen
	pkt := make([]byte, total)
	pkt[0] = 0x45
	binary.BigEndian.PutUint16(pkt[2:4], uint16(total))
	pkt[8] = 64
	pkt[9] = 17 // UDP
	copy(pkt[12:16], []byte{10, 251, 0, 2})
	copy(pkt[16:20], []byte{1, 1, 1, 1})
	binary.BigEndian.PutUint16(pkt[20:22], srcPort)
	binary.BigEndian.PutUint16(pkt[22:24], dstPort)
	binary.BigEndian.PutUint16(pkt[24:26], uint16(8+payloadLen))
	return pkt
}

func TestReorderBufferInOrderOutOfOrderAndSkipTimeout(t *testing.T) {
	rb := NewReorderBuffer(DefaultReorderConfig())
	t0 := time.Unix(1_700_000_000, 0)

	// Verify adaptive hold window formula: clamp(1.5*|RTTmax-RTTmin| + 2*Jitter, 10ms, 30ms).
	if w := rb.UpdateNetworkStats(15, 16, 1); w != 10*time.Millisecond {
		t.Fatalf("small skew expected clamped 10ms, got %v", w)
	}
	// |35-15|=20 -> 1.5*20 + 2*5 = 40ms -> clamped to 30ms.
	if w := rb.UpdateNetworkStats(15, 35, 5); w != 30*time.Millisecond {
		t.Fatalf("large skew expected clamped 30ms, got %v", w)
	}
	// |25-15|=10 -> 1.5*10 + 2*2.5 = 20ms.
	if w := rb.UpdateNetworkStats(15, 25, 2.5); w != 20*time.Millisecond {
		t.Fatalf("mid skew expected 20ms, got %v", w)
	}

	// 1) In-order fast path: seq=1 and seq=2 deliver immediately with 0ms wait.
	out := rb.Insert(1, []byte("p1"), t0)
	if len(out) != 1 || !bytes.Equal(out[0], []byte("p1")) {
		t.Fatalf("seq=1 immediate delivery failed: %v", out)
	}
	out = rb.Insert(2, []byte("p2"), t0.Add(time.Millisecond))
	if len(out) != 1 || !bytes.Equal(out[0], []byte("p2")) {
		t.Fatalf("seq=2 immediate delivery failed: %v", out)
	}

	// 2) Out-of-order arrivals: seq=4 and seq=5 arrive before seq=3 -> buffered.
	if out := rb.Insert(4, []byte("p4"), t0.Add(2*time.Millisecond)); len(out) != 0 {
		t.Fatalf("seq=4 should wait for seq=3, got %d packets", len(out))
	}
	if out := rb.Insert(5, []byte("p5"), t0.Add(3*time.Millisecond)); len(out) != 0 {
		t.Fatalf("seq=5 should wait for seq=3, got %d packets", len(out))
	}

	// Missing seq=3 arrives within T_hold (20ms) -> delivers [p3, p4, p5] in exact order!
	out = rb.Insert(3, []byte("p3"), t0.Add(10*time.Millisecond))
	if len(out) != 3 || string(out[0]) != "p3" || string(out[1]) != "p4" || string(out[2]) != "p5" {
		t.Fatalf("expected [p3 p4 p5], got %q", out)
	}

	// 3) Non-data bridge (e.g. Keepalive at seq=6) advances cleanly when seq=7 arrives.
	if out := rb.Insert(7, []byte("p7"), t0.Add(11*time.Millisecond)); len(out) != 0 {
		t.Fatalf("seq=7 should wait for seq=6")
	}
	out = rb.MarkNonData(6, t0.Add(12*time.Millisecond))
	if len(out) != 1 || string(out[0]) != "p7" {
		t.Fatalf("MarkNonData(6) should flush [p7], got %q", out)
	}

	// 4) Skip-Timeout (anti-HoL): seq=8 is permanently dropped; seq=9 and seq=10 arrive at t+15ms.
	gapStart := t0.Add(15 * time.Millisecond)
	if out := rb.Insert(9, []byte("p9"), gapStart); len(out) != 0 {
		t.Fatalf("seq=9 should buffer behind missing seq=8")
	}
	if out := rb.Insert(10, []byte("p10"), gapStart.Add(2*time.Millisecond)); len(out) != 0 {
		t.Fatalf("seq=10 should buffer behind missing seq=8")
	}
	// At +19ms (< 20ms T_hold), still waiting.
	if out := rb.FlushExpired(gapStart.Add(19 * time.Millisecond)); len(out) != 0 {
		t.Fatalf("should not skip before T_hold=20ms, got %q", out)
	}
	// At +20ms (== T_hold), Skip-Timeout triggers: skips seq=8 and flushes [p9, p10]!
	out = rb.FlushExpired(gapStart.Add(20 * time.Millisecond))
	if len(out) != 2 || string(out[0]) != "p9" || string(out[1]) != "p10" {
		t.Fatalf("Skip-Timeout expected [p9 p10], got %q", out)
	}

	// 5) Late arrival of already-skipped seq=8 must be dropped (not break monotonic delivery).
	if out := rb.Insert(8, []byte("p8-late"), gapStart.Add(25*time.Millisecond)); len(out) != 0 {
		t.Fatalf("late seq=8 must be dropped, got %q", out)
	}

	st := rb.Stats()
	if st.InOrderDirect != 3 || st.ReorderedOK != 5 || st.SkippedGaps != 1 || st.LateDropped != 1 || st.BufferedCount != 0 {
		t.Fatalf("unexpected ReorderStats: %+v", st)
	}
}

func TestStripingSchedulerLayer1EDFWeightsAndSkewExclusion(t *testing.T) {
	sched := NewStripingScheduler(DefaultStripingSchedulerConfig())
	now := time.Unix(1_700_000_000, 0)

	// Path 0: 15ms RTT, 15 Mbps (1.875 MB/s)
	// Path 1: 35ms RTT, 25 Mbps (3.125 MB/s)
	// Path 2: 120ms RTT, 30 Mbps -> |120 - 15| = 105ms > 80ms -> MUST be excluded from single-stream striping!
	sched.UpsertPath(StripingPathMetrics{
		PathID:          0,
		DisplayName:     "Local-WiFi",
		Active:          true,
		WANBytesPerSec:  15 * 1000 * 1000 / 8,
		LinkBytesPerSec: 100 * 1000 * 1000 / 8,
		BaselineRTTMs:   15,
		CurrentRTTMs:    15,
		JitterMs:        2,
		LossRate:        0.001,
	}, now)
	sched.UpsertPath(StripingPathMetrics{
		PathID:          1,
		DisplayName:     "Worker1-4G",
		Active:          true,
		WANBytesPerSec:  25 * 1000 * 1000 / 8,
		LinkBytesPerSec: 100 * 1000 * 1000 / 8,
		BaselineRTTMs:   35,
		CurrentRTTMs:    35,
		JitterMs:        5,
		LossRate:        0.005,
	}, now)
	sched.UpsertPath(StripingPathMetrics{
		PathID:          2,
		DisplayName:     "Slow-Path-120ms",
		Active:          true,
		WANBytesPerSec:  30 * 1000 * 1000 / 8,
		LinkBytesPerSec: 100 * 1000 * 1000 / 8,
		BaselineRTTMs:   120,
		CurrentRTTMs:    120,
		JitterMs:        10,
	}, now)

	snap := sched.Snapshot()
	if len(snap) != 3 {
		t.Fatalf("expected 3 paths in snapshot, got %d", len(snap))
	}
	if snap[0].ExcludedBySkew || snap[1].ExcludedBySkew {
		t.Fatalf("paths 0 and 1 (delta=20ms <= 80ms) must NOT be excluded: %+v", snap)
	}
	if !snap[2].ExcludedBySkew || snap[2].Weight != 0 {
		t.Fatalf("path 2 (delta=105ms > 80ms) MUST be excluded with weight=0: %+v", snap[2])
	}

	// Verify 90% goodput cap ceiling is applied to EffectiveCapBps.
	wantCap0 := float64(15*1000*1000/8) * 0.90
	if snap[0].EffectiveCapBps > wantCap0*1.001 {
		t.Fatalf("path 0 effective cap %.0f exceeds 90%% ceiling %.0f", snap[0].EffectiveCapBps, wantCap0)
	}

	// Layer 1 packets (DNS, TCP SYN, TCP pure ACK) MUST go exclusively to lowest-RTT Path 0.
	dnsPkt := makeUDPv4Packet(55555, 53, 32)
	synPkt := makeTCPv4Packet(55555, 5201, 0x02, 0)
	ackPkt := makeTCPv4Packet(55555, 5201, 0x10, 0)
	if ClassifyIPv4Packet(dnsPkt) != scheduler.ClassLatencySensitive ||
		ClassifyIPv4Packet(synPkt) != scheduler.ClassLatencySensitive ||
		ClassifyIPv4Packet(ackPkt) != scheduler.ClassLatencySensitive {
		t.Fatal("DNS/SYN/pure-ACK must classify as ClassLatencySensitive")
	}
	for i := 0; i < 20; i++ {
		for _, pkt := range [][]byte{dnsPkt, synPkt, ackPkt} {
			sel, ok := sched.SelectPath(pkt, now.Add(time.Duration(i)*time.Millisecond))
			if !ok || sel.PathID != 0 {
				t.Fatalf("Layer 1 packet routed to path %d, want lowest-RTT path 0", sel.PathID)
			}
		}
	}

	// Layer 2 bulk TCP data segments (1300B payload) must stripe across BOTH Path 0 and Path 1
	// proportionally to capacity via EDF, and NEVER use excluded Path 2.
	dataPkt := makeTCPv4Packet(55555, 5201, 0x18, 1300)
	if ClassifyIPv4Packet(dataPkt) != scheduler.ClassBulkThroughput {
		t.Fatal("bulk TCP data must classify as ClassBulkThroughput")
	}

	counts := map[uint16]int{}
	simNow := now
	for i := 0; i < 400; i++ {
		sel, ok := sched.SelectPath(dataPkt, simNow)
		if !ok {
			t.Fatal("SelectPath returned false")
		}
		counts[sel.PathID]++
		// Advance simulated clock by 300us (~35 Mbps aggregate packet rate).
		simNow = simNow.Add(300 * time.Microsecond)
	}

	if counts[2] != 0 {
		t.Fatalf("skew-excluded path 2 received %d bulk packets, want 0", counts[2])
	}
	if counts[0] < 80 || counts[1] < 160 {
		t.Fatalf("expected proportional EDF split across Path 0 (15M) and Path 1 (25M), got counts=%v", counts)
	}
	if counts[1] <= counts[0] {
		t.Fatalf("higher-capacity Path 1 (25M) should carry more packets than Path 0 (15M): counts=%v", counts)
	}

	// Trigger Bufferbloat Guard on Path 0 (+20ms RTT inflation above baseline 15ms -> 35ms).
	sched.UpsertPath(StripingPathMetrics{
		PathID:          0,
		DisplayName:     "Local-WiFi",
		Active:          true,
		WANBytesPerSec:  15 * 1000 * 1000 / 8,
		LinkBytesPerSec: 100 * 1000 * 1000 / 8,
		BaselineRTTMs:   15,
		CurrentRTTMs:    35, // +20ms >= 18ms threshold
		JitterMs:        4,
	}, simNow)
	snapAfterBloat := sched.Snapshot()
	if !snapAfterBloat[0].BloatActive {
		t.Fatalf("expected BloatActive=true on Path 0 after +20ms RTT spike: %+v", snapAfterBloat[0])
	}
	if snapAfterBloat[0].EffectiveCapBps > wantCap0*1.001 {
		t.Fatalf("Bufferbloat Guard failed to cap Path 0 to <=90%%: got %.0f > %.0f", snapAfterBloat[0].EffectiveCapBps, wantCap0)
	}
}

func TestReorderBufferOverflowRecovery(t *testing.T) {
	rb := NewReorderBuffer(ReorderConfig{Capacity: 256, MinHold: 10 * time.Millisecond, MaxHold: 30 * time.Millisecond})
	t0 := time.Unix(1_700_000_000, 0)
	rb.Insert(1, []byte("p1"), t0)
	// Jump ahead by 300 (> capacity 256) without waiting for timeout -> must advance safely without panic/stall.
	out := rb.Insert(301, []byte("p301"), t0.Add(time.Millisecond))
	if len(out) == 0 || string(out[len(out)-1]) != "p301" {
		t.Fatalf("overflow jump should deliver p301 cleanly, got %q", out)
	}
	st := rb.Stats()
	if st.OverflowSkips == 0 {
		t.Fatalf("expected OverflowSkips > 0, got %+v", st)
	}
	// Subsequent in-order packet seq=302 delivers immediately.
	out2 := rb.Insert(302, []byte(fmt.Sprintf("p%d", 302)), t0.Add(2*time.Millisecond))
	if len(out2) != 1 || string(out2[0]) != "p302" {
		t.Fatalf("seq=302 failed after overflow recovery: %q", out2)
	}
}
