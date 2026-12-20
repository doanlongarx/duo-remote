//go:build windows

package main

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"path/filepath"
	"time"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/engine"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/tunwin"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/watchdog"
	"golang.org/x/sys/windows/svc"
)

type duoWatchdogSvc struct {
	sup *watchdog.Supervisor
}

func (m *duoWatchdogSvc) Execute(args []string, r <-chan svc.ChangeRequest, s chan<- svc.Status) (bool, uint32) {
	s <- svc.Status{State: svc.StartPending}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	go m.sup.Run(ctx, false)
	s <- svc.Status{State: svc.Running, Accepts: svc.AcceptStop | svc.AcceptShutdown}

	for req := range r {
		switch req.Cmd {
		case svc.Interrogate:
			s <- req.CurrentStatus
		case svc.Stop, svc.Shutdown:
			s <- svc.Status{State: svc.StopPending}
			cancel()
			return false, 0
		}
	}
	return false, 0
}

func defaultDataDir() string {
	pd := os.Getenv("ProgramData")
	if pd == "" {
		pd = os.TempDir()
	}
	return filepath.Join(pd, "DUO-Bonding")
}

func main() {
	showVersion := flag.Bool("version", false, "Print watchdog version and exit")
	checkOnly := flag.Bool("check", false, "Print core status JSON and exit")
	emergencyOff := flag.Bool("emergency-off", false, "Immediately remove /1 routes and restore Direct Mode")
	supervise := flag.Bool("supervise", false, "Run Fail-Open heartbeat/PID supervisor loop")
	once := flag.Bool("once", false, "Exit after first Fail-Open recovery (for supervised tests)")
	statePath := flag.String("state", filepath.Join(defaultDataDir(), "route-backup.json"), "Route backup JSON path")
	hbPath := flag.String("heartbeat", filepath.Join(defaultDataDir(), "heartbeat.json"), "Engine heartbeat JSON path")
	mockRoutes := flag.String("mock-routes", "", "Optional simulated route table JSON path (safe Fail-Open test mode)")
	timeoutMs := flag.Int("timeout-ms", 3000, "Heartbeat timeout in ms before Fail-Open triggers")
	reportPath := flag.String("report", "", "Optional JSON file path to record Fail-Open RecoveryReport")
	flag.Parse()

	if *showVersion {
		fmt.Printf("duo-watchdog %s\n", config.CoreVersion)
		os.Exit(0)
	}
	if *checkOnly {
		fmt.Println(engine.StatusJSON())
		os.Exit(0)
	}

	var backend tunwin.RouteBackend
	if *mockRoutes != "" {
		backend = &watchdog.FileMockRouteBackend{FilePath: *mockRoutes}
	} else {
		backend = &tunwin.WindowsRouteBackend{}
	}
	rm := tunwin.NewRouteManager(backend)

	if *emergencyOff {
		t0 := time.Now()
		removed, err := rm.RestoreOriginalRoutes(*statePath)
		rep := watchdog.RecoveryReport{
			RecoveredAtMs: time.Now().UnixMilli(),
			Reason:        "emergency_off_cli",
			RemovedRoutes: removed,
			DurationMs:    time.Since(t0).Milliseconds(),
		}
		b, _ := json.Marshal(rep)
		if *reportPath != "" {
			_ = os.WriteFile(*reportPath, b, 0o600)
		}
		fmt.Println(string(b))
		if err != nil {
			os.Exit(1)
		}
		os.Exit(0)
	}

	sup := &watchdog.Supervisor{
		HeartbeatPath:  *hbPath,
		RouteStatePath: *statePath,
		Timeout:        time.Duration(*timeoutMs) * time.Millisecond,
		PollInterval:   200 * time.Millisecond,
		RouteMgr:       rm,
		OnRecovered: func(rep watchdog.RecoveryReport) {
			b, _ := json.Marshal(rep)
			if *reportPath != "" {
				_ = os.WriteFile(*reportPath, b, 0o600)
			}
			fmt.Println(string(b))
		},
	}

	if isSvc, err := svc.IsWindowsService(); err == nil && isSvc {
		_ = svc.Run("DUOWatchdogService", &duoWatchdogSvc{sup: sup})
		return
	}

	if *supervise {
		sup.Run(context.Background(), *once)
		return
	}

	fmt.Printf("duo-watchdog %s (ready — %s=%v, admin=%v)\n",
		config.CoreVersion, config.FlagEnvName, config.IsFlagEnabledFromEnv(), tunwin.IsRunningAsAdmin())
}
