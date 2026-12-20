package watchdog

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"sync"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/tunwin"
)

// HeartbeatPayload is written every ~1s by the Packet Engine so independent duo-watchdog.exe
// detects crashes or hangs even if the engine UI / DLL freezes completely.
type HeartbeatPayload struct {
	EnginePID      int    `json:"enginePid"`
	UpdatedAtMs    int64  `json:"updatedAtMs"`
	Active         bool   `json:"active"`
	RouteStatePath string `json:"routeStatePath"`
	SessionID      string `json:"sessionId,omitempty"`
}

// RecoveryReport records an automatic Fail-Open or Emergency Off restoration event.
type RecoveryReport struct {
	RecoveredAtMs int64  `json:"recoveredAtMs"`
	Reason        string `json:"reason"`
	RemovedRoutes int    `json:"removedRoutes"`
	DurationMs    int64  `json:"durationMs"`
}

// WriteHeartbeat atomically persists the latest Packet Engine heartbeat.
func WriteHeartbeat(filePath string, hb HeartbeatPayload) error {
	if err := os.MkdirAll(filepath.Dir(filePath), 0o755); err != nil {
		return err
	}
	b, err := json.Marshal(hb)
	if err != nil {
		return err
	}
	tmp := filePath + ".tmp"
	if err := os.WriteFile(tmp, b, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, filePath)
}

// ReadHeartbeat loads the latest heartbeat file.
func ReadHeartbeat(filePath string) (HeartbeatPayload, error) {
	var hb HeartbeatPayload
	b, err := os.ReadFile(filePath)
	if err != nil {
		return hb, err
	}
	err = json.Unmarshal(b, &hb)
	return hb, err
}

// Supervisor runs inside independent duo-watchdog.exe, polling heartbeat + engine PID
// and restoring original routing automatically on crash or hang (Fail-Open).
type Supervisor struct {
	HeartbeatPath  string
	RouteStatePath string
	Timeout        time.Duration
	PollInterval   time.Duration
	RouteMgr       *tunwin.RouteManager
	OnRecovered    func(RecoveryReport)
}

// CheckOnce inspects current heartbeat & route state; triggers Fail-Open immediately if engine crashed or hung.
func (s *Supervisor) CheckOnce(now time.Time) (RecoveryReport, bool) {
	if now.IsZero() {
		now = time.Now()
	}
	timeout := s.Timeout
	if timeout <= 0 {
		timeout = 3 * time.Second
	}

	hb, hbErr := ReadHeartbeat(s.HeartbeatPath)
	statePath := s.RouteStatePath
	if statePath == "" && hbErr == nil {
		statePath = hb.RouteStatePath
	}

	st, stErr := tunwin.LoadState(statePath)
	if stErr != nil || !st.Active {
		// Bonding /1 routes are not active -> nothing to recover.
		return RecoveryReport{}, false
	}

	reason := ""
	pid := st.EnginePID
	if hbErr == nil && hb.EnginePID > 0 {
		pid = hb.EnginePID
	}

	if pid > 0 && !IsProcessAlive(pid) {
		reason = "engine_process_exited_or_killed"
	} else if hbErr != nil {
		// Route state is active, yet heartbeat file is missing/corrupt
		if now.UnixMilli()-st.UpdatedAtMs > timeout.Milliseconds() {
			reason = "heartbeat_missing_timeout"
		}
	} else if !hb.Active {
		reason = "heartbeat_marked_inactive_with_stale_routes"
	} else if now.UnixMilli()-hb.UpdatedAtMs > timeout.Milliseconds() {
		reason = "heartbeat_freeze_timeout"
	}

	if reason == "" {
		return RecoveryReport{}, false
	}

	t0 := time.Now()
	removed, _ := s.RouteMgr.RestoreOriginalRoutes(statePath)
	rep := RecoveryReport{
		RecoveredAtMs: time.Now().UnixMilli(),
		Reason:        reason,
		RemovedRoutes: removed,
		DurationMs:    time.Since(t0).Milliseconds(),
	}
	if s.OnRecovered != nil {
		s.OnRecovered(rep)
	}
	return rep, true
}

// Run supervises continuously until ctx is cancelled (or until first recovery when stopAfterRecovery=true).
func (s *Supervisor) Run(ctx context.Context, stopAfterRecovery bool) {
	interval := s.PollInterval
	if interval <= 0 {
		interval = 250 * time.Millisecond
	}
	ticker := time.NewTicker(interval)
	defer ticker.Stop()

	for {
		select {
		case <-ctx.Done():
			return
		case now := <-ticker.C:
			if _, recovered := s.CheckOnce(now); recovered && stopAfterRecovery {
				return
			}
		}
	}
}

// FileMockRouteBackend persists simulated routing tables to a JSON file so multi-process
// duo-watchdog.exe Fail-Open tests can verify real /1 route removal safely without altering host OS routes.
type FileMockRouteBackend struct {
	mu       sync.Mutex
	FilePath string
}

func (f *FileMockRouteBackend) load() ([]tunwin.RouteEntry, error) {
	b, err := os.ReadFile(f.FilePath)
	if err != nil {
		if os.IsNotExist(err) {
			return []tunwin.RouteEntry{}, nil
		}
		return nil, err
	}
	var list []tunwin.RouteEntry
	if err := json.Unmarshal(b, &list); err != nil {
		return nil, err
	}
	return list, nil
}

func (f *FileMockRouteBackend) save(list []tunwin.RouteEntry) error {
	if err := os.MkdirAll(filepath.Dir(f.FilePath), 0o755); err != nil {
		return err
	}
	b, err := json.MarshalIndent(list, "", "  ")
	if err != nil {
		return err
	}
	tmp := f.FilePath + ".tmp"
	if err := os.WriteFile(tmp, b, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, f.FilePath)
}

func (f *FileMockRouteBackend) AddRoute(r tunwin.RouteEntry) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	list, err := f.load()
	if err != nil {
		return err
	}
	for _, ex := range list {
		if ex.Prefix == r.Prefix && ex.IfIndex == r.IfIndex {
			return nil
		}
	}
	list = append(list, r)
	return f.save(list)
}

func (f *FileMockRouteBackend) DeleteRoute(r tunwin.RouteEntry) error {
	f.mu.Lock()
	defer f.mu.Unlock()
	list, err := f.load()
	if err != nil {
		return err
	}
	out := make([]tunwin.RouteEntry, 0, len(list))
	for _, ex := range list {
		if ex.Prefix == r.Prefix && ex.IfIndex == r.IfIndex {
			continue
		}
		out = append(out, ex)
	}
	return f.save(out)
}

func (f *FileMockRouteBackend) ListRoutes() ([]tunwin.RouteEntry, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.load()
}

func (f *FileMockRouteBackend) CloseAdapter(name string) error {
	return nil
}
