package striping

import (
	"math"
	"sync"
	"time"
)

const (
	// DefaultReorderCapacity is the power-of-two ring buffer size (512 slots, within 256-512 target).
	DefaultReorderCapacity = 512
	MinReorderCapacity     = 256
	MaxReorderCapacity     = 2048

	DefaultMinHoldWindow = 10 * time.Millisecond
	DefaultMaxHoldWindow = 30 * time.Millisecond
)

// ReorderConfig configures the Adaptive Reordering Buffer & Skip-Timeout behavior.
type ReorderConfig struct {
	// Capacity is the ring buffer slot count (rounded up to power of 2, clamped to [256, 2048]).
	Capacity int
	// MinHold is the lower clamp for T_hold (default 10ms).
	MinHold time.Duration
	// MaxHold is the upper clamp for T_hold (default 30ms).
	MaxHold time.Duration
}

// DefaultReorderConfig returns the M2.2 standard 512-slot ring buffer with 10-30ms dynamic hold window.
func DefaultReorderConfig() ReorderConfig {
	return ReorderConfig{
		Capacity: DefaultReorderCapacity,
		MinHold:  DefaultMinHoldWindow,
		MaxHold:  DefaultMaxHoldWindow,
	}
}

// ReorderStats reports live reordering and Skip-Timeout telemetry.
type ReorderStats struct {
	NextExpectedSeq uint64
	HoldWindowMs    float64
	BufferedCount   int
	InOrderDirect   uint64 // Delivered immediately with 0ms added delay
	ReorderedOK     uint64 // Arrived out-of-order and released in-order after gap closed
	SkippedGaps     uint64 // Missing packets skipped on Skip-Timeout (anti-HoL)
	OverflowSkips   uint64 // Gaps skipped due to ring capacity overflow
	LateDropped     uint64 // Packets arriving after their seq was already skipped
	NonDataMarked   uint64 // Non-data control/keepalive seq numbers bridged cleanly
}

type reorderSlot struct {
	present   bool
	nonData   bool
	seq       uint64
	payload   []byte
	arrivedAt time.Time
}

// ReorderBuffer implements a symmetric ring-buffer Adaptive Reordering Buffer with Skip-Timeout
// for both Host (Downlink) and duo-vps-relay (Uplink).
//
// Invariants:
//   - Packets matching nextExpectedSeq are released immediately (0ms added delay).
//   - Early packets (seq > nextExpectedSeq) are held at most T_hold = clamp(1.5*|RTT_max - RTT_min| + 2*Jitter, MinHold, MaxHold).
//   - On Skip-Timeout, the missing seq is skipped, contiguous waiting packets are flushed immediately,
//     and TCP SACK recovers the lost packet without tunnel-level ARQ HoL blocking.
type ReorderBuffer struct {
	mu           sync.Mutex
	ring         []reorderSlot
	mask         uint64
	capacity     uint64
	minHold      time.Duration
	maxHold      time.Duration
	holdWindow   time.Duration
	initialized  bool
	nextExpected uint64
	buffered     int
	gapSince     time.Time

	inOrderDirect uint64
	reorderedOK   uint64
	skippedGaps   uint64
	overflowSkips uint64
	lateDropped   uint64
	nonDataMarked uint64
}

// NewReorderBuffer creates an Adaptive Reordering Buffer with the given config.
func NewReorderBuffer(cfg ReorderConfig) *ReorderBuffer {
	capVal := cfg.Capacity
	if capVal <= 0 {
		capVal = DefaultReorderCapacity
	}
	if capVal < MinReorderCapacity {
		capVal = MinReorderCapacity
	}
	if capVal > MaxReorderCapacity {
		capVal = MaxReorderCapacity
	}
	// Round up to next power of 2 for fast bitmask indexing.
	pow2 := uint64(1)
	for pow2 < uint64(capVal) {
		pow2 <<= 1
	}

	minHold := cfg.MinHold
	if minHold <= 0 {
		minHold = DefaultMinHoldWindow
	}
	maxHold := cfg.MaxHold
	if maxHold < minHold {
		maxHold = DefaultMaxHoldWindow
		if maxHold < minHold {
			maxHold = minHold
		}
	}

	return &ReorderBuffer{
		ring:       make([]reorderSlot, pow2),
		mask:       pow2 - 1,
		capacity:   pow2,
		minHold:    minHold,
		maxHold:    maxHold,
		holdWindow: minHold,
	}
}

// ComputeAdaptiveHoldWindow computes:
//
//	T_hold = clamp(1.5 * |RTT_max - RTT_min| + 2 * Jitter, minHold, maxHold)
func ComputeAdaptiveHoldWindow(minRTTMs, maxRTTMs, jitterMs float64, minHold, maxHold time.Duration) time.Duration {
	if minHold <= 0 {
		minHold = DefaultMinHoldWindow
	}
	if maxHold < minHold {
		maxHold = minHold
	}
	skew := math.Abs(maxRTTMs - minRTTMs)
	if jitterMs < 0 {
		jitterMs = 0
	}
	ms := 1.5*skew + 2.0*jitterMs
	d := time.Duration(ms * float64(time.Millisecond))
	if d < minHold {
		return minHold
	}
	if d > maxHold {
		return maxHold
	}
	return d
}

// UpdateNetworkStats updates T_hold dynamically from live path RTT skew and jitter.
func (rb *ReorderBuffer) UpdateNetworkStats(minRTTMs, maxRTTMs, jitterMs float64) time.Duration {
	d := ComputeAdaptiveHoldWindow(minRTTMs, maxRTTMs, jitterMs, rb.minHold, rb.maxHold)
	rb.mu.Lock()
	rb.holdWindow = d
	rb.mu.Unlock()
	return d
}

// HoldWindow returns the current active Skip-Timeout duration T_hold.
func (rb *ReorderBuffer) HoldWindow() time.Duration {
	rb.mu.Lock()
	defer rb.mu.Unlock()
	return rb.holdWindow
}

// MarkNonData bridges a non-data sequence number (e.g. Keepalive/Control/filtered packet)
// so it never creates a false gap in the Data stream.
func (rb *ReorderBuffer) MarkNonData(seq uint64, now time.Time) [][]byte {
	if now.IsZero() {
		now = time.Now()
	}
	rb.mu.Lock()
	defer rb.mu.Unlock()

	rb.nonDataMarked++
	if !rb.initialized || seq < rb.nextExpected {
		return nil
	}
	if seq == rb.nextExpected {
		rb.nextExpected++
		out := rb.drainContiguousLocked(nil)
		rb.refreshGapSinceLocked()
		return out
	}

	var out [][]byte
	if seq-rb.nextExpected >= rb.capacity {
		out = rb.advanceToFitLocked(seq, out)
	}
	idx := seq & rb.mask
	slot := &rb.ring[idx]
	if !slot.present {
		slot.present = true
		slot.nonData = true
		slot.seq = seq
		slot.payload = nil
		slot.arrivedAt = now
		rb.buffered++
	}
	return rb.flushExpiredLocked(now, out)
}

// Insert accepts a decrypted data packet with GlobalSeq and returns zero or more in-order packets
// ready for immediate delivery.
//
// If seq == nextExpected, it is returned immediately with 0ms delay along with any contiguous
// packets waiting in the ring buffer.
func (rb *ReorderBuffer) Insert(seq uint64, payload []byte, now time.Time) [][]byte {
	if now.IsZero() {
		now = time.Now()
	}
	rb.mu.Lock()
	defer rb.mu.Unlock()

	if !rb.initialized {
		rb.initialized = true
		rb.nextExpected = seq + 1
		rb.inOrderDirect++
		return [][]byte{payload}
	}

	// Late packet whose seq was already skipped by Skip-Timeout -> drop to keep TCP stream monotonic.
	if seq < rb.nextExpected {
		rb.lateDropped++
		return nil
	}

	// Fast path: arrived in exact order -> 0ms added delay!
	if seq == rb.nextExpected {
		rb.nextExpected++
		rb.inOrderDirect++
		out := make([][]byte, 1, 4)
		out[0] = payload
		out = rb.drainContiguousLocked(out)
		rb.refreshGapSinceLocked()
		return out
	}

	// Out-of-order early arrival (seq > nextExpected): buffer in ring slot.
	var out [][]byte
	if seq-rb.nextExpected >= rb.capacity {
		out = rb.advanceToFitLocked(seq, out)
		// After advancing, seq might now match nextExpected directly.
		if seq == rb.nextExpected {
			rb.nextExpected++
			rb.inOrderDirect++
			out = append(out, payload)
			out = rb.drainContiguousLocked(out)
			rb.refreshGapSinceLocked()
			return out
		}
	}

	idx := seq & rb.mask
	slot := &rb.ring[idx]
	if !slot.present {
		slot.present = true
		slot.nonData = false
		slot.seq = seq
		slot.payload = payload
		slot.arrivedAt = now
		rb.buffered++
	}
	if rb.gapSince.IsZero() {
		rb.gapSince = now
	}

	return rb.flushExpiredLocked(now, out)
}

// FlushExpired applies Skip-Timeout: if the head gap has waited >= T_hold, skips the missing packet(s)
// and releases all contiguous buffered packets immediately.
func (rb *ReorderBuffer) FlushExpired(now time.Time) [][]byte {
	if now.IsZero() {
		now = time.Now()
	}
	rb.mu.Lock()
	defer rb.mu.Unlock()
	return rb.flushExpiredLocked(now, nil)
}

// NextExpiry returns the timestamp when the current head gap will hit Skip-Timeout,
// or zero time if no packets are waiting.
func (rb *ReorderBuffer) NextExpiry() time.Time {
	rb.mu.Lock()
	defer rb.mu.Unlock()
	if rb.buffered == 0 || rb.gapSince.IsZero() {
		return time.Time{}
	}
	return rb.gapSince.Add(rb.holdWindow)
}

// Stats returns a thread-safe snapshot of ReorderBuffer telemetry.
func (rb *ReorderBuffer) Stats() ReorderStats {
	rb.mu.Lock()
	defer rb.mu.Unlock()
	return ReorderStats{
		NextExpectedSeq: rb.nextExpected,
		HoldWindowMs:    float64(rb.holdWindow.Microseconds()) / 1000.0,
		BufferedCount:   rb.buffered,
		InOrderDirect:   rb.inOrderDirect,
		ReorderedOK:     rb.reorderedOK,
		SkippedGaps:     rb.skippedGaps,
		OverflowSkips:   rb.overflowSkips,
		LateDropped:     rb.lateDropped,
		NonDataMarked:   rb.nonDataMarked,
	}
}

func (rb *ReorderBuffer) drainContiguousLocked(out [][]byte) [][]byte {
	for rb.buffered > 0 {
		idx := rb.nextExpected & rb.mask
		slot := &rb.ring[idx]
		if !slot.present || slot.seq != rb.nextExpected {
			break
		}
		if !slot.nonData && slot.payload != nil {
			out = append(out, slot.payload)
			rb.reorderedOK++
		}
		*slot = reorderSlot{}
		rb.buffered--
		rb.nextExpected++
	}
	return out
}

func (rb *ReorderBuffer) flushExpiredLocked(now time.Time, out [][]byte) [][]byte {
	for rb.buffered > 0 && !rb.gapSince.IsZero() && now.Sub(rb.gapSince) >= rb.holdWindow {
		// Skip the missing head seq (Skip-Timeout -> no tunnel ARQ, let TCP SACK recover).
		rb.skippedGaps++
		rb.nextExpected++
		out = rb.drainContiguousLocked(out)
		rb.refreshGapSinceLocked()
	}
	return out
}

func (rb *ReorderBuffer) advanceToFitLocked(targetSeq uint64, out [][]byte) [][]byte {
	minNext := targetSeq - rb.capacity + 1
	for rb.nextExpected < minNext {
		idx := rb.nextExpected & rb.mask
		slot := &rb.ring[idx]
		if slot.present && slot.seq == rb.nextExpected {
			if !slot.nonData && slot.payload != nil {
				out = append(out, slot.payload)
				rb.reorderedOK++
			}
			*slot = reorderSlot{}
			rb.buffered--
		} else {
			rb.overflowSkips++
		}
		rb.nextExpected++
	}
	out = rb.drainContiguousLocked(out)
	// If no intermediate packets remain buffered, resync directly to targetSeq instead of stalling on empty slots.
	if rb.buffered == 0 && rb.nextExpected < targetSeq {
		rb.overflowSkips += targetSeq - rb.nextExpected
		rb.nextExpected = targetSeq
	}
	rb.refreshGapSinceLocked()
	return out
}

func (rb *ReorderBuffer) refreshGapSinceLocked() {
	if rb.buffered == 0 {
		rb.gapSince = time.Time{}
		return
	}
	// Find the earliest arrival timestamp among buffered waiting slots so Skip-Timeout
	// accurately bounds how long the oldest blocked packet has waited behind the current gap.
	var earliest time.Time
	for i := range rb.ring {
		slot := &rb.ring[i]
		if !slot.present {
			continue
		}
		if earliest.IsZero() || slot.arrivedAt.Before(earliest) {
			earliest = slot.arrivedAt
		}
	}
	rb.gapSince = earliest
}
