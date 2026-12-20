package scheduler

import (
	"context"
	"math"
	"sort"
	"strings"
	"sync"
	"time"
)

// TrafficClass separates latency-sensitive traffic (Layer 1) from throughput traffic (Layer 2).
type TrafficClass int

const (
	// ClassLatencySensitive (Layer 1): DNS, gaming, VoIP, SSH/RDP, small interactive flows.
	// Routed strictly to the lowest-RTT active path.
	ClassLatencySensitive TrafficClass = 1
	// ClassBulkThroughput (Layer 2): Downloads, streaming, multi-stream aggregation.
	// Distributed proportionally across Local Path + Workers by dynamic weight w_i.
	ClassBulkThroughput TrafficClass = 2
)

// FlowHint describes a flow's protocol and destination port for 2-layer classification.
type FlowHint struct {
	Protocol     string // "tcp" | "udp"
	DstPort      uint16
	Interactive  bool
	ExpectedSize int64 // bytes (optional)
}

// ClassifyFlow assigns Layer 1 (latency-sensitive) or Layer 2 (bulk throughput).
func ClassifyFlow(h FlowHint) TrafficClass {
	if h.Interactive {
		return ClassLatencySensitive
	}
	proto := strings.ToLower(strings.TrimSpace(h.Protocol))
	switch h.DstPort {
	case 53, 853, 123, 22, 3389, 3478, 3479, 5060, 5061:
		// DNS, DoT, NTP, SSH, RDP, STUN/TURN/VoIP
		return ClassLatencySensitive
	}
	// Small non-QUIC UDP flows (gaming / VoIP / control) -> Layer 1
	if proto == "udp" && h.DstPort != 443 && h.DstPort != 80 {
		return ClassLatencySensitive
	}
	if h.ExpectedSize > 0 && h.ExpectedSize <= 32*1024 {
		return ClassLatencySensitive
	}
	return ClassBulkThroughput
}

type pathEntry struct {
	metrics PathMetrics
	bucket  *DynamicTokenBucket
	swrrCur float64 // Smooth Weighted Round-Robin running accumulator
}

// Scheduler implements the 2-layer Adaptive Bonding scheduler with unified treatment
// of Host Local Paths and paired Workers, dynamic w_i recomputation (500-1000ms),
// and per-path DynamicTokenBucket Bufferbloat Guard.
type Scheduler struct {
	mu                sync.Mutex
	paths             map[string]*pathEntry
	guardCfg          GuardConfig
	recomputeInterval time.Duration
	cancel            context.CancelFunc
}

// NewScheduler creates a 2-layer scheduler with default 90% goodput cap, 18ms bloat guard, and 750ms weight interval.
func NewScheduler(guardCfg GuardConfig, recomputeInterval time.Duration) *Scheduler {
	if guardCfg.GoodputCapPct <= 0 {
		guardCfg = DefaultGuardConfig()
	}
	if recomputeInterval < 500*time.Millisecond || recomputeInterval > 1000*time.Millisecond {
		if recomputeInterval <= 0 {
			recomputeInterval = 750 * time.Millisecond
		}
	}
	return &Scheduler{
		paths:             make(map[string]*pathEntry),
		guardCfg:          guardCfg,
		recomputeInterval: recomputeInterval,
	}
}

// Start begins periodic dynamic weight recomputation (every 500-1000ms).
func (s *Scheduler) Start(parent context.Context) {
	s.Stop()
	ctx, cancel := context.WithCancel(parent)
	s.mu.Lock()
	s.cancel = cancel
	interval := s.recomputeInterval
	s.mu.Unlock()

	go func() {
		ticker := time.NewTicker(interval)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case now := <-ticker.C:
				s.RecomputeWeights(now)
			}
		}
	}()
}

// Stop halts background weight recomputation.
func (s *Scheduler) Stop() {
	s.mu.Lock()
	cancel := s.cancel
	s.cancel = nil
	s.mu.Unlock()
	if cancel != nil {
		cancel()
	}
}

// UpdateGuardConfig dynamically updates GoodputCapPct and BloatThresholdMs across all paths.
func (s *Scheduler) UpdateGuardConfig(goodputCapPct float64, bloatThresholdMs float64) {
	s.mu.Lock()
	if goodputCapPct > 0 && goodputCapPct <= 1.0 {
		s.guardCfg.GoodputCapPct = goodputCapPct
	}
	if bloatThresholdMs > 0 {
		s.guardCfg.BloatThresholdMs = bloatThresholdMs
	}
	cfg := s.guardCfg
	for _, p := range s.paths {
		p.bucket.UpdateConfig(cfg)
	}
	s.mu.Unlock()
	s.RecomputeWeights(time.Now())
}

// UpsertPath registers or updates a Local Path or Worker Path in the scheduler.
func (s *Scheduler) UpsertPath(m PathMetrics, now time.Time) {
	if now.IsZero() {
		now = time.Now()
	}
	if m.ThermalCapPct <= 0 {
		m.ThermalCapPct = 1.0
	}
	if m.BaselineRTTMs <= 0 && m.CurrentRTTMs > 0 {
		m.BaselineRTTMs = m.CurrentRTTMs
	}
	if m.PeakGoodputBps <= 0 {
		m.PeakGoodputBps = math.Min(m.WANBytesPerSec, m.LinkBytesPerSec)
		if m.PeakGoodputBps <= 0 {
			m.PeakGoodputBps = math.Max(m.WANBytesPerSec, m.LinkBytesPerSec)
		}
	}

	s.mu.Lock()
	defer s.mu.Unlock()

	e, ok := s.paths[m.PathID]
	if !ok {
		e = &pathEntry{
			metrics: m,
			bucket:  NewDynamicTokenBucket(s.guardCfg, m.PeakGoodputBps, now),
		}
		s.paths[m.PathID] = e
	} else {
		e.metrics = m
	}
	s.recomputeEntryLocked(e, now)
}

// RemovePath removes a disconnected Local Path or Worker cleanly without affecting remaining paths.
func (s *Scheduler) RemovePath(pathID string) {
	s.mu.Lock()
	delete(s.paths, pathID)
	s.mu.Unlock()
}

// RecordTelemetry updates continuous EWMA measurements (goodput, RTT, loss) from live traffic
// for BOTH Host Local Path and Workers.
func (s *Scheduler) RecordTelemetry(pathID string, goodputBps, rttMs, lossRate float64, now time.Time) {
	if now.IsZero() {
		now = time.Now()
	}
	s.mu.Lock()
	defer s.mu.Unlock()

	e, ok := s.paths[pathID]
	if !ok {
		return
	}
	const alpha = 0.25
	if goodputBps > 0 {
		if e.metrics.WANBytesPerSec <= 0 {
			e.metrics.WANBytesPerSec = goodputBps
		} else {
			e.metrics.WANBytesPerSec = (1-alpha)*e.metrics.WANBytesPerSec + alpha*goodputBps
		}
		if goodputBps > e.metrics.PeakGoodputBps {
			e.metrics.PeakGoodputBps = goodputBps
		}
	}
	if rttMs > 0 {
		if e.metrics.CurrentRTTMs <= 0 {
			e.metrics.CurrentRTTMs = rttMs
		} else {
			e.metrics.CurrentRTTMs = (1-alpha)*e.metrics.CurrentRTTMs + alpha*rttMs
		}
		if e.metrics.BaselineRTTMs <= 0 || rttMs < e.metrics.BaselineRTTMs {
			e.metrics.BaselineRTTMs = rttMs
		}
	}
	if lossRate >= 0 {
		e.metrics.LossRate = clamp(lossRate, 0.0, 0.99)
	}
	s.recomputeEntryLocked(e, now)
}

// SetThermalAndDataCap updates Android Worker Thermal Guard cap (0.50-1.0) and Cellular Data Cap state.
func (s *Scheduler) SetThermalAndDataCap(pathID string, thermalCapPct float64, dataCapReached bool, now time.Time) {
	if now.IsZero() {
		now = time.Now()
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	e, ok := s.paths[pathID]
	if !ok {
		return
	}
	if thermalCapPct > 0 && thermalCapPct <= 1.0 {
		e.metrics.ThermalCapPct = thermalCapPct
	}
	e.metrics.DataCapReached = dataCapReached
	if dataCapReached {
		e.metrics.ExcludedReason = "Đã đạt giới hạn dung lượng data di động (Cellular Data Cap)"
	} else if e.metrics.ExcludedReason == "Đã đạt giới hạn dung lượng data di động (Cellular Data Cap)" {
		e.metrics.ExcludedReason = ""
	}
	s.recomputeEntryLocked(e, now)
}

// RecomputeWeights refreshes Bufferbloat Guard ceilings and dynamic weights w_i across all paths.
func (s *Scheduler) RecomputeWeights(now time.Time) {
	if now.IsZero() {
		now = time.Now()
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, e := range s.paths {
		s.recomputeEntryLocked(e, now)
	}
}

func (s *Scheduler) recomputeEntryLocked(e *pathEntry, now time.Time) {
	peak := e.metrics.PeakGoodputBps
	if peak <= 0 {
		peak = math.Min(e.metrics.WANBytesPerSec, e.metrics.LinkBytesPerSec)
	}
	capBps, bloat := e.bucket.UpdateFromTelemetry(
		peak,
		e.metrics.BaselineRTTMs,
		e.metrics.CurrentRTTMs,
		e.metrics.ThermalCapPct,
		now,
	)
	e.metrics.EffectiveCapBps = capBps
	e.metrics.BloatActive = bloat
	e.metrics.Weight = ComputeWeight(e.metrics)
	e.metrics.LastUpdatedMs = now.UnixMilli()
}

// SelectPath chooses the best path for a flow according to the 2-layer scheduler rules:
//   - ClassLatencySensitive (Layer 1): lowest CurrentRTTMs active path (preferring non-bloated & Local Path on ties).
//   - ClassBulkThroughput (Layer 2): Smooth Weighted Round-Robin proportional to w_i across Local Path + Workers.
func (s *Scheduler) SelectPath(class TrafficClass, packetBytes int, now time.Time) (PathMetrics, bool) {
	if now.IsZero() {
		now = time.Now()
	}
	s.mu.Lock()
	defer s.mu.Unlock()

	if class == ClassLatencySensitive {
		var best *pathEntry
		for _, e := range s.paths {
			if !e.metrics.Active || e.metrics.DataCapReached || e.metrics.CurrentRTTMs <= 0 {
				continue
			}
			if best == nil {
				best = e
				continue
			}
			// Prefer non-bloated path if RTT difference is small; otherwise strictly lowest CurrentRTTMs.
			if e.metrics.CurrentRTTMs < best.metrics.CurrentRTTMs-0.5 {
				best = e
			} else if math.Abs(e.metrics.CurrentRTTMs-best.metrics.CurrentRTTMs) <= 0.5 {
				if !e.metrics.BloatActive && best.metrics.BloatActive {
					best = e
				} else if e.metrics.Kind == PathLocal && best.metrics.Kind != PathLocal {
					best = e
				}
			}
		}
		if best == nil {
			return PathMetrics{}, false
		}
		if packetBytes > 0 {
			best.bucket.Allow(packetBytes, now)
		}
		return best.metrics, true
	}

	// Layer 2: Smooth Weighted Round-Robin over w_i
	eligible := make([]*pathEntry, 0, len(s.paths))
	totalWeight := 0.0
	for _, e := range s.paths {
		if !e.metrics.Active || e.metrics.DataCapReached || e.metrics.Weight <= 0 {
			continue
		}
		eligible = append(eligible, e)
		totalWeight += e.metrics.Weight
	}
	if len(eligible) == 0 {
		return PathMetrics{}, false
	}

	// Deterministic ordering before SWRR selection.
	sort.Slice(eligible, func(i, j int) bool {
		return eligible[i].metrics.PathID < eligible[j].metrics.PathID
	})

	// Pick highest SWRR accumulator among token-available paths; fallback to highest accumulator if all saturated.
	var chosen *pathEntry
	var fallback *pathEntry
	for _, e := range eligible {
		e.swrrCur += e.metrics.Weight
		if fallback == nil || e.swrrCur > fallback.swrrCur {
			fallback = e
		}
		if packetBytes <= 0 || e.bucket.WaitDuration(packetBytes, now) == 0 {
			if chosen == nil || e.swrrCur > chosen.swrrCur {
				chosen = e
			}
		}
	}
	if chosen == nil {
		chosen = fallback
	}
	chosen.swrrCur -= totalWeight
	if packetBytes > 0 {
		chosen.bucket.Allow(packetBytes, now)
	}
	return chosen.metrics, true
}

// AllowBytes checks/consumes bytes against a specific path's Bufferbloat Guard DynamicTokenBucket.
func (s *Scheduler) AllowBytes(pathID string, bytes int, now time.Time) bool {
	s.mu.Lock()
	e, ok := s.paths[pathID]
	s.mu.Unlock()
	if !ok {
		return false
	}
	return e.bucket.Allow(bytes, now)
}

// Snapshot returns a deterministic snapshot of all paths (Local Paths first, then Workers).
func (s *Scheduler) Snapshot() []PathMetrics {
	s.mu.Lock()
	out := make([]PathMetrics, 0, len(s.paths))
	for _, e := range s.paths {
		out = append(out, e.metrics)
	}
	s.mu.Unlock()
	sort.Slice(out, func(i, j int) bool {
		if out[i].Kind != out[j].Kind {
			return out[i].Kind == PathLocal
		}
		return out[i].PathID < out[j].PathID
	})
	return out
}

// GuardConfigSnapshot returns active guard parameters.
func (s *Scheduler) GuardConfigSnapshot() GuardConfig {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.guardCfg
}
