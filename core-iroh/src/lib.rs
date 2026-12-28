use std::collections::HashMap;
use std::net::{Ipv4Addr, Ipv6Addr, SocketAddr, SocketAddrV4, SocketAddrV6};
use std::str::FromStr;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use iroh::{
    endpoint::{presets, Connection, QuicTransportConfig, VarInt},
    protocol::{AcceptError, ProtocolHandler, Router},
    Endpoint, EndpointAddr, RelayMode, RelayUrl,
};
use once_cell::sync::Lazy;
use tokio::io::{AsyncBufReadExt, AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::{oneshot, RwLock};

pub const DUO_IROH_ALPN: &[u8] = b"duo/p2p/1";
pub const DUO_IROH_HOST_UDP_PORT: u16 = 19849;

const N0_PROD_RELAYS: &[(&str, &str)] = &[
    ("https://aps1-1.relay.n0.iroh.link.", "aps1-1.relay.n0.iroh.link:443"),
    ("https://euc1-1.relay.n0.iroh.link.", "euc1-1.relay.n0.iroh.link:443"),
    ("https://usw1-1.relay.n0.iroh.link.", "usw1-1.relay.n0.iroh.link:443"),
    ("https://use1-1.relay.n0.iroh.link.", "use1-1.relay.n0.iroh.link:443"),
];

/// Measures 3 TCP:443 handshakes per n0 relay in parallel and picks the true lowest-RTT region
/// (taking the minimum after warm-up DNS) so users in Vietnam/Asia ALWAYS land on Singapore (~50ms)
/// instead of accidentally locking onto US-West (~170-220ms) due to a 1-packet startup jitter!
async fn pick_fastest_n0_relay() -> Option<RelayUrl> {
    let mut handles = Vec::with_capacity(N0_PROD_RELAYS.len());
    for &(url_str, host_port) in N0_PROD_RELAYS {
        let u = url_str.to_string();
        let hp = host_port.to_string();
        handles.push(tokio::spawn(async move {
            let mut best = Duration::from_secs(10);
            for _ in 0..3 {
                let t0 = Instant::now();
                let ok = tokio::time::timeout(
                    Duration::from_millis(900),
                    TcpStream::connect(&hp),
                )
                .await;
                if let Ok(Ok(stream)) = ok {
                    drop(stream);
                    let dt = t0.elapsed();
                    if dt < best {
                        best = dt;
                    }
                }
            }
            if best < Duration::from_secs(9) {
                Some((best, u))
            } else {
                None
            }
        }));
    }

    let mut winner: Option<(Duration, String)> = None;
    for h in handles {
        if let Ok(Some((rtt, url))) = h.await {
            if winner.as_ref().map(|(b, _)| rtt < *b).unwrap_or(true) {
                winner = Some((rtt, url));
            }
        }
    }
    if let Some((rtt, url)) = winner {
        eprintln!("[duo-iroh] selected fastest relay: {url} (min TCP RTT = {}ms)", rtt.as_millis());
        RelayUrl::from_str(&url).ok()
    } else {
        None
    }
}

/// High-throughput, low-latency QUIC transport configuration tuned for 60fps Remote Desktop & video:
/// - 8 MB stream receive window / 16 MB connection receive & send window (eliminates flow-control stalls)
/// - 45 ms initial RTT (fast congestion ramp-up over Wi-Fi/4G instead of 333ms RFC default)
/// - 5 s keep-alive interval (keeps 4G/5G NAT UDP pinhole open so Direct P2P doesn't drop to Relay)
fn build_low_latency_quic_config() -> QuicTransportConfig {
    QuicTransportConfig::builder()
        .stream_receive_window(VarInt::from_u32(8 * 1024 * 1024))
        .receive_window(VarInt::from_u32(16 * 1024 * 1024))
        .send_window(16 * 1024 * 1024)
        .initial_rtt(Duration::from_millis(45))
        .keep_alive_interval(Duration::from_secs(5))
        .datagram_receive_buffer_size(Some(2 * 1024 * 1024))
        .datagram_send_buffer_size(2 * 1024 * 1024)
        .build()
}

/// 64 KB zero-delay unidirectional pump: forwards every read chunk immediately without Nagle/8KB splitting.
async fn pump_zero_delay<R, W>(mut reader: R, mut writer: W) -> std::io::Result<u64>
where
    R: AsyncRead + Unpin,
    W: AsyncWrite + Unpin,
{
    let mut buf = vec![0u8; 64 * 1024];
    let mut total = 0u64;
    loop {
        let n = reader.read(&mut buf).await?;
        if n == 0 {
            break;
        }
        writer.write_all(&buf[..n]).await?;
        total += n as u64;
    }
    Ok(total)
}

#[derive(Clone)]
pub struct HostBridgeConfig {
    pub token: Arc<RwLock<String>>,
    pub rdp_port: Arc<RwLock<u16>>,
    pub hub_port: Arc<RwLock<u16>>,
}

#[derive(Clone)]
pub struct DuoIrohHostHandler {
    pub cfg: HostBridgeConfig,
}

impl std::fmt::Debug for DuoIrohHostHandler {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("DuoIrohHostHandler").finish()
    }
}

impl ProtocolHandler for DuoIrohHostHandler {
    async fn accept(&self, connection: Connection) -> Result<(), AcceptError> {
        let remote = connection.remote_id();
        eprintln!("[duo-iroh] accepted P2P QUIC connection from {remote}");
        loop {
            let (mut quic_send, quic_recv) = match connection.accept_bi().await {
                Ok(pair) => pair,
                Err(_) => break,
            };
            let cfg = self.cfg.clone();
            tokio::spawn(async move {
                let mut reader = BufReader::new(quic_recv);
                let mut header = String::new();
                let read_res = tokio::time::timeout(
                    Duration::from_secs(6),
                    reader.read_line(&mut header),
                )
                .await;
                let Ok(Ok(n)) = read_res else {
                    let _ = quic_send.finish();
                    return;
                };
                if n == 0 {
                    let _ = quic_send.finish();
                    return;
                }
                let parts: Vec<&str> = header.trim().split_whitespace().collect();
                if parts.len() < 3 || parts[0] != "AUTH" {
                    let _ = quic_send.write_all(b"ERR BAD_HEADER\n").await;
                    let _ = quic_send.finish();
                    return;
                }
                let expected = cfg.token.read().await.clone();
                if expected.is_empty() || parts[1] != expected {
                    let _ = quic_send.write_all(b"ERR UNAUTHORIZED\n").await;
                    let _ = quic_send.finish();
                    return;
                }
                let target_port = match parts[2] {
                    "rdp" => *cfg.rdp_port.read().await,
                    "hub" => *cfg.hub_port.read().await,
                    _ => {
                        let _ = quic_send.write_all(b"ERR BAD_TARGET\n").await;
                        let _ = quic_send.finish();
                        return;
                    }
                };
                let Ok(mut tcp) = TcpStream::connect(("127.0.0.1", target_port)).await else {
                    let _ = quic_send.write_all(b"ERR TARGET_DOWN\n").await;
                    let _ = quic_send.finish();
                    return;
                };
                let _ = tcp.set_nodelay(true);
                if quic_send.write_all(b"OK\n").await.is_err() {
                    return;
                }

                // Drain any bytes buffered inside BufReader after the header line
                let buffered = reader.buffer().to_vec();
                if !buffered.is_empty() && tcp.write_all(&buffered).await.is_err() {
                    return;
                }
                let mut quic_recv_raw = reader.into_inner();
                let (mut tcp_rd, mut tcp_wr) = tcp.split();

                let c2s = async {
                    let res = pump_zero_delay(&mut quic_recv_raw, &mut tcp_wr).await;
                    let _ = tcp_wr.shutdown().await;
                    res
                };
                let s2c = async {
                    let res = pump_zero_delay(&mut tcp_rd, &mut quic_send).await;
                    let _ = quic_send.finish();
                    res
                };
                let _ = tokio::join!(c2s, s2c);
            });
        }
        Ok(())
    }
}

pub async fn start_host_router(cfg: HostBridgeConfig) -> Result<(Router, EndpointAddr), String> {
    let fastest_relay = pick_fastest_n0_relay().await;
    let relay_mode = match fastest_relay {
        Some(url) => RelayMode::custom([url]),
        None => RelayMode::Default,
    };

    // Bind fixed UDP port 19849 (IPv4 + IPv6) so a single permanent Windows Firewall rule allows
    // Direct P2P UDP hole-punching across EVERY DUO release! Fallback to ephemeral port if busy.
    let endpoint = {
        let pinned_res = Endpoint::builder(presets::N0)
            .relay_mode(relay_mode.clone())
            .transport_config(build_low_latency_quic_config())
            .clear_ip_transports()
            .bind_addr(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, DUO_IROH_HOST_UDP_PORT))
            .and_then(|b| b.bind_addr(SocketAddrV6::new(Ipv6Addr::UNSPECIFIED, DUO_IROH_HOST_UDP_PORT, 0, 0)));
        match pinned_res {
            Ok(b) => match b.bind().await {
                Ok(ep) => ep,
                Err(_) => Endpoint::builder(presets::N0)
                    .relay_mode(relay_mode)
                    .transport_config(build_low_latency_quic_config())
                    .bind()
                    .await
                    .map_err(|e| format!("iroh bind failed: {e}"))?,
            },
            Err(_) => Endpoint::builder(presets::N0)
                .relay_mode(relay_mode)
                .transport_config(build_low_latency_quic_config())
                .bind()
                .await
                .map_err(|e| format!("iroh bind failed: {e}"))?,
        }
    };
    let router = Router::builder(endpoint)
        .accept(DUO_IROH_ALPN, DuoIrohHostHandler { cfg })
        .spawn();
    let _ = tokio::time::timeout(Duration::from_secs(12), router.endpoint().online()).await;
    let addr = router.endpoint().addr();
    Ok((router, addr))
}

struct ActiveProxy {
    stop_tx: Option<oneshot::Sender<()>>,
    shared_conn: Arc<tokio::sync::Mutex<Option<Connection>>>,
}

struct ActiveHost {
    router: Router,
    cfg: HostBridgeConfig,
}

static RUNTIME: Lazy<tokio::runtime::Runtime> = Lazy::new(|| {
    tokio::runtime::Builder::new_multi_thread()
        .worker_threads(4)
        .enable_all()
        .build()
        .expect("Failed to build DUO Iroh Tokio runtime")
});

static ACTIVE_PROXIES: Lazy<Mutex<HashMap<u16, ActiveProxy>>> =
    Lazy::new(|| Mutex::new(HashMap::new()));
static ACTIVE_HOST: Lazy<Mutex<Option<ActiveHost>>> = Lazy::new(|| Mutex::new(None));
static LAST_ERROR: Lazy<Mutex<String>> = Lazy::new(|| Mutex::new(String::new()));

fn set_last_error(msg: impl Into<String>) {
    if let Ok(mut g) = LAST_ERROR.lock() {
        *g = msg.into();
    }
}

pub fn get_last_error() -> String {
    LAST_ERROR.lock().map(|g| g.clone()).unwrap_or_default()
}

/// Starts a local TCP listener on `127.0.0.1:<listen_port>` (or ephemeral if 0) that
/// connects to the remote Windows DUO host over `iroh` P2P QUIC (UDP Hole Punching + Relay fallback)
/// and forwards each TCP connection as an authenticated QUIC bi-stream to `rdp` or `hub`.
pub async fn start_dial_proxy(
    addr_json: String,
    token: String,
    target: String,
    listen_port: u16,
) -> Result<(u16, oneshot::Sender<()>, Arc<tokio::sync::Mutex<Option<Connection>>>), String> {
    let remote_addr: EndpointAddr =
        serde_json::from_str(&addr_json).map_err(|e| format!("Invalid iroh EndpointAddr JSON: {e}"))?;

    let listener = TcpListener::bind(SocketAddr::from(([127, 0, 0, 1], listen_port)))
        .await
        .map_err(|e| format!("Local TCP bind failed: {e}"))?;
    let local_port = listener
        .local_addr()
        .map_err(|e| format!("local_addr failed: {e}"))?
        .port();

    // Pin client relay to the Host's exact relay when present (e.g. Singapore aps1-1 ~54ms)
    // so both peers share the same nearest relay while hole-punching Direct P2P in parallel!
    let client_relay_mode = {
        let host_relays: Vec<RelayUrl> = remote_addr.relay_urls().cloned().collect();
        if !host_relays.is_empty() {
            RelayMode::custom(host_relays)
        } else {
            RelayMode::Default
        }
    };
    let endpoint = Endpoint::builder(presets::N0)
        .relay_mode(client_relay_mode)
        .transport_config(build_low_latency_quic_config())
        .bind()
        .await
        .map_err(|e| format!("iroh client bind failed: {e}"))?;

    // Establish initial QUIC connection immediately so errors surface early and first packet is instant!
    let conn = tokio::time::timeout(
        Duration::from_secs(12),
        endpoint.connect(remote_addr.clone(), DUO_IROH_ALPN),
    )
    .await
    .map_err(|_| "Kết nối P2P QUIC (Iroh) quá thời gian (12s).".to_string())?
    .map_err(|e| format!("Iroh P2P connect failed: {e}"))?;

    let shared_conn: Arc<tokio::sync::Mutex<Option<Connection>>> =
        Arc::new(tokio::sync::Mutex::new(Some(conn)));
    let shared_conn_ret = shared_conn.clone();

    let (stop_tx, mut stop_rx) = oneshot::channel::<()>();

    tokio::spawn(async move {
        loop {
            tokio::select! {
                _ = &mut stop_rx => {
                    break;
                }
                accept_res = listener.accept() => {
                    let Ok((mut tcp, _)) = accept_res else { break; };
                    let _ = tcp.set_nodelay(true);
                    let ep = endpoint.clone();
                    let r_addr = remote_addr.clone();
                    let tok = token.clone();
                    let tgt = target.clone();
                    let sc = shared_conn.clone();

                    tokio::spawn(async move {
                        let active_conn = {
                            let mut guard = sc.lock().await;
                            let need_reconnect = match guard.as_ref() {
                                Some(c) => c.close_reason().is_some(),
                                None => true,
                            };
                            if need_reconnect {
                                match tokio::time::timeout(
                                    Duration::from_secs(10),
                                    ep.connect(r_addr.clone(), DUO_IROH_ALPN),
                                ).await {
                                    Ok(Ok(fresh)) => {
                                        *guard = Some(fresh.clone());
                                        Some(fresh)
                                    }
                                    _ => None,
                                }
                            } else {
                                guard.clone()
                            }
                        };
                        let Some(c) = active_conn else { return; };

                        let Ok((mut quic_send, quic_recv)) = c.open_bi().await else {
                            return;
                        };
                        let auth_line = format!("AUTH {} {}\n", tok, tgt);
                        if quic_send.write_all(auth_line.as_bytes()).await.is_err() {
                            return;
                        }
                        let mut reader = BufReader::new(quic_recv);
                        let mut resp = String::new();
                        let ok_resp = matches!(
                            tokio::time::timeout(Duration::from_secs(6), reader.read_line(&mut resp)).await,
                            Ok(Ok(n)) if n > 0 && resp.trim() == "OK"
                        );
                        if !ok_resp {
                            let _ = quic_send.finish();
                            return;
                        }

                        let buffered = reader.buffer().to_vec();
                        if !buffered.is_empty() && tcp.write_all(&buffered).await.is_err() {
                            return;
                        }
                        let mut quic_recv_raw = reader.into_inner();
                        let (mut tcp_rd, mut tcp_wr) = tcp.split();

                        let l2r = async {
                            let res = pump_zero_delay(&mut tcp_rd, &mut quic_send).await;
                            let _ = quic_send.finish();
                            res
                        };
                        let r2l = async {
                            let res = pump_zero_delay(&mut quic_recv_raw, &mut tcp_wr).await;
                            let _ = tcp_wr.shutdown().await;
                            res
                        };
                        let _ = tokio::join!(l2r, r2l);
                    });
                }
            }
        }
        if let Some(c) = shared_conn.lock().await.take() {
            c.close(0u32.into(), b"stop");
        }
        endpoint.close().await;
    });

    Ok((local_port, stop_tx, shared_conn_ret))
}

pub fn start_proxy_blocking(addr_json: String, token: String, target: String) -> i32 {
    set_last_error("");
    let res = RUNTIME.block_on(start_dial_proxy(addr_json, token, target, 0));
    match res {
        Ok((port, stop_tx, shared_conn)) => {
            if let Ok(mut map) = ACTIVE_PROXIES.lock() {
                map.insert(
                    port,
                    ActiveProxy {
                        stop_tx: Some(stop_tx),
                        shared_conn,
                    },
                );
            }
            port as i32
        }
        Err(err) => {
            set_last_error(err);
            -1
        }
    }
}

pub fn get_proxy_stats(port: u16) -> String {
    let sc = {
        let Ok(map) = ACTIVE_PROXIES.lock() else {
            return String::new();
        };
        map.get(&port).map(|p| p.shared_conn.clone())
    };
    let Some(shared_conn) = sc else {
        return String::new();
    };
    let Ok(guard) = shared_conn.try_lock() else {
        return String::new();
    };
    let Some(conn) = guard.as_ref() else {
        return String::new();
    };
    let paths = conn.paths();
    let selected = paths
        .iter()
        .find(|p| p.is_selected())
        .or_else(|| paths.iter().next());
    let Some(p) = selected else {
        return String::new();
    };
    let kind = if p.is_ip() { "P2P" } else { "Relay" };
    let rtt_ms = p.rtt().as_millis();
    format!("{kind} {rtt_ms}ms")
}

pub fn stop_proxy(port: u16) {
    if let Ok(mut map) = ACTIVE_PROXIES.lock() {
        if let Some(mut entry) = map.remove(&port) {
            if let Some(tx) = entry.stop_tx.take() {
                let _ = tx.send(());
            }
        }
    }
}

pub fn stop_all_proxies() {
    if let Ok(mut map) = ACTIVE_PROXIES.lock() {
        for (_, mut entry) in map.drain() {
            if let Some(tx) = entry.stop_tx.take() {
                let _ = tx.send(());
            }
        }
    }
}

/// Starts (or updates token/port of) an in-process Iroh 1.7.0 P2P QUIC Host Router on Android
/// so ANY Android device can accept direct P2P / Relay connections from other Android or Windows
/// devices across 4G/5G/different Wi-Fi networks with zero VPS or port forwarding!
pub fn start_host_blocking(hub_port: u16, token: String) -> String {
    set_last_error("");
    if token.trim().is_empty() || hub_port == 0 {
        set_last_error("Invalid hub_port or empty token");
        return String::new();
    }

    // If host router is already running, just update token/port and return fresh EndpointAddr JSON!
    if let Ok(guard) = ACTIVE_HOST.lock() {
        if let Some(existing) = guard.as_ref() {
            let cfg = existing.cfg.clone();
            let ep = existing.router.endpoint().clone();
            let tok = token.clone();
            drop(guard);
            RUNTIME.block_on(async move {
                *cfg.token.write().await = tok;
                *cfg.hub_port.write().await = hub_port;
            });
            let addr = ep.addr();
            if let Ok(json) = serde_json::to_string(&addr) {
                return json;
            }
        }
    }

    let cfg = HostBridgeConfig {
        token: Arc::new(RwLock::new(token)),
        rdp_port: Arc::new(RwLock::new(3389)),
        hub_port: Arc::new(RwLock::new(hub_port)),
    };
    let res = RUNTIME.block_on(start_host_router(cfg.clone()));
    match res {
        Ok((router, addr)) => {
            let json = serde_json::to_string(&addr).unwrap_or_default();
            if let Ok(mut guard) = ACTIVE_HOST.lock() {
                *guard = Some(ActiveHost { router, cfg });
            }
            json
        }
        Err(err) => {
            set_last_error(err);
            String::new()
        }
    }
}

pub fn get_host_addr() -> String {
    let ep = {
        let Ok(guard) = ACTIVE_HOST.lock() else {
            return String::new();
        };
        guard.as_ref().map(|h| h.router.endpoint().clone())
    };
    let Some(ep) = ep else {
        return String::new();
    };
    serde_json::to_string(&ep.addr()).unwrap_or_default()
}

pub fn stop_host() {
    let prev = ACTIVE_HOST.lock().ok().and_then(|mut g| g.take());
    if let Some(host) = prev {
        RUNTIME.spawn(async move {
            let _ = host.router.shutdown().await;
        });
    }
}

// ===== Android JNI Bindings (com.duo.remote.network.DuoIrohBridge) =====
#[cfg(target_os = "android")]
mod android_jni {
    use super::*;
    use jni::objects::{JClass, JString};
    use jni::sys::{jint, jstring};
    use jni::JNIEnv;

    #[no_mangle]
    pub extern "system" fn Java_com_duo_remote_network_DuoIrohBridge_nativeVersion<'local>(
        env: JNIEnv<'local>,
        _class: JClass<'local>,
    ) -> jstring {
        env.new_string("iroh-1.7.0")
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }

    #[no_mangle]
    pub extern "system" fn Java_com_duo_remote_network_DuoIrohBridge_nativeGetLastError<'local>(
        env: JNIEnv<'local>,
        _class: JClass<'local>,
    ) -> jstring {
        let err = get_last_error();
        env.new_string(err)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }

    #[no_mangle]
    pub extern "system" fn Java_com_duo_remote_network_DuoIrohBridge_nativeStartProxy<'local>(
        mut env: JNIEnv<'local>,
        _class: JClass<'local>,
        addr_json: JString<'local>,
        token: JString<'local>,
        target: JString<'local>,
    ) -> jint {
        let Ok(a) = env.get_string(&addr_json).map(|s| s.to_string_lossy().into_owned()) else {
            set_last_error("Invalid addr_json string");
            return -1;
        };
        let Ok(t) = env.get_string(&token).map(|s| s.to_string_lossy().into_owned()) else {
            set_last_error("Invalid token string");
            return -1;
        };
        let Ok(tgt) = env.get_string(&target).map(|s| s.to_string_lossy().into_owned()) else {
            set_last_error("Invalid target string");
            return -1;
        };
        start_proxy_blocking(a, t, tgt) as jint
    }

    #[no_mangle]
    pub extern "system" fn Java_com_duo_remote_network_DuoIrohBridge_nativeGetProxyStats<'local>(
        env: JNIEnv<'local>,
        _class: JClass<'local>,
        port: jint,
    ) -> jstring {
        let stats = if port > 0 && port <= 65535 {
            get_proxy_stats(port as u16)
        } else {
            String::new()
        };
        env.new_string(stats)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }

    #[no_mangle]
    pub extern "system" fn Java_com_duo_remote_network_DuoIrohBridge_nativeStopProxy(
        _env: JNIEnv,
        _class: JClass,
        port: jint,
    ) {
        if port > 0 && port <= 65535 {
            stop_proxy(port as u16);
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_duo_remote_network_DuoIrohBridge_nativeStopAll(
        _env: JNIEnv,
        _class: JClass,
    ) {
        stop_all_proxies();
    }

    #[no_mangle]
    pub extern "system" fn Java_com_duo_remote_network_DuoIrohBridge_nativeStartHost<'local>(
        mut env: JNIEnv<'local>,
        _class: JClass<'local>,
        hub_port: jint,
        token: JString<'local>,
    ) -> jstring {
        let Ok(tok) = env.get_string(&token).map(|s| s.to_string_lossy().into_owned()) else {
            set_last_error("Invalid token string");
            return env.new_string("").map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut());
        };
        let port = if hub_port > 0 && hub_port <= 65535 { hub_port as u16 } else { 19843 };
        let addr_json = start_host_blocking(port, tok);
        env.new_string(addr_json)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }

    #[no_mangle]
    pub extern "system" fn Java_com_duo_remote_network_DuoIrohBridge_nativeGetHostAddr<'local>(
        env: JNIEnv<'local>,
        _class: JClass<'local>,
    ) -> jstring {
        let addr = get_host_addr();
        env.new_string(addr)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }

    #[no_mangle]
    pub extern "system" fn Java_com_duo_remote_network_DuoIrohBridge_nativeStopHost(
        _env: JNIEnv,
        _class: JClass,
    ) {
        stop_host();
    }
}
