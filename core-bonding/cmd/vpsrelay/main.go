package main

import (
	"encoding/json"
	"flag"
	"fmt"
	"os"

	"github.com/doanlongarx/duo-remote/core-bonding/internal/config"
	"github.com/doanlongarx/duo-remote/core-bonding/internal/striping"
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
	checkOnly := flag.Bool("check", false, "print M2.0 scaffold status JSON and exit")
	configPath := flag.String("config", "", "path to duo-vps-relay.json configuration file")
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
			Milestone:             "M2.0-scaffold",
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
		fmt.Printf("duo-vps-relay %s: config valid (listen=%s tun=%s mtu=%d maxClients=%d fec=%v)\n",
			config.CoreVersion, cfg.ListenAddr, cfg.TUNCIDR, cfg.MTU, cfg.MaxClients, cfg.FECEnabled)
		fmt.Println("M2.0 scaffold mode: UDP relay/TUN/NAT engine will be enabled in M2.1+.")
		return
	}

	fmt.Printf("duo-vps-relay %s (M2.0 scaffold, %s=%v)\n",
		config.CoreVersion, config.VPSFlagEnvName, config.IsVPSFlagEnabledFromEnv())
	flag.Usage()
}
