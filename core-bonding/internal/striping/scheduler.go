package striping

import (
	"encoding/binary"
	"math"
	"sort"
	"sync"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/scheduler"
)

const (
	// DefaultMaxRTTSkewMs excludes any path from single-stream striping whose RTT differs
	// from the fastest active path by more than 80ms (prevents slow paths from stalling TCP).
	DefaultMaxRTTSkewMs = 80.0

	// DefaultStripingBurstWindowSec limits per-path pacing burst to 40ms to smooth OS timer jitter
	// while still strictly enforcing the 90% goodput ceiling and Bufferbloat Guard.
	DefaultStripingBurstWindowSec = 0.040
)

// ClassifyIPv4Packet inspects an IPv4 packet's L3/L4 headers to assign Layer 1 (latency-sensitive)
// vs Layer 2 (bulk throughput eligible for per-packet striping).
//
// Layer 1 (lowest-RTT path):
//   - ICMP (proto 1)
//   - DNS / DoT / NTP / STUN / VoIP UDP ports and small non-HTTP/QUIC UDP packets
//   - TCP handshake / teardown / reset (SYN, FIN, RST) and pure TCP ACKs (0-byte TCP payload)
//   - Interactive SSH (22) and RDP (3389)
//
// Layer 2 (EDF + w_i + 90% DynamicTokenBucket striping):
//   - TCP data segments (including Single-stream TCP bulk flows such as iperf3 / HTTP downloads)
//   - Bulk UDP flows
func ClassifyIPv4Packet(pkt []byte) scheduler.TrafficClass {
	if len(pkt) < 20 || (pkt[0]>>4) != 4 {
		return scheduler.ClassBulkThroughput
	}
	ihl := int(pkt[0]&0x0F) * 4
	if ihl < 20 || ihl > len(pkt) {
		return scheduler.ClassBulkThroughput
	}
	totalLen := int(binary.BigEndian.Uint16(pkt[2:4]))
	if totalLen <= 0 || totalLen > len(pkt) {
		totalLen = len(pkt)
	}
	proto := pkt[9]

	switch proto {
	case 1: // ICMP
		return scheduler.ClassLatencySensitive

	case 17: // UDP
		if len(pkt) < ihl+8 {
			return scheduler.ClassLatencySensitive
		}
		srcPort := binary.BigEndian.Uint16(pkt[ihl : ihl+2])
		dstPort := binary.BigEndian.Uint16(pkt[ihl+2 : ihl+4])
		if isLatencyPort(srcPort) || isLatencyPort(dstPort) {
			return scheduler.ClassLatencySensitive
		}
		if totalLen <= 256 && dstPort != 443 && srcPort != 443 && dstPort != 80 && srcPort != 80 {
			return scheduler.ClassLatencySensitive
		}
		return scheduler.ClassBulkThroughput

	case 6: // TCP
		if len(pkt) < ihl+20 {
			return scheduler.ClassLatencySensitive
		}
		srcPort := binary.BigEndian.Uint16(pkt[ihl : ihl+2])
		dstPort := binary.BigEndian.Uint16(pkt[ihl+2 : ihl+4])
		tcpHdrLen := int(pkt[ihl+12]>>4) * 4
		if tcpHdrLen < 20 {
			tcpHdrLen = 20
		}
		tcpFlags := pkt[ihl+13]
		const (
			tcpFIN = 0x01
			tcpSYN = 0x02
			tcpRST = 0x04
		)
		// Handshake/control segments go strictly over lowest-RTT path.
		if tcpFlags&(tcpSYN|tcpFIN|tcpRST) != 0 {
			return scheduler.ClassLatencySensitive
		}
		// Pure ACKs (no TCP payload) go over lowest-RTT path so TCP ACK clocking stays crisp.
		payloadLen := totalLen - ihl - tcpHdrLen
		if payloadLen <= 0 {
			return scheduler.ClassLatencySensitive
		}
		if isLatencyPort(srcPort) || isLatencyPort(dstPort) {
			return scheduler.ClassLatencySensitive
		}
		return scheduler.ClassBulkThroughput
	}

	return scheduler.ClassBulkThroughput
}

func isLatencyPort(port uint16) bool {
	switch port {
	case 22, 53, 123, 853, 3389, 3478, 3479, 5060, 5061:
		return true
	default:
		return false
	}
}

// StripingPathMetrics carries live WAN/Link/RTT/Jitter/Loss metrics for one striping path.
type StripingPathMetrics struct {
	PathID          uint16  `json:"pathId"`
	DisplayName     string  `json:"displayName"`
	Active          bool    `json:"active"`
	WANBytesPerSec  float64 `json:"wanBytesPerSec"`
	LinkBytesPerSec float64 `json:"linkBytesPerSec"`
	PeakGoodputBps  float64 `json:"peakGoodputBps"`
	BaselineRTTMs   float64 `json:"baselineRttMs"`
	CurrentRTTMs    float64 `json:"currentRttMs"`
	JitterMs        float64 `json:"jitterMs"`
	LossRate        float64 `json:"lossRate"`
	ThermalCapPct   float64 `json:"thermalCapPct"`
	DataCapReached  bool    `json:"dataCapReached"`

	// Derived telemetry populated by StripingScheduler.
	Weight          float64 `json:"weight"`
	EffectiveCapBps float64 `json:"effectiveCapBps"`
	BloatActive     bool    `json:"bloatActive"`
	ExcludedBySkew  bool    `json:"excludedBySkew"`
	PacketsAssigned uint64  `json:"packetsAssigned"`
	BytesAssigned   uint64  `json:"bytesAssigned"`
}

// PathSelection is the result of StripingScheduler.SelectPath.
type PathSelection struct {
	PathID            uint16
	Class             scheduler.TrafficClass
	EstimatedArriveAt time.Time
	PaceWait          time.Duration
}

type stripingPathEntry struct {
	metrics           StripingPathMetrics
	bucket            *scheduler.DynamicTokenBucket
	virtualDrainUntil time.Time
}

// StripingSchedulerConfig configures the M2.2 Per-Packet Striping Scheduler.
type StripingSchedulerConfig struct {
	Guard        scheduler.GuardConfig
	MaxRTTSkewMs float64
}

// DefaultStripingSchedulerConfig returns 90% goodput ceiling, 18ms Bufferbloat Guard, and 80ms max RTT skew.
func DefaultStripingSchedulerConfig() StripingSchedulerConfig {
	g := scheduler.DefaultGuardConfig()
	g.BurstWindowSec = DefaultStripingBurstWindowSec
	return StripingSchedulerConfig{
		Guard:        g,
		MaxRTTSkewMs: DefaultMaxRTTSkewMs,
	}
}

// StripingScheduler implements symmetric Per-Packet Striping (Host Uplink & VPS Downlink):
//   - Layer 1 (DNS, TCP SYN/FIN/RST/pure-ACK): lowest-RTT active path.
//   - Layer 2 (bulk / Single-stream TCP): Earliest-Delivery-First (EDF) combining RTT/2 + queue drain,
//     dynamic weight w_i = min(WAN_i, Link_i)*(1-loss_i)*(1/RTT_i)*thermalCap, and per-path 90% DynamicTokenBucket.
//   - Automatic single-stream skew exclusion when |RTT_i - RTT_min| > MaxRTTSkewMs (default 80ms).
type StripingScheduler struct {
	mu           sync.Mutex
	cfg          StripingSchedulerConfig
	paths        map[uint16]*stripingPathEntry
	maxRTTSkewMs float64
}

// NewStripingScheduler constructs a Per-Packet Striping Scheduler.
func NewStripingScheduler(cfg StripingSchedulerConfig) *StripingScheduler {
	if cfg.Guard.GoodputCapPct <= 0 {
		cfg.Guard = DefaultStripingSchedulerConfig().Guard
	}
	if cfg.MaxRTTSkewMs <= 0 {
		cfg.MaxRTTSkewMs = DefaultMaxRTTSkewMs
	}
	return &StripingScheduler{
		cfg:          cfg,
		paths:        make(map[uint16]*stripingPathEntry),
		maxRTTSkewMs: cfg.MaxRTTSkewMs,
	}
}

// UpsertPath registers or updates a path's telemetry, weight w_i, Bufferbloat Guard bucket, and skew status.
func (s *StripingScheduler) UpsertPath(m StripingPathMetrics, now time.Time) {
	if now.IsZero() {
		now = time.Now()
	}
	if m.ThermalCapPct <= 0 || m.ThermalCapPct > 1.0 {
		m.ThermalCapPct = 1.0
	}
	if m.LinkBytesPerSec <= 0 {
		m.LinkBytesPerSec = m.WANBytesPerSec
	}
	if m.WANBytesPerSec <= 0 {
		m.WANBytesPerSec = m.LinkBytesPerSec
	}
	if m.PeakGoodputBps <= 0 {
		m.PeakGoodputBps = math.Min(m.WANBytesPerSec, m.LinkBytesPerSec)
	}
	if m.BaselineRTTMs <= 0 && m.CurrentRTTMs > 0 {
		m.BaselineRTTMs = m.CurrentRTTMs
	}

	s.mu.Lock()
	defer s.mu.Unlock()

	entry, exists := s.paths[m.PathID]
	if !exists {
		entry = &stripingPathEntry{
			metrics: m,
			bucket:  scheduler.NewDynamicTokenBucket(s.cfg.Guard, m.PeakGoodputBps, now),
		}
		s.paths[m.PathID] = entry
	} else {
		m.PacketsAssigned = entry.metrics.PacketsAssigned
		m.BytesAssigned = entry.metrics.BytesAssigned
		if m.BaselineRTTMs > 0 && entry.metrics.BaselineRTTMs > 0 && entry.metrics.BaselineRTTMs < m.BaselineRTTMs {
			m.BaselineRTTMs = entry.metrics.BaselineRTTMs
		}
		entry.metrics = m
	}

	s.recomputeLocked(now)
}

// UpdatePathRTT updates live RTT and EWMA jitter from keepalive probes and refreshes Bufferbloat Guard + skew state.
func (s *StripingScheduler) UpdatePathRTT(pathID uint16, rttMs float64, now time.Time) {
	if rttMs <= 0 {
		return
	}
	if now.IsZero() {
		now = time.Now()
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	e, ok := s.paths[pathID]
	if !ok {
		return
	}
	prev := e.metrics.CurrentRTTMs
	if prev <= 0 {
		e.metrics.CurrentRTTMs = rttMs
		e.metrics.BaselineRTTMs = rttMs
	} else {
		diff := math.Abs(rttMs - prev)
		e.metrics.JitterMs = e.metrics.JitterMs*0.75 + diff*0.25
		e.metrics.CurrentRTTMs = prev*0.7 + rttMs*0.3
		if e.metrics.BaselineRTTMs <= 0 || rttMs < e.metrics.BaselineRTTMs {
			e.metrics.BaselineRTTMs = rttMs
		}
	}
	s.recomputeLocked(now)
}

// RemovePath removes a disconnected path from striping.
func (s *StripingScheduler) RemovePath(pathID uint16) {
	s.mu.Lock()
	delete(s.paths, pathID)
	s.recomputeLocked(time.Now())
	s.mu.Unlock()
}

// Recompute refreshes weights w_i, 90% Bufferbloat Guard ceilings, and >80ms RTT skew exclusions.
func (s *StripingScheduler) Recompute(now time.Time) {
	if now.IsZero() {
		now = time.Now()
	}
	s.mu.Lock()
	s.recomputeLocked(now)
	s.mu.Unlock()
}

func (s *StripingScheduler) recomputeLocked(now time.Time) {
	minRTT := math.MaxFloat64
	for _, e := range s.paths {
		if !e.metrics.Active || e.metrics.DataCapReached {
			continue
		}
		if e.metrics.CurrentRTTMs > 0 && e.metrics.CurrentRTTMs < minRTT {
			minRTT = e.metrics.CurrentRTTMs
		}
	}

	for _, e := range s.paths {
		m := &e.metrics
		capBps, bloat := e.bucket.UpdateFromTelemetry(
			m.PeakGoodputBps,
			m.BaselineRTTMs,
			m.CurrentRTTMs,
			m.ThermalCapPct,
			now,
		)
		m.EffectiveCapBps = capBps
		m.BloatActive = bloat

		if m.Active && !m.DataCapReached && minRTT < math.MaxFloat64 && m.CurrentRTTMs > 0 {
			m.ExcludedBySkew = math.Abs(m.CurrentRTTMs-minRTT) > s.maxRTTSkewMs
		} else {
			m.ExcludedBySkew = false
		}

		// Reuse exact Phase 1 weight formula w_i = min(WAN_i, Link_i)*(1-loss_i)*(1/RTT_i)*thermalCap
		pm := scheduler.PathMetrics{
			Active:          m.Active && !m.ExcludedBySkew,
			WANBytesPerSec:  m.WANBytesPerSec,
			LinkBytesPerSec: m.LinkBytesPerSec,
			CurrentRTTMs:    m.CurrentRTTMs,
			LossRate:        m.LossRate,
			ThermalCapPct:   m.ThermalCapPct,
			DataCapReached:  m.DataCapReached,
		}
		m.Weight = scheduler.ComputeWeight(pm)
	}
}

// RTTStats returns (minRTTMs, maxRTTMs, maxJitterMs) across all active non-skew-excluded striping paths.
func (s *StripingScheduler) RTTStats() (minRTTMs, maxRTTMs, maxJitterMs float64, ok bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	minRTTMs = math.MaxFloat64
	for _, e := range s.paths {
		m := e.metrics
		if !m.Active || m.DataCapReached || m.ExcludedBySkew || m.CurrentRTTMs <= 0 {
			continue
		}
		ok = true
		if m.CurrentRTTMs < minRTTMs {
			minRTTMs = m.CurrentRTTMs
		}
		if m.CurrentRTTMs > maxRTTMs {
			maxRTTMs = m.CurrentRTTMs
		}
		if m.JitterMs > maxJitterMs {
			maxJitterMs = m.JitterMs
		}
	}
	if !ok {
		return 0, 0, 0, false
	}
	return minRTTMs, maxRTTMs, maxJitterMs, true
}

// SelectPath selects the optimal PathID for pkt using 2-layer classification + EDF + w_i + 90% TokenBucket.
// Returns (selection, true) or (zero, false) if no active path exists.
func (s *StripingScheduler) SelectPath(pkt []byte, now time.Time) (PathSelection, bool) {
	class := ClassifyIPv4Packet(pkt)
	return s.SelectPathForClass(class, len(pkt), now)
}

// SelectPathForClass selects a path explicitly for the given TrafficClass and packet byte length.
func (s *StripingScheduler) SelectPathForClass(class scheduler.TrafficClass, pktBytes int, now time.Time) (PathSelection, bool) {
	if now.IsZero() {
		now = time.Now()
	}
	if pktBytes <= 0 {
		pktBytes = 64
	}

	s.mu.Lock()
	defer s.mu.Unlock()

	if len(s.paths) == 0 {
		return PathSelection{}, false
	}

	// Layer 1: Latency-sensitive packets (DNS, TCP SYN/FIN/RST/pure-ACK) always take the lowest-RTT active path.
	if class == scheduler.ClassLatencySensitive {
		var best *stripingPathEntry
		for _, e := range s.paths {
			if !e.metrics.Active || e.metrics.DataCapReached {
				continue
			}
			if best == nil || rttOrDefault(e.metrics.CurrentRTTMs) < rttOrDefault(best.metrics.CurrentRTTMs) ||
				(rttOrDefault(e.metrics.CurrentRTTMs) == rttOrDefault(best.metrics.CurrentRTTMs) && e.metrics.PathID < best.metrics.PathID) {
				best = e
			}
		}
		if best == nil {
			return PathSelection{}, false
		}
		// Account bytes in bucket without blocking tiny control/ACK packets.
		_ = best.bucket.Allow(pktBytes, now)
		best.metrics.PacketsAssigned++
		best.metrics.BytesAssigned += uint64(pktBytes)
		owd := time.Duration(rttOrDefault(best.metrics.CurrentRTTMs) * 0.5 * float64(time.Millisecond))
		return PathSelection{
			PathID:            best.metrics.PathID,
			Class:             class,
			EstimatedArriveAt: now.Add(owd),
			PaceWait:          0,
		}, true
	}

	// Layer 2: Bulk / Single-stream TCP per-packet striping via EDF + w_i + 90% DynamicTokenBucket.
	// Account for full encrypted UDP wire size (payload + 36B striping overhead) against the 90% ceiling.
	wireBytes := pktBytes + TotalOverhead
	var best *stripingPathEntry
	var bestArrive time.Time
	var bestFinish time.Time

	for _, e := range s.paths {
		m := e.metrics
		if !m.Active || m.DataCapReached || m.ExcludedBySkew {
			continue
		}

		effRate := m.EffectiveCapBps
		if effRate <= 0 {
			effRate = math.Min(m.WANBytesPerSec, m.LinkBytesPerSec) * s.cfg.Guard.GoodputCapPct
		}
		loss := m.LossRate
		if loss < 0 {
			loss = 0
		}
		if loss > 0.99 {
			loss = 0.99
		}
		// Scale effective serialization rate by (1 - loss_i) so lossy paths carry proportionally less traffic.
		effectiveGoodputRate := math.Max(64*1024, effRate*(1.0-loss))
		txDur := time.Duration((float64(wireBytes) / effectiveGoodputRate) * float64(time.Second))

		bucketWait := e.bucket.WaitDuration(wireBytes, now)
		start := now
		if e.virtualDrainUntil.After(start) {
			start = e.virtualDrainUntil
		}
		if bucketReady := now.Add(bucketWait); bucketReady.After(start) {
			start = bucketReady
		}

		txFinish := start.Add(txDur)
		owd := time.Duration(rttOrDefault(m.CurrentRTTMs) * 0.5 * float64(time.Millisecond))
		estArrive := txFinish.Add(owd)

		if best == nil {
			best = e
			bestArrive = estArrive
			bestFinish = txFinish
			continue
		}

		// Primary criterion: Earliest-Delivery-First (EDF).
		// Tie-breaker within 500 microseconds: prefer higher dynamic weight w_i.
		delta := estArrive.Sub(bestArrive)
		if delta < -500*time.Microsecond ||
			(delta <= 500*time.Microsecond && m.Weight > best.metrics.Weight) ||
			(delta <= 500*time.Microsecond && m.Weight == best.metrics.Weight && m.PathID < best.metrics.PathID) {
			best = e
			bestArrive = estArrive
			bestFinish = txFinish
		}
	}

	if best == nil {
		return PathSelection{}, false
	}

	// Reserve wireBytes from 90% DynamicTokenBucket so every transmitted packet is strictly paced
	// to <= 90% of peak goodput (preventing queue buildup & Bufferbloat).
	paceWait := best.bucket.Reserve(wireBytes, now)
	if paceWait < 0 {
		paceWait = 0
	}

	best.virtualDrainUntil = bestFinish
	best.metrics.PacketsAssigned++
	best.metrics.BytesAssigned += uint64(pktBytes)

	return PathSelection{
		PathID:            best.metrics.PathID,
		Class:             class,
		EstimatedArriveAt: bestArrive,
		PaceWait:          paceWait,
	}, true
}

// Snapshot returns all paths sorted by PathID for telemetry and diagnostics.
func (s *StripingScheduler) Snapshot() []StripingPathMetrics {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]StripingPathMetrics, 0, len(s.paths))
	for _, e := range s.paths {
		out = append(out, e.metrics)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].PathID < out[j].PathID })
	return out
}

func rttOrDefault(rttMs float64) float64 {
	if rttMs <= 0 {
		return 20.0
	}
	return rttMs
}
