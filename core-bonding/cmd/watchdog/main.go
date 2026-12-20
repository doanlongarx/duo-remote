package main

import (
	"flag"
	"fmt"
	"os"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/engine"
)

func main() {
	showVersion := flag.Bool("version", false, "Print watchdog version and exit")
	checkOnly := flag.Bool("check", false, "Print Milestone 0 stub status JSON and exit")
	flag.Parse()

	if *showVersion {
		fmt.Printf("duo-watchdog %s\n", config.CoreVersion)
		os.Exit(0)
	}
	if *checkOnly {
		fmt.Println(engine.StatusJSON())
		os.Exit(0)
	}

	// Milestone 0 stub: intentionally performs no SCM/Wintun/routing actions.
	fmt.Printf("duo-watchdog %s (Milestone 0 stub — %s=%v)\n",
		config.CoreVersion, config.FlagEnvName, config.IsFlagEnabledFromEnv())
}
