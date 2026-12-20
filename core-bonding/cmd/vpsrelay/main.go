package main

import (
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"os/signal"
	"syscall"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/striping"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/vpsrelay"
)

type statusOutput struct {
	Service               string                  `json:"service"`
	Milestone             string                  `json:"milestone"`
	Version               string                  `json:"version"`
	TrueBondingVPSEnabled bool                    `json:"trueBondingVpsEnabled"`
	AdaptiveBondingFlag   bool                    `json:"adaptiveBondingEnabled"`
	WireVersion           uint8                   `json:"wireVersion"`
	WireHeaderBytes       int                     `json:"wireHeaderBytes"`
	WireTagBytes          int                     `json:"wireTagBytes"`
	WireOverheadBytes     int                     `json:"wireOverheadBytes"`
	DefaultConfig         striping.VPSRelayConfig `json:"defaultConfig"`
}

func main() {
	genKey := flag.Bool("gen-key", false, "generate a random 256-bit (64-hex) PSK and exit")
	showVersion := flag.Bool("version", false, "print duo-vps-relay version and exit")
	checkOnly := flag.Bool("check", false, "print M2.1 status JSON and exit")
	configPath := flag.String("config", "", "path to duo-vps-relay.json configuration file")
	serve := flag.Bool("serve", false, "start encrypted multi-path UDP relay listener (requires DUO_TRUE_BONDING_VPS_ENABLED=true)")
	flag.Parse()

	if *showVersion {
		fmt.Printf("duo-vps-relay %s\n", config.CoreVersion)
		return
	}

	if *genKey {
		psk, err := striping.GeneratePSKHex()
		if err != nil {
			fmt.Fprintf(os.Stderr, "error: %v\n", err)
			os.Exit(1)
		}
		fmt.Println(psk)
		return
	}

	if *checkOnly {
		out := statusOutput{
			Service:               "duo-vps-relay",
			Milestone:             "M2.1-tunnel",
			Version:               config.CoreVersion,
			TrueBondingVPSEnabled: config.IsVPSFlagEnabledFromEnv(),
			AdaptiveBondingFlag:   config.IsFlagEnabledFromEnv(),
			WireVersion:           striping.WireVersion,
			WireHeaderBytes:       striping.HeaderSize,
			WireTagBytes:          striping.TagSize,
			WireOverheadBytes:     striping.TotalOverhead,
			DefaultConfig:         striping.DefaultVPSRelayConfig(),
		}
		enc := json.NewEncoder(os.Stdout)
		enc.SetIndent("", "  ")
		_ = enc.Encode(out)
		return
	}

	if *configPath != "" {
		cfg, err := striping.LoadVPSRelayConfig(*configPath)
		if err != nil {
			fmt.Fprintf(os.Stderr, "invalid config: %v\n", err)
			os.Exit(1)
		}
		if !*serve {
			fmt.Printf("duo-vps-relay %s: config valid (listen=%s tun=%s mtu=%d maxClients=%d fec=%v)\n",
				config.CoreVersion, cfg.ListenAddr, cfg.TUNCIDR, cfg.MTU, cfg.MaxClients, cfg.FECEnabled)
			return
		}
		if !config.IsVPSFlagEnabledFromEnv() {
			fmt.Fprintf(os.Stderr, "refusing to serve: %s is disabled (default=false)\n", config.VPSFlagEnvName)
			os.Exit(2)
		}
		srv, err := vpsrelay.NewServer(cfg, vpsrelay.ServerOptions{})
		if err != nil {
			fmt.Fprintf(os.Stderr, "failed to create relay server: %v\n", err)
			os.Exit(1)
		}
		addr, err := srv.Start()
		if err != nil {
			fmt.Fprintf(os.Stderr, "failed to start relay server: %v\n", err)
			os.Exit(1)
		}
		fmt.Printf("duo-vps-relay %s listening on %s (M2.1 encrypted UDP tunnel)\n", config.CoreVersion, addr)
		sigCh := make(chan os.Signal, 1)
		signal.Notify(sigCh, syscall.SIGINT, syscall.SIGTERM)
		<-sigCh
		_ = srv.Close()
		return
	}

	fmt.Printf("duo-vps-relay %s (M2.1, %s=%v)\n",
		config.CoreVersion, config.VPSFlagEnvName, config.IsVPSFlagEnabledFromEnv())
	flag.Usage()
}
