use std::sync::Arc;
use std::time::Duration;

use duo_iroh::{start_dial_proxy, start_host_router, HostBridgeConfig};
use tokio::io::{AsyncBufReadExt, BufReader};
use tokio::sync::RwLock;

#[tokio::main]
async fn main() {
    let args: Vec<String> = std::env::args().collect();
    if args.len() < 2 {
        eprintln!("Usage: duo-iroh serve --token <tok> [--rdp-port 3389] [--hub-port 19840]");
        eprintln!("       duo-iroh dial --addr <json> --token <tok> --target <rdp|hub> [--listen-port 0]");
        std::process::exit(1);
    }

    match args[1].as_str() {
        "serve" => run_serve(&args[2..]).await,
        "dial" => run_dial(&args[2..]).await,
        other => {
            eprintln!("Unknown subcommand: {other}");
            std::process::exit(1);
        }
    }
}

fn flag_val(args: &[String], name: &str) -> Option<String> {
    for i in 0..args.len() {
        if args[i] == name && i + 1 < args.len() {
            return Some(args[i + 1].clone());
        }
    }
    None
}

async fn run_serve(args: &[String]) {
    let token = flag_val(args, "--token").unwrap_or_default();
    let rdp_port: u16 = flag_val(args, "--rdp-port")
        .and_then(|s| s.parse().ok())
        .unwrap_or(3389);
    let hub_port: u16 = flag_val(args, "--hub-port")
        .and_then(|s| s.parse().ok())
        .unwrap_or(19840);

    let cfg = HostBridgeConfig {
        token: Arc::new(RwLock::new(token)),
        rdp_port: Arc::new(RwLock::new(rdp_port)),
        hub_port: Arc::new(RwLock::new(hub_port)),
    };

    let (router, initial_addr) = match start_host_router(cfg.clone()).await {
        Ok(res) => res,
        Err(err) => {
            println!("IROH_ERR {err}");
            std::process::exit(1);
        }
    };

    if let Ok(json) = serde_json::to_string(&initial_addr) {
        println!("IROH_ADDR {json}");
    }

    // Periodically republish EndpointAddr if relay/direct addresses update (e.g. Wi-Fi <-> 4G switch!)
    let ep_watch = router.endpoint().clone();
    let last_json = Arc::new(RwLock::new(
        serde_json::to_string(&initial_addr).unwrap_or_default(),
    ));
    let last_json_bg = last_json.clone();
    tokio::spawn(async move {
        let mut ticker = tokio::time::interval(Duration::from_secs(15));
        loop {
            ticker.tick().await;
            let addr = ep_watch.addr();
            if let Ok(json) = serde_json::to_string(&addr) {
                let mut cur = last_json_bg.write().await;
                if *cur != json {
                    *cur = json.clone();
                    println!("IROH_ADDR {json}");
                }
            }
        }
    });

    // Listen to stdin control commands from DUO Electron main process
    let stdin = BufReader::new(tokio::io::stdin());
    let mut lines = stdin.lines();
    while let Ok(Some(line)) = lines.next_line().await {
        let trimmed = line.trim();
        if trimmed == "QUIT" || trimmed == "EXIT" {
            break;
        } else if let Some(rest) = trimmed.strip_prefix("SET_TOKEN ") {
            *cfg.token.write().await = rest.trim().to_string();
        } else if let Some(rest) = trimmed.strip_prefix("SET_RDP_PORT ") {
            if let Ok(p) = rest.trim().parse::<u16>() {
                *cfg.rdp_port.write().await = p;
            }
        } else if trimmed == "GET_ADDR" {
            let addr = router.endpoint().addr();
            if let Ok(json) = serde_json::to_string(&addr) {
                println!("IROH_ADDR {json}");
            }
        }
    }

    let _ = router.shutdown().await;
}

async fn run_dial(args: &[String]) {
    let addr = flag_val(args, "--addr").unwrap_or_default();
    let token = flag_val(args, "--token").unwrap_or_default();
    let target = flag_val(args, "--target").unwrap_or_else(|| "rdp".to_string());
    let listen_port: u16 = flag_val(args, "--listen-port")
        .and_then(|s| s.parse().ok())
        .unwrap_or(0);

    match start_dial_proxy(addr, token, target, listen_port).await {
        Ok((port, stop_tx, _shared_conn)) => {
            println!("IROH_LISTEN {port}");
            let stdin = BufReader::new(tokio::io::stdin());
            let mut lines = stdin.lines();
            while let Ok(Some(line)) = lines.next_line().await {
                if line.trim() == "QUIT" || line.trim() == "EXIT" {
                    break;
                }
            }
            let _ = stop_tx.send(());
            tokio::time::sleep(Duration::from_millis(150)).await;
        }
        Err(err) => {
            println!("IROH_ERR {err}");
            std::process::exit(1);
        }
    }
}
