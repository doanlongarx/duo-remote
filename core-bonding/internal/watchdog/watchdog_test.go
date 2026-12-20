package watchdog

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"testing"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/tunwin"
)

func hasRoute(routes []tunwin.RouteEntry, prefix string) bool {
	for _, r := range routes {
		if r.Prefix == prefix {
			return true
		}
	}
	return false
}

func TestSplitRoutesNeverTouchOriginalDefaultAndFailOpenOnEngineKill(t *testing.T) {
	dir := t.TempDir()
	mockTablePath := filepath.Join(dir, "routes.json")
	statePath := filepath.Join(dir, "route-backup.json")
	hbPath := filepath.Join(dir, "heartbeat.json")

	backend := &FileMockRouteBackend{FilePath: mockTablePath}
	// Seed original Windows Host Wi-Fi default route 0.0.0.0/0
	origDefault := tunwin.RouteEntry{
		Prefix:  "0.0.0.0/0",
		NextHop: "192.168.1.1",
		IfIndex: 5,
		Metric:  25,
		Kind:    "original_default",
	}
	if err := backend.AddRoute(origDefault); err != nil {
		t.Fatalf("seed original route: %v", err)
	}

	// Launch a real dummy child process representing the Packet Engine
	var cmd *exec.Cmd
	if runtime.GOOS == "windows" {
		cmd = exec.Command("cmd", "/C", "ping -n 30 127.0.0.1 >NUL")
	} else {
		cmd = exec.Command("sleep", "30")
	}
	if err := cmd.Start(); err != nil {
		t.Fatalf("start dummy engine process: %v", err)
	}
	defer func() {
		if cmd.Process != nil {
			_ = cmd.Process.Kill()
			_, _ = cmd.Process.Wait()
		}
	}()
	enginePID := cmd.Process.Pid

	// Apply /1 split routes + LAN/Worker bypass routes
	rm := tunwin.NewRouteManager(backend)
	_, err := rm.ApplySplitRoutes(tunwin.ApplyConfig{
		StateFilePath:          statePath,
		EnginePID:              enginePID,
		TunAdapterName:         "DUO-Bonding",
		TunIfIndex:             99,
		TunIPv4:                "10.250.0.1",
		OriginalDefaultIfIndex: 5,
		OriginalDefaultGateway: "192.168.1.1",
		WorkerIPs:              []string{"192.168.1.90", "192.168.1.3"},
		ControlEndpoints:       []string{"192.168.1.212"},
	})
	if err != nil {
		t.Fatalf("ApplySplitRoutes: %v", err)
	}

	routes, _ := backend.ListRoutes()
	if !hasRoute(routes, "0.0.0.0/0") || !hasRoute(routes, "0.0.0.0/1") || !hasRoute(routes, "128.0.0.0/1") || !hasRoute(routes, "192.168.1.90/32") {
		t.Fatalf("expected original 0.0.0.0/0 + /1 split routes + Worker bypass, got %+v", routes)
	}

	// Write fresh heartbeat for the live engine PID
	if err := WriteHeartbeat(hbPath, HeartbeatPayload{
		EnginePID:      enginePID,
		UpdatedAtMs:    time.Now().UnixMilli(),
		Active:         true,
		RouteStatePath: statePath,
	}); err != nil {
		t.Fatalf("WriteHeartbeat: %v", err)
	}

	recoveredCh := make(chan RecoveryReport, 1)
	sup := &Supervisor{
		HeartbeatPath:  hbPath,
		RouteStatePath: statePath,
		Timeout:        2 * time.Second,
		PollInterval:   100 * time.Millisecond,
		RouteMgr:       rm,
		OnRecovered:    func(rep RecoveryReport) { recoveredCh <- rep },
	}

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go sup.Run(ctx, true)

	// Confirm watchdog does NOT spuriously fire while engine is alive & heartbeat fresh
	time.Sleep(250 * time.Millisecond)
	select {
	case rep := <-recoveredCh:
		t.Fatalf("watchdog fired prematurely while engine was healthy: %+v", rep)
	default:
	}

	// SIMULATE ENGINE CRASH: Hard-kill the engine process!
	killTime := time.Now()
	if err := cmd.Process.Kill(); err != nil {
		t.Fatalf("kill dummy engine: %v", err)
	}
	_, _ = cmd.Process.Wait()

	// Watchdog MUST detect crash and remove 0.0.0.0/1 & 128.0.0.0/1 within 2 seconds
	select {
	case rep := <-recoveredCh:
		elapsed := time.Since(killTime)
		if rep.Reason != "engine_process_exited_or_killed" {
			t.Fatalf("unexpected recovery reason: %+v", rep)
		}
		if elapsed > 2*time.Second {
			t.Fatalf("Fail-Open took too long: %v", elapsed)
		}
	case <-time.After(3 * time.Second):
		t.Fatal("timed out waiting for Watchdog Fail-Open after engine crash")
	}

	// Verify /1 routes & bypass routes are GONE and original 0.0.0.0/0 Direct Mode route is INTACT!
	after, _ := backend.ListRoutes()
	if hasRoute(after, "0.0.0.0/1") || hasRoute(after, "128.0.0.0/1") || hasRoute(after, "192.168.1.90/32") {
		t.Fatalf("stale bonding routes remain after Fail-Open: %+v", after)
	}
	if !hasRoute(after, "0.0.0.0/0") {
		t.Fatalf("original Direct Mode default route 0.0.0.0/0 was lost! after=%+v", after)
	}
}

func TestFailOpenOnHeartbeatFreezeTimeout(t *testing.T) {
	dir := t.TempDir()
	mockTablePath := filepath.Join(dir, "routes.json")
	statePath := filepath.Join(dir, "route-backup.json")
	hbPath := filepath.Join(dir, "heartbeat.json")

	backend := &FileMockRouteBackend{FilePath: mockTablePath}
	_ = backend.AddRoute(tunwin.RouteEntry{Prefix: "0.0.0.0/0", NextHop: "192.168.1.1", IfIndex: 5, Metric: 25})

	rm := tunwin.NewRouteManager(backend)
	_, err := rm.ApplySplitRoutes(tunwin.ApplyConfig{
		StateFilePath:          statePath,
		EnginePID:              os.Getpid(), // Alive process, but frozen heartbeat!
		TunAdapterName:         "DUO-Bonding",
		TunIfIndex:             99,
		TunIPv4:                "10.250.0.1",
		OriginalDefaultIfIndex: 5,
		OriginalDefaultGateway: "192.168.1.1",
	})
	if err != nil {
		t.Fatalf("ApplySplitRoutes: %v", err)
	}

	// Write a stale heartbeat (5 seconds old)
	_ = WriteHeartbeat(hbPath, HeartbeatPayload{
		EnginePID:      os.Getpid(),
		UpdatedAtMs:    time.Now().Add(-5 * time.Second).UnixMilli(),
		Active:         true,
		RouteStatePath: statePath,
	})

	sup := &Supervisor{
		HeartbeatPath:  hbPath,
		RouteStatePath: statePath,
		Timeout:        1500 * time.Millisecond,
		RouteMgr:       rm,
	}
	rep, recovered := sup.CheckOnce(time.Now())
	if !recovered || rep.Reason != "heartbeat_freeze_timeout" {
		t.Fatalf("expected heartbeat_freeze_timeout Fail-Open, got recovered=%v rep=%+v", recovered, rep)
	}

	after, _ := backend.ListRoutes()
	if hasRoute(after, "0.0.0.0/1") || hasRoute(after, "128.0.0.0/1") {
		t.Fatalf("expected /1 routes removed on freeze timeout, got %+v", after)
	}
	if !hasRoute(after, "0.0.0.0/0") {
		t.Fatalf("original default route missing: %+v", after)
	}
}
