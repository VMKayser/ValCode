//! Servidor loopback TCP multiplexado de `valcode-agent`.

use std::collections::{BTreeMap, HashMap, VecDeque};
use std::net::SocketAddr;
use std::os::fd::AsRawFd;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex as StdMutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use core_protocol::{
    decode_msgpack, encode_msgpack, read_frame, rename_without_replacing, server_handshake, write_frame, DirEntryMeta,
    FileChunk, FileStatInfo, Frame, FrameType, GrepFileMatch, GrepLineMatch, GrepSearchReq,
    OneshotOutput, ProcessSpawnResult, PtyInfo, PtySpawnResult, PtySpawnSpec, RpcEvent, RpcMethod,
    RpcOutcome, RpcRequest, RpcResponse, RpcResult, SysEnvInfo,
};
use ignore::WalkBuilder;
use tokio::fs::{self, OpenOptions};
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::process::Command;
use tokio::sync::{mpsc, watch, Mutex, Notify};
use tokio::time::{sleep, timeout};

use crate::pty::{
    missing_interpreter, read_pty_chunk, resize_pty, resolve_executable, signal_pty, spawn_pty, wait_pty_exit,
    write_pty_all, PtyMasterFd,
};

const MAX_AUTH_BACKOFF_FAILURES: u32 = 16;
const MAX_READ_CHUNK_BYTES: usize = 4 * 1024 * 1024;
const MAX_ONESHOT_OUTPUT_BYTES: usize = 4 * 1024 * 1024;
const TMP_COUNTER_INIT: u64 = 1;
/// Salida reciente que cada PTY conserva para reenviarla tras una reconexión (estilo tmux).
pub const PTY_RING_CAPACITY: usize = 512 * 1024;
const PTY_PUMP_MAX_FRAME: usize = 64 * 1024;
/// Tiempo de gracia entre SIGHUP y SIGKILL al cerrar una pestaña de terminal.
const PTY_KILL_GRACE: Duration = Duration::from_secs(3);
/// Por defecto, un PTY huérfano (sin cliente) sigue vivo 30 min: deja correr `npm run dev`
/// o una compilación larga mientras ValCode está en segundo plano o HyperOS lo reinicia.
pub const DEFAULT_ORPHAN_TIMEOUT: Duration = Duration::from_secs(30 * 60);

/// Segundos de silencio antes de comprobar que el cliente sigue ahí, y entre intentos.
const KEEPALIVE_IDLE_SECS: libc::c_int = 60;
const KEEPALIVE_RETRY_SECS: libc::c_int = 15;
const KEEPALIVE_RETRIES: libc::c_int = 4;

static TMP_FILE_COUNTER: AtomicU64 = AtomicU64::new(TMP_COUNTER_INIT);

/// Búfer circular con numeración absoluta: `start_seq` es la posición del primer byte retenido.
#[derive(Default)]
struct PtyOutputRing {
    data: VecDeque<u8>,
    start_seq: u64,
    exit_code: Option<i32>,
}

impl PtyOutputRing {
    fn end_seq(&self) -> u64 {
        self.start_seq + self.data.len() as u64
    }

    fn push(&mut self, bytes: &[u8]) {
        self.data.extend(bytes);
        let excess = self.data.len().saturating_sub(PTY_RING_CAPACITY);
        if excess > 0 {
            self.data.drain(..excess);
            self.start_seq += excess as u64;
        }
    }

    fn read_from(&self, seq: u64, max: usize) -> Vec<u8> {
        let offset = seq.saturating_sub(self.start_seq) as usize;
        if offset >= self.data.len() {
            return Vec::new();
        }
        let end = (offset + max).min(self.data.len());
        self.data.range(offset..end).copied().collect()
    }
}

struct ActivePty {
    pid: u32,
    /// Se marca en cuanto `waitpid` recoge la shell (antes de vaciar la salida restante).
    reaped: std::sync::atomic::AtomicBool,
    master: Arc<tokio::io::unix::AsyncFd<PtyMasterFd>>,
    /// Entrada del usuario: una tarea dedicada la escribe para no bloquear el multiplexor.
    input_tx: mpsc::UnboundedSender<Vec<u8>>,
    output: StdMutex<PtyOutputRing>,
    output_notify: Notify,
    /// Conexión que recibe la salida ahora mismo y su tarea de bombeo.
    pump: StdMutex<Option<(u64, tokio::task::JoinHandle<()>)>>,
}

impl ActivePty {
    fn is_running(&self) -> bool {
        self.output
            .lock()
            .map(|ring| ring.exit_code.is_none())
            .unwrap_or(false)
    }

    fn detach_if_owned_by(&self, conn_id: u64) {
        if let Ok(mut slot) = self.pump.lock() {
            if matches!(slot.as_ref(), Some((owner, _)) if *owner == conn_id) {
                if let Some((_, handle)) = slot.take() {
                    handle.abort();
                }
            }
        }
    }

    fn detach(&self) {
        if let Ok(mut slot) = self.pump.lock() {
            if let Some((_, handle)) = slot.take() {
                handle.abort();
            }
        }
    }
}

struct ActiveLsp {
    owner_conn: u64,
    input_tx: mpsc::UnboundedSender<Vec<u8>>,
    kill_tx: watch::Sender<bool>,
}

struct AgentServerState {
    session_key: Vec<u8>,
    next_channel_id: AtomicU32,
    next_watch_id: AtomicU64,
    next_conn_id: AtomicU64,
    active_clients: AtomicU32,
    active_auth_failures: AtomicU32,
    last_activity_ms: AtomicU64,
    shutdown_tx: watch::Sender<bool>,
    ptys: Mutex<HashMap<u32, Arc<ActivePty>>>,
    lsps: Mutex<HashMap<u32, Arc<ActiveLsp>>>,
    watchers: Mutex<HashMap<u64, (u64, watch::Sender<bool>)>>,
}

impl AgentServerState {
    fn touch_activity(&self) {
        self.last_activity_ms
            .store(now_unix_ms(), Ordering::Release);
    }

    fn has_connected_client(&self) -> bool {
        self.active_clients.load(Ordering::Acquire) > 0
    }

    async fn has_running_pty(&self) -> bool {
        self.ptys.lock().await.values().any(|p| p.is_running())
    }

    /// Libera lo que pertenecía a una conexión que se cerró: los PTYs quedan vivos y
    /// desenganchados (su salida sigue acumulándose en el búfer circular); los LSP y
    /// watchers, que dependen del estado del cliente, se cierran.
    async fn release_connection(&self, conn_id: u64) {
        for pty in self.ptys.lock().await.values() {
            pty.detach_if_owned_by(conn_id);
        }
        let owned_lsps: Vec<Arc<ActiveLsp>> = {
            let mut lsps = self.lsps.lock().await;
            let ids: Vec<u32> = lsps
                .iter()
                .filter(|(_, l)| l.owner_conn == conn_id)
                .map(|(id, _)| *id)
                .collect();
            ids.into_iter().filter_map(|id| lsps.remove(&id)).collect()
        };
        for lsp in owned_lsps {
            let _ = lsp.kill_tx.send(true);
        }
        let owned_watchers: Vec<watch::Sender<bool>> = {
            let mut watchers = self.watchers.lock().await;
            let ids: Vec<u64> = watchers
                .iter()
                .filter(|(_, (owner, _))| *owner == conn_id)
                .map(|(id, _)| *id)
                .collect();
            ids.into_iter()
                .filter_map(|id| watchers.remove(&id).map(|(_, tx)| tx))
                .collect()
        };
        for tx in owned_watchers {
            let _ = tx.send(true);
        }
    }
}

/// Base aleatoria para los `channel_id`: si Termux se reinicia y ValCode lanza otro agente,
/// sus canales no coinciden con los de pestañas antiguas que la app aún muestra.
fn random_channel_base() -> u32 {
    let mut bytes = [0u8; 4];
    if core_protocol::auth::fill_random_bytes(&mut bytes).is_err() {
        return 1;
    }
    (u32::from_le_bytes(bytes) & 0x3FFF_FFFF).max(1)
}

pub fn now_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

pub fn bind_loopback_sync(port: u16) -> std::io::Result<TcpListener> {
    let std_listener = std::net::TcpListener::bind(SocketAddr::from(([127, 0, 0, 1], port)))?;
    std_listener.set_nonblocking(true)?;
    TcpListener::from_std(std_listener)
}

pub async fn serve_listener(
    listener: TcpListener,
    session_key: Vec<u8>,
    idle_timeout: Option<Duration>,
    external_shutdown: Option<watch::Receiver<bool>>,
) -> std::io::Result<()> {
    serve_listener_with_orphan_timeout(
        listener,
        session_key,
        idle_timeout,
        DEFAULT_ORPHAN_TIMEOUT,
        external_shutdown,
    )
    .await
}

/// Igual que [`serve_listener`], con un plazo distinto para PTYs vivos sin cliente.
///
/// Sin clientes conectados, el agente se apaga tras `idle_timeout` sin actividad; si aún
/// quedan PTYs en ejecución espera hasta `orphan_timeout` (la salida de los PTYs cuenta
/// como actividad), y al salir cierra procesos huérfanos.
pub async fn serve_listener_with_orphan_timeout(
    listener: TcpListener,
    session_key: Vec<u8>,
    idle_timeout: Option<Duration>,
    orphan_timeout: Duration,
    external_shutdown: Option<watch::Receiver<bool>>,
) -> std::io::Result<()> {
    let (shutdown_tx, mut shutdown_rx) = watch::channel(false);
    let state = Arc::new(AgentServerState {
        session_key,
        next_channel_id: AtomicU32::new(random_channel_base()),
        next_watch_id: AtomicU64::new(1),
        next_conn_id: AtomicU64::new(1),
        active_clients: AtomicU32::new(0),
        active_auth_failures: AtomicU32::new(0),
        last_activity_ms: AtomicU64::new(now_unix_ms()),
        shutdown_tx,
        ptys: Mutex::new(HashMap::new()),
        lsps: Mutex::new(HashMap::new()),
        watchers: Mutex::new(HashMap::new()),
    });

    if let Some(mut ext_rx) = external_shutdown {
        let tx = state.shutdown_tx.clone();
        tokio::spawn(async move {
            while ext_rx.changed().await.is_ok() {
                if *ext_rx.borrow() {
                    let _ = tx.send(true);
                    break;
                }
            }
        });
    }

    if let Some(max_idle) = idle_timeout {
        let idle_state = Arc::clone(&state);
        tokio::spawn(async move {
            let check_every = (max_idle / 4).clamp(Duration::from_millis(50), Duration::from_secs(5));
            loop {
                sleep(check_every).await;
                if *idle_state.shutdown_tx.borrow() {
                    break;
                }
                if idle_state.has_connected_client() {
                    idle_state.touch_activity();
                    continue;
                }
                let limit = if idle_state.has_running_pty().await {
                    orphan_timeout.max(max_idle)
                } else {
                    max_idle
                };
                let last_ms = idle_state.last_activity_ms.load(Ordering::Acquire);
                let elapsed_ms = now_unix_ms().saturating_sub(last_ms);
                if elapsed_ms >= limit.as_millis() as u64 {
                    let _ = idle_state.shutdown_tx.send(true);
                    break;
                }
            }
        });
    }

    loop {
        tokio::select! {
            _ = shutdown_rx.changed() => {
                if *shutdown_rx.borrow() {
                    break;
                }
            }
            accepted = listener.accept() => {
                let (stream, _) = match accepted {
                    Ok(pair) => pair,
                    Err(_) => continue,
                };
                let conn_state = Arc::clone(&state);
                tokio::spawn(async move {
                    handle_connection(stream, conn_state).await;
                });
            }
        }
    }

    // Limpiar procesos activos al apagar el servidor.
    cleanup_all_children(&state).await;
    Ok(())
}

async fn cleanup_all_children(state: &AgentServerState) {
    let ptys: Vec<Arc<ActivePty>> = state.ptys.lock().await.drain().map(|(_, v)| v).collect();
    for pty in ptys {
        pty.detach();
        // Una bash interactiva ignora SIGTERM; SIGHUP es lo que envía una terminal al cerrarse.
        let _ = signal_pty(pty.pid, libc::SIGHUP);
    }
    let lsps: Vec<Arc<ActiveLsp>> = state.lsps.lock().await.drain().map(|(_, v)| v).collect();
    for lsp in lsps {
        let _ = lsp.kill_tx.send(true);
    }
    let watchers: Vec<watch::Sender<bool>> = state
        .watchers
        .lock()
        .await
        .drain()
        .map(|(_, (_, tx))| tx)
        .collect();
    for tx in watchers {
        let _ = tx.send(true);
    }
}

/// Hace que el núcleo compruebe cada tanto que el otro lado sigue ahí. Android corta las conexiones
/// de una app congelada o cerrada sin avisar a este lado: sin esto el agente la daría por conectada
/// para siempre, y no se apagarían ni él ni sus servidores de lenguaje.
fn notice_lost_peer(stream: &TcpStream) {
    let options = [
        (libc::SOL_SOCKET, libc::SO_KEEPALIVE, 1),
        (libc::IPPROTO_TCP, libc::TCP_KEEPIDLE, KEEPALIVE_IDLE_SECS),
        (libc::IPPROTO_TCP, libc::TCP_KEEPINTVL, KEEPALIVE_RETRY_SECS),
        (libc::IPPROTO_TCP, libc::TCP_KEEPCNT, KEEPALIVE_RETRIES),
    ];
    for (level, name, value) in options {
        // SAFETY: `stream` mantiene abierto el descriptor, y se pasa el tamaño real de `value`.
        unsafe {
            libc::setsockopt(
                stream.as_raw_fd(),
                level,
                name,
                std::ptr::from_ref(&value).cast(),
                size_of::<libc::c_int>() as libc::socklen_t,
            );
        }
    }
}

async fn handle_connection(mut stream: TcpStream, state: Arc<AgentServerState>) {
    let _ = stream.set_nodelay(true);
    notice_lost_peer(&stream);

    let failures = state.active_auth_failures.load(Ordering::Acquire);
    if failures >= 5 {
        let shift = (failures - 5).min(4);
        let delay_ms = 100u64 << shift;
        sleep(Duration::from_millis(delay_ms)).await;
    }

    if server_handshake(
        &mut stream,
        &state.session_key,
        env!("CARGO_PKG_VERSION"),
        Duration::from_secs(2),
    )
    .await
    .is_err()
    {
        let prev = state.active_auth_failures.fetch_add(1, Ordering::AcqRel);
        if prev >= MAX_AUTH_BACKOFF_FAILURES {
            state
                .active_auth_failures
                .store(MAX_AUTH_BACKOFF_FAILURES, Ordering::Release);
        }
        return;
    }

    state.active_auth_failures.store(0, Ordering::Release);
    state.active_clients.fetch_add(1, Ordering::AcqRel);
    state.touch_activity();
    let conn_id = state.next_conn_id.fetch_add(1, Ordering::Relaxed);

    let (mut reader, mut writer) = stream.into_split();
    let (out_tx, mut out_rx) = mpsc::channel::<Frame>(256);

    let mut conn_shutdown_rx = state.shutdown_tx.subscribe();
    let mut writer_handle = tokio::spawn(async move {
        loop {
            tokio::select! {
                maybe_frame = out_rx.recv() => {
                    match maybe_frame {
                        Some(frame) => {
                            if write_frame(&mut writer, &frame).await.is_err() {
                                break;
                            }
                        }
                        None => break,
                    }
                }
                changed = conn_shutdown_rx.changed() => {
                    if changed.is_err() || *conn_shutdown_rx.borrow() {
                        break;
                    }
                }
            }
        }
    });

    let mut reader_shutdown_rx = state.shutdown_tx.subscribe();
    loop {
        let frame = tokio::select! {
            _ = reader_shutdown_rx.changed() => {
                if *reader_shutdown_rx.borrow() {
                    break;
                }
                continue;
            }
            res = read_frame(&mut reader) => {
                match res {
                    Ok(f) => f,
                    Err(_) => break,
                }
            }
        };

        state.touch_activity();
        match frame.frame_type {
            FrameType::RpcReq => {
                let req = match decode_msgpack::<RpcRequest>(&frame.payload) {
                    Ok(r) => r,
                    Err(e) => {
                        let res = RpcResponse {
                            req_id: 0,
                            outcome: RpcOutcome::Err {
                                code: 400,
                                detail: format!("RPC inválido: {e}"),
                            },
                        };
                        if let Ok(payload) = encode_msgpack(&res) {
                            let _ = out_tx.send(Frame::rpc_res(payload)).await;
                        }
                        continue;
                    }
                };
                let task_state = Arc::clone(&state);
                let task_out = out_tx.clone();
                tokio::spawn(async move {
                    let req_id = req.req_id;
                    let outcome = dispatch_rpc(&task_state, conn_id, &task_out, req.method).await;
                    let res = RpcResponse { req_id, outcome };
                    if let Ok(payload) = encode_msgpack(&res) {
                        let _ = task_out.send(Frame::rpc_res(payload)).await;
                    }
                });
            }
            FrameType::StreamData => {
                // Nunca se espera aquí a un proceso lento: cada canal tiene su tarea de escritura,
                // así un programa que no lee stdin no congela las RPC ni las demás terminales.
                let cid = frame.channel_id;
                let data = frame.payload;
                let pty_tx = state.ptys.lock().await.get(&cid).map(|p| p.input_tx.clone());
                if let Some(tx) = pty_tx {
                    let _ = tx.send(data);
                } else if let Some(tx) = state.lsps.lock().await.get(&cid).map(|l| l.input_tx.clone()) {
                    let _ = tx.send(data);
                }
            }
            FrameType::StreamClose => {
                close_channel(&state, frame.channel_id).await;
            }
            FrameType::Control | FrameType::RpcRes | FrameType::RpcEvent => {}
        }
    }

    // Los PTYs quedan desenganchados (no muertos) para poder reanudarlos al reconectar.
    state.release_connection(conn_id).await;
    drop(out_tx);
    // Damos un margen para vaciar respuestas pendientes (p. ej. el Ack de sys.shutdown), pero sin
    // esperar indefinidamente: si el socket quedó colgado o alguien aún retiene un emisor, el
    // escritor no terminaría nunca y el cliente seguiría contándose como conectado.
    if timeout(Duration::from_millis(500), &mut writer_handle).await.is_err() {
        writer_handle.abort();
    }
    state.active_clients.fetch_sub(1, Ordering::AcqRel);
    state.touch_activity();
}

async fn close_channel(state: &AgentServerState, channel_id: u32) {
    if let Some(pty) = state.ptys.lock().await.remove(&channel_id) {
        pty.detach();
        terminate_pty_process(pty);
    }
    if let Some(lsp) = state.lsps.lock().await.remove(&channel_id) {
        let _ = lsp.kill_tx.send(true);
    }
}

/// Cierra la shell de un PTY como lo haría un emulador de terminal: SIGHUP al grupo y, si
/// sigue viva tras un margen, SIGKILL. (SIGTERM no basta: bash interactiva lo ignora.)
fn terminate_pty_process(pty: Arc<ActivePty>) {
    let _ = signal_pty(pty.pid, libc::SIGHUP);
    tokio::spawn(async move {
        sleep(PTY_KILL_GRACE).await;
        // Solo si aún no se recogió: tras `waitpid` el PID podría pertenecer a otro proceso.
        if !pty.reaped.load(Ordering::Acquire) {
            let _ = signal_pty(pty.pid, libc::SIGKILL);
        }
    });
}

async fn send_event(out_tx: &mpsc::Sender<Frame>, evt: &RpcEvent) {
    if let Ok(payload) = encode_msgpack(evt) {
        let _ = out_tx.send(Frame::rpc_event(payload)).await;
    }
}

async fn dispatch_rpc(
    state: &Arc<AgentServerState>,
    conn_id: u64,
    out_tx: &mpsc::Sender<Frame>,
    method: RpcMethod,
) -> RpcOutcome {
    match method {
        RpcMethod::SysPing { ts_ms } => RpcOutcome::Ok(RpcResult::Pong {
            ts_ms,
            server_ts_ms: now_unix_ms(),
        }),
        RpcMethod::SysEnvInfo => RpcOutcome::Ok(RpcResult::EnvInfo(collect_env_info())),
        RpcMethod::SysShutdown { reason } => {
            send_event(
                out_tx,
                &RpcEvent::AgentShuttingDown {
                    reason: reason.clone(),
                },
            )
            .await;
            let tx = state.shutdown_tx.clone();
            tokio::spawn(async move {
                sleep(Duration::from_millis(25)).await;
                let _ = tx.send(true);
            });
            RpcOutcome::Ok(RpcResult::Ack)
        }
        RpcMethod::FsListDir { path, show_hidden } => match handle_list_dir(&path, show_hidden).await {
            Ok(list) => RpcOutcome::Ok(RpcResult::DirListing(list)),
            Err((code, detail)) => RpcOutcome::Err { code, detail },
        },
        RpcMethod::FsStat { path } => match handle_stat(&path).await {
            Ok(stat) => RpcOutcome::Ok(RpcResult::Stat(stat)),
            Err((code, detail)) => RpcOutcome::Err { code, detail },
        },
        RpcMethod::FsReadChunk {
            path,
            offset,
            max_bytes,
        } => match handle_read_chunk(&path, offset, max_bytes).await {
            Ok(chunk) => RpcOutcome::Ok(RpcResult::Chunk(chunk)),
            Err((code, detail)) => RpcOutcome::Err { code, detail },
        },
        RpcMethod::FsWriteAtomic {
            path,
            expected_mtime_ns,
            bytes,
        } => match handle_write_atomic(&path, expected_mtime_ns, &bytes).await {
            Ok(new_mtime_ns) => RpcOutcome::Ok(RpcResult::Written { new_mtime_ns }),
            Err((code, detail)) => RpcOutcome::Err { code, detail },
        },
        RpcMethod::FsMkdir { path, recursive } => {
            let res = if recursive {
                fs::create_dir_all(&path).await
            } else {
                fs::create_dir(&path).await
            };
            match res {
                Ok(()) => RpcOutcome::Ok(RpcResult::Ack),
                Err(e) => RpcOutcome::Err {
                    code: 500,
                    detail: format!("Error creando directorio '{path}': {e}"),
                },
            }
        }
        RpcMethod::FsDelete { path, recursive } => match handle_delete(&path, recursive).await {
            Ok(()) => RpcOutcome::Ok(RpcResult::Ack),
            Err((code, detail)) => RpcOutcome::Err { code, detail },
        },
        RpcMethod::FsRename { from, to } => match rename_without_replacing(Path::new(&from), Path::new(&to)) {
            Ok(()) => RpcOutcome::Ok(RpcResult::Ack),
            Err(e) => RpcOutcome::Err {
                code: 500,
                detail: format!("Error renombrando '{from}' -> '{to}': {e}"),
            },
        },
        RpcMethod::FsWatchStart { root_path } => {
            let watch_id = handle_watch_start(state, conn_id, out_tx.clone(), root_path).await;
            RpcOutcome::Ok(RpcResult::WatchStarted { watch_id })
        }
        RpcMethod::FsWatchStop { watch_id } => {
            if let Some((_, tx)) = state.watchers.lock().await.remove(&watch_id) {
                let _ = tx.send(true);
            }
            RpcOutcome::Ok(RpcResult::Ack)
        }
        RpcMethod::FsSearchGrep(req) => match handle_search_grep(req).await {
            Ok(matches) => RpcOutcome::Ok(RpcResult::GrepMatches(matches)),
            Err((code, detail)) => RpcOutcome::Err { code, detail },
        },
        RpcMethod::FsListFiles { root, max_files } => {
            match tokio::task::spawn_blocking(move || list_files(&root, max_files as usize)).await {
                Ok(files) => RpcOutcome::Ok(RpcResult::FileList(files)),
                Err(e) => RpcOutcome::Err { code: 500, detail: format!("Error listando archivos: {e}") },
            }
        }
        RpcMethod::PtySpawn(spec) => match handle_pty_spawn(state, conn_id, out_tx.clone(), spec).await {
            Ok(res) => RpcOutcome::Ok(RpcResult::PtySpawned(res)),
            Err((code, detail)) => RpcOutcome::Err { code, detail },
        },
        RpcMethod::PtyResize {
            channel_id,
            cols,
            rows,
        } => {
            if let Some(pty) = state.ptys.lock().await.get(&channel_id).cloned() {
                match resize_pty(&pty.master, cols, rows) {
                    Ok(()) => RpcOutcome::Ok(RpcResult::Ack),
                    Err(e) => RpcOutcome::Err {
                        code: 500,
                        detail: format!("Error en TIOCSWINSZ: {e}"),
                    },
                }
            } else {
                RpcOutcome::Err {
                    code: 404,
                    detail: format!("PTY channel_id={channel_id} no encontrado"),
                }
            }
        }
        RpcMethod::PtySignal { channel_id, signal } => {
            if let Some(pty) = state.ptys.lock().await.get(&channel_id).cloned() {
                match signal_pty(pty.pid, signal) {
                    Ok(()) => RpcOutcome::Ok(RpcResult::Ack),
                    Err(e) => RpcOutcome::Err {
                        code: 500,
                        detail: format!("Error enviando señal {signal}: {e}"),
                    },
                }
            } else {
                RpcOutcome::Err {
                    code: 404,
                    detail: format!("PTY channel_id={channel_id} no encontrado"),
                }
            }
        }
        RpcMethod::LspSpawn(spec) => match handle_lsp_spawn(state, conn_id, out_tx.clone(), spec).await {
            Ok(res) => RpcOutcome::Ok(RpcResult::LspSpawned(res)),
            Err((code, detail)) => RpcOutcome::Err { code, detail },
        },
        RpcMethod::ProcExecOneshot(spec) => match handle_exec_oneshot(spec).await {
            Ok(out) => RpcOutcome::Ok(RpcResult::Oneshot(out)),
            Err((code, detail)) => RpcOutcome::Err { code, detail },
        },
        RpcMethod::ProcWhich { binaries } => {
            let mut map = BTreeMap::new();
            for bin in binaries {
                let resolved = resolve_executable(&bin, None)
                    .ok()
                    .map(|p| p.to_string_lossy().into_owned());
                map.insert(bin, resolved);
            }
            RpcOutcome::Ok(RpcResult::WhichMap(map))
        }
        RpcMethod::PtyList => {
            let mut list: Vec<PtyInfo> = state
                .ptys
                .lock()
                .await
                .iter()
                .map(|(channel_id, pty)| {
                    let (exit_code, end_seq) = pty
                        .output
                        .lock()
                        .map(|ring| (ring.exit_code, ring.end_seq()))
                        .unwrap_or((Some(-1), 0));
                    PtyInfo {
                        channel_id: *channel_id,
                        pid: pty.pid,
                        exit_code,
                        end_seq,
                    }
                })
                .collect();
            list.sort_by_key(|p| p.channel_id);
            RpcOutcome::Ok(RpcResult::PtyList(list))
        }
        RpcMethod::PtyAttach {
            channel_id,
            from_seq,
        } => {
            let pty = state.ptys.lock().await.get(&channel_id).cloned();
            match pty {
                Some(pty) => {
                    let (resumed_from_seq, gap) =
                        attach_pty_output(state, &pty, channel_id, conn_id, from_seq, out_tx.clone());
                    RpcOutcome::Ok(RpcResult::PtyAttached {
                        channel_id,
                        resumed_from_seq,
                        gap,
                    })
                }
                None => RpcOutcome::Err {
                    code: 404,
                    detail: format!("PTY channel_id={channel_id} no encontrado"),
                },
            }
        }
    }
}

fn collect_env_info() -> SysEnvInfo {
    let home = std::env::var("HOME").unwrap_or_else(|_| "/data/data/com.termux/files/home".into());
    let prefix =
        std::env::var("PREFIX").unwrap_or_else(|_| "/data/data/com.termux/files/usr".into());
    let path = std::env::var("PATH").unwrap_or_default();
    let shell = std::env::var("SHELL").unwrap_or_else(|_| {
        if Path::new("/data/data/com.termux/files/usr/bin/bash").exists() {
            "/data/data/com.termux/files/usr/bin/bash".into()
        } else {
            "/bin/sh".into()
        }
    });
    SysEnvInfo {
        home,
        prefix,
        path,
        shell,
        arch: std::env::consts::ARCH.to_string(),
        ram_mb: read_memtotal_mb(),
        agent_version: env!("CARGO_PKG_VERSION").to_string(),
        pid: std::process::id(),
    }
}

fn read_memtotal_mb() -> u64 {
    let Ok(content) = std::fs::read_to_string("/proc/meminfo") else {
        return 0;
    };
    for line in content.lines() {
        if let Some(rest) = line.strip_prefix("MemTotal:") {
            let kb: u64 = rest
                .split_whitespace()
                .next()
                .and_then(|s| s.parse().ok())
                .unwrap_or(0);
            return kb / 1024;
        }
    }
    0
}

fn modified_ns(meta: &std::fs::Metadata) -> u64 {
    meta.modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_nanos().min(u64::MAX as u128) as u64)
        .unwrap_or(0)
}

async fn handle_list_dir(path: &str, show_hidden: bool) -> Result<Vec<DirEntryMeta>, (i32, String)> {
    let mut rd = fs::read_dir(path)
        .await
        .map_err(|e| (404, format!("No se pudo leer '{path}': {e}")))?;
    let mut entries = Vec::new();
    while let Ok(Some(entry)) = rd.next_entry().await {
        let name = entry.file_name().to_string_lossy().into_owned();
        if !show_hidden && name.starts_with('.') {
            continue;
        }
        let symlink_meta = fs::symlink_metadata(entry.path()).await;
        let is_symlink = symlink_meta
            .as_ref()
            .map(|m| m.file_type().is_symlink())
            .unwrap_or(false);
        let meta = match fs::metadata(entry.path()).await {
            Ok(m) => m,
            Err(_) => match symlink_meta {
                Ok(m) => m,
                Err(_) => continue,
            },
        };
        entries.push(DirEntryMeta {
            name,
            path: entry.path().to_string_lossy().into_owned(),
            is_dir: meta.is_dir(),
            is_symlink,
            size: if meta.is_dir() { 0 } else { meta.len() },
            mtime_ns: modified_ns(&meta),
        });
    }
    entries.sort_by(|a, b| {
        b.is_dir
            .cmp(&a.is_dir)
            .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
    });
    Ok(entries)
}

async fn handle_stat(path: &str) -> Result<FileStatInfo, (i32, String)> {
    let sym = fs::symlink_metadata(path)
        .await
        .map_err(|e| (404, format!("stat falló para '{path}': {e}")))?;
    let target = fs::metadata(path).await.unwrap_or_else(|_| sym.clone());
    Ok(FileStatInfo {
        path: path.to_string(),
        size: target.len(),
        mtime_ns: modified_ns(&target),
        is_dir: target.is_dir(),
        is_symlink: sym.file_type().is_symlink(),
        readonly: target.permissions().readonly(),
    })
}

async fn handle_read_chunk(
    path: &str,
    offset: u64,
    max_bytes: u32,
) -> Result<FileChunk, (i32, String)> {
    let mut file = fs::File::open(path)
        .await
        .map_err(|e| (404, format!("No se pudo abrir '{path}': {e}")))?;
    let meta = file
        .metadata()
        .await
        .map_err(|e| (500, format!("Error leyendo metadata de '{path}': {e}")))?;
    let total_size = meta.len();
    let mtime_ns = modified_ns(&meta);

    if offset >= total_size {
        return Ok(FileChunk {
            bytes: Vec::new(),
            eof: true,
            total_size,
            mtime_ns,
        });
    }

    file.seek(std::io::SeekFrom::Start(offset))
        .await
        .map_err(|e| (500, format!("seek falló en '{path}': {e}")))?;

    let to_read = (max_bytes as usize)
        .min(MAX_READ_CHUNK_BYTES)
        .min((total_size - offset) as usize);
    let mut buf = vec![0u8; to_read];
    let n = file
        .read(&mut buf)
        .await
        .map_err(|e| (500, format!("Error leyendo '{path}': {e}")))?;
    buf.truncate(n);
    let eof = offset + (n as u64) >= total_size;

    Ok(FileChunk {
        bytes: buf,
        eof,
        total_size,
        mtime_ns,
    })
}

async fn handle_write_atomic(
    path: &str,
    expected_mtime_ns: Option<u64>,
    bytes: &[u8],
) -> Result<u64, (i32, String)> {
    let target = PathBuf::from(path);
    if let Some(exp) = expected_mtime_ns {
        if let Ok(meta) = fs::metadata(&target).await {
            let current = modified_ns(&meta);
            if current != exp {
                return Err((
                    409,
                    format!(
                        "Conflicto de mtime en '{path}': esperado {exp} ns, actual {current} ns"
                    ),
                ));
            }
        }
    }

    let parent = target
        .parent()
        .filter(|p| !p.as_os_str().is_empty())
        .ok_or_else(|| (400, format!("Ruta inválida sin directorio padre: '{path}'")))?;
    if !parent.exists() {
        fs::create_dir_all(parent)
            .await
            .map_err(|e| (500, format!("No se pudo crear directorio padre: {e}")))?;
    }

    let seq = TMP_FILE_COUNTER.fetch_add(1, Ordering::Relaxed);
    let file_name = target
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_else(|| "file".into());
    let tmp_path = parent.join(format!(".{file_name}.valcode.tmp.{}.{}", std::process::id(), seq));

    {
        let mut tmp_file = OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&tmp_path)
            .await
            .map_err(|e| (500, format!("Error abriendo archivo temporal: {e}")))?;
        if let Err(e) = tmp_file.write_all(bytes).await {
            let _ = fs::remove_file(&tmp_path).await;
            return Err((500, format!("Error escribiendo archivo temporal: {e}")));
        }
        if let Err(e) = tmp_file.sync_all().await {
            let _ = fs::remove_file(&tmp_path).await;
            return Err((500, format!("Error en fsync temporal: {e}")));
        }
    }

    if let Err(e) = fs::rename(&tmp_path, &target).await {
        let _ = fs::remove_file(&tmp_path).await;
        return Err((500, format!("Error en rename atómico hacia '{path}': {e}")));
    }

    let meta = fs::metadata(&target)
        .await
        .map_err(|e| (500, format!("Error leyendo nuevo mtime de '{path}': {e}")))?;
    Ok(modified_ns(&meta))
}

async fn handle_delete(path: &str, recursive: bool) -> Result<(), (i32, String)> {
    let meta = fs::symlink_metadata(path)
        .await
        .map_err(|e| (404, format!("No existe '{path}': {e}")))?;
    let res = if meta.is_dir() {
        if recursive {
            fs::remove_dir_all(path).await
        } else {
            fs::remove_dir(path).await
        }
    } else {
        fs::remove_file(path).await
    };
    res.map_err(|e| (500, format!("Error eliminando '{path}': {e}")))
}

async fn handle_watch_start(
    state: &Arc<AgentServerState>,
    conn_id: u64,
    out_tx: mpsc::Sender<Frame>,
    root_path: String,
) -> u64 {
    let watch_id = state.next_watch_id.fetch_add(1, Ordering::Relaxed);
    let (stop_tx, mut stop_rx) = watch::channel(false);
    state.watchers.lock().await.insert(watch_id, (conn_id, stop_tx));

    let state_weak = Arc::downgrade(state);
    tokio::spawn(async move {
        // El recorrido del árbol es E/S bloqueante: fuera de los 2 hilos async del agente.
        let snapshot = |root: String| async move {
            tokio::task::spawn_blocking(move || snapshot_dir_mtimes(&root))
                .await
                .unwrap_or_default()
        };
        let mut known = snapshot(root_path.clone()).await;
        loop {
            tokio::select! {
                _ = sleep(Duration::from_millis(1500)) => {}
                changed = stop_rx.changed() => {
                    if changed.is_err() || *stop_rx.borrow() {
                        break;
                    }
                }
            }
            if *stop_rx.borrow() {
                break;
            }
            let current = snapshot(root_path.clone()).await;
            for (path, mtime) in &current {
                match known.get(path) {
                    None => {
                        send_event(
                            &out_tx,
                            &RpcEvent::FsWatchEvent {
                                watch_id,
                                path: path.clone(),
                                kind: "create".into(),
                            },
                        )
                        .await;
                    }
                    Some(prev) if prev != mtime => {
                        send_event(
                            &out_tx,
                            &RpcEvent::FsWatchEvent {
                                watch_id,
                                path: path.clone(),
                                kind: "modify".into(),
                            },
                        )
                        .await;
                    }
                    _ => {}
                }
            }
            for old_path in known.keys() {
                if !current.contains_key(old_path) {
                    send_event(
                        &out_tx,
                        &RpcEvent::FsWatchEvent {
                            watch_id,
                            path: old_path.clone(),
                            kind: "delete".into(),
                        },
                    )
                    .await;
                }
            }
            known = current;
        }
        if let Some(st) = state_weak.upgrade() {
            st.watchers.lock().await.remove(&watch_id);
        }
    });

    watch_id
}

fn snapshot_dir_mtimes(root_path: &str) -> HashMap<String, u64> {
    let mut map = HashMap::new();
    let walker = WalkBuilder::new(root_path)
        .max_depth(Some(3))
        .hidden(false)
        .build();
    for entry in walker.flatten() {
        if map.len() >= 2000 {
            break;
        }
        if let Ok(meta) = entry.metadata() {
            map.insert(
                entry.path().to_string_lossy().into_owned(),
                modified_ns(&meta),
            );
        }
    }
    map
}

fn list_files(root: &str, max_files: usize) -> Vec<String> {
    WalkBuilder::new(root)
        .hidden(false)
        .filter_entry(|e| e.file_name() != ".git")
        .build()
        .flatten()
        .filter(|e| e.file_type().is_some_and(|t| t.is_file()))
        .filter_map(|e| Some(e.path().strip_prefix(root).ok()?.to_string_lossy().into_owned()))
        .take(max_files)
        .collect()
}

async fn handle_search_grep(req: GrepSearchReq) -> Result<Vec<GrepFileMatch>, (i32, String)> {
    tokio::task::spawn_blocking(move || {
        if req.query.is_empty() {
            return Ok(Vec::new());
        }
        let max_total = req.max_results.max(1) as usize;
        let query_lower = req.query.to_lowercase();
        let mut results = Vec::new();
        let mut total_hits = 0usize;

        let walker = WalkBuilder::new(&req.root).build();
        for entry in walker.flatten() {
            if total_hits >= max_total {
                break;
            }
            if !entry.file_type().map(|t| t.is_file()).unwrap_or(false) {
                continue;
            }
            let Ok(meta) = entry.metadata() else {
                continue;
            };
            if meta.len() > 2 * 1024 * 1024 {
                continue;
            }
            let Ok(content) = std::fs::read_to_string(entry.path()) else {
                continue;
            };
            let mut file_matches = Vec::new();
            for (idx, line) in content.lines().enumerate() {
                let hit = if req.case_sensitive {
                    line.contains(&req.query)
                } else {
                    line.to_lowercase().contains(&query_lower)
                };
                if hit {
                    let clipped = if line.len() > 240 {
                        let mut end = 240;
                        while !line.is_char_boundary(end) && end > 0 {
                            end -= 1;
                        }
                        line[..end].to_string()
                    } else {
                        line.to_string()
                    };
                    file_matches.push(GrepLineMatch {
                        line_number: (idx + 1) as u32,
                        line_text: clipped,
                    });
                    total_hits += 1;
                    if total_hits >= max_total {
                        break;
                    }
                }
            }
            if !file_matches.is_empty() {
                results.push(GrepFileMatch {
                    path: entry.path().to_string_lossy().into_owned(),
                    matches: file_matches,
                });
            }
        }
        Ok(results)
    })
    .await
    .map_err(|e| (500, format!("Error en tarea grep: {e}")))?
}

async fn handle_pty_spawn(
    state: &Arc<AgentServerState>,
    conn_id: u64,
    out_tx: mpsc::Sender<Frame>,
    spec: PtySpawnSpec,
) -> Result<PtySpawnResult, (i32, String)> {
    let channel_id = state.next_channel_id.fetch_add(1, Ordering::Relaxed);
    let spawned = spawn_pty(
        spec.cmd.as_deref(),
        &spec.args,
        &spec.cwd,
        &spec.env,
        spec.cols,
        spec.rows,
    )
    .map_err(|e| (500, format!("Error iniciando PTY: {e}")))?;

    let pid = spawned.pid;
    let (input_tx, mut input_rx) = mpsc::unbounded_channel::<Vec<u8>>();
    let pty = Arc::new(ActivePty {
        pid,
        reaped: std::sync::atomic::AtomicBool::new(false),
        master: spawned.master,
        input_tx,
        output: StdMutex::new(PtyOutputRing::default()),
        output_notify: Notify::new(),
        pump: StdMutex::new(None),
    });

    // Escritura de la entrada del usuario (teclas, pegados grandes) en su propia tarea.
    let writer_master = Arc::clone(&pty.master);
    tokio::spawn(async move {
        while let Some(chunk) = input_rx.recv().await {
            if write_pty_all(&writer_master, &chunk).await.is_err() {
                break;
            }
        }
    });

    // Lectura continua hacia el búfer circular. No depende de ningún cliente: aunque ValCode
    // esté congelado o desconectado, el proceso nunca se bloquea por escribir en su terminal.
    let reader_pty = Arc::clone(&pty);
    let reader_state = Arc::clone(state);
    let reader_task = tokio::spawn(async move {
        let mut buf = vec![0u8; 16 * 1024];
        loop {
            match read_pty_chunk(&reader_pty.master, &mut buf).await {
                Ok(0) | Err(_) => break,
                Ok(n) => {
                    reader_state.touch_activity();
                    if let Ok(mut ring) = reader_pty.output.lock() {
                        ring.push(&buf[..n]);
                    }
                    reader_pty.output_notify.notify_one();
                }
            }
        }
    });

    let wait_pty = Arc::clone(&pty);
    tokio::spawn(async move {
        let exit_code = wait_pty_exit(pid).await;
        wait_pty.reaped.store(true, Ordering::Release);
        // Un proceso en segundo plano puede heredar el esclavo y no cerrar nunca el PTY:
        // esperamos un poco a vaciar la salida pendiente, sin quedarnos colgados.
        let _ = timeout(Duration::from_secs(2), reader_task).await;
        if let Ok(mut ring) = wait_pty.output.lock() {
            ring.exit_code = Some(exit_code);
        }
        wait_pty.output_notify.notify_one();
    });

    state.ptys.lock().await.insert(channel_id, Arc::clone(&pty));
    attach_pty_output(state, &pty, channel_id, conn_id, 0, out_tx);

    Ok(PtySpawnResult { channel_id, pid })
}

/// Engancha la salida de un PTY a una conexión desde `from_seq`, reemplazando cualquier
/// enganche previo. Devuelve la secuencia real de reanudación y si hubo pérdida.
fn attach_pty_output(
    state: &Arc<AgentServerState>,
    pty: &Arc<ActivePty>,
    channel_id: u32,
    conn_id: u64,
    from_seq: u64,
    out_tx: mpsc::Sender<Frame>,
) -> (u64, bool) {
    let (resume_seq, gap) = match pty.output.lock() {
        Ok(ring) => {
            if from_seq < ring.start_seq {
                (ring.start_seq, true)
            } else {
                (from_seq.min(ring.end_seq()), false)
            }
        }
        Err(_) => (from_seq, false),
    };
    let handle = tokio::spawn(pump_pty_output(
        Arc::clone(state),
        Arc::clone(pty),
        channel_id,
        resume_seq,
        out_tx,
    ));
    if let Ok(mut slot) = pty.pump.lock() {
        if let Some((_, old)) = slot.replace((conn_id, handle)) {
            old.abort();
        }
    }
    (resume_seq, gap)
}

/// Copia la salida del búfer circular a la conexión enganchada. Si el cliente va lento
/// (o está congelado por HyperOS) solo se frena esta tarea, nunca el lector del PTY.
async fn pump_pty_output(
    state: Arc<AgentServerState>,
    pty: Arc<ActivePty>,
    channel_id: u32,
    mut next_seq: u64,
    out_tx: mpsc::Sender<Frame>,
) {
    loop {
        let (chunk, exit_code) = match pty.output.lock() {
            Ok(ring) => {
                if next_seq < ring.start_seq {
                    next_seq = ring.start_seq;
                }
                (ring.read_from(next_seq, PTY_PUMP_MAX_FRAME), ring.exit_code)
            }
            Err(_) => return,
        };
        if !chunk.is_empty() {
            next_seq += chunk.len() as u64;
            if out_tx
                .send(Frame::stream_data(channel_id, chunk))
                .await
                .is_err()
            {
                return;
            }
            continue;
        }
        if let Some(exit_code) = exit_code {
            send_event(
                &out_tx,
                &RpcEvent::PtyExited {
                    channel_id,
                    exit_code,
                },
            )
            .await;
            let _ = out_tx.send(Frame::stream_close(channel_id)).await;
            let mut ptys = state.ptys.lock().await;
            if ptys.get(&channel_id).is_some_and(|p| Arc::ptr_eq(p, &pty)) {
                ptys.remove(&channel_id);
            }
            return;
        }
        pty.output_notify.notified().await;
    }
}

async fn handle_lsp_spawn(
    state: &Arc<AgentServerState>,
    conn_id: u64,
    out_tx: mpsc::Sender<Frame>,
    spec: core_protocol::ProcessSpawnSpec,
) -> Result<ProcessSpawnResult, (i32, String)> {
    let channel_id = state.next_channel_id.fetch_add(1, Ordering::Relaxed);
    let mut cmd = command_for(&spec.cmd, &spec.env);
    cmd.args(&spec.args)
        .current_dir(&spec.cwd)
        .envs(&spec.env)
        .stdin(std::process::Stdio::piped())
        .stdout(std::process::Stdio::piped())
        .stderr(std::process::Stdio::null());

    let mut child = cmd
        .spawn()
        .map_err(|e| (500, format!("Error lanzando LSP '{}': {e}", spec.cmd)))?;
    let pid = child.id().unwrap_or(0);
    let mut stdin = child.stdin.take();
    let mut stdout = child
        .stdout
        .take()
        .ok_or_else(|| (500, "No se pudo capturar stdout del servidor LSP".into()))?;

    let (kill_tx, mut kill_rx) = watch::channel(false);
    let (input_tx, mut input_rx) = mpsc::unbounded_channel::<Vec<u8>>();
    tokio::spawn(async move {
        while let Some(chunk) = input_rx.recv().await {
            let Some(pipe) = stdin.as_mut() else { break };
            if pipe.write_all(&chunk).await.is_err() || pipe.flush().await.is_err() {
                break;
            }
        }
    });
    let entry = Arc::new(ActiveLsp {
        owner_conn: conn_id,
        input_tx,
        kill_tx,
    });
    state.lsps.lock().await.insert(channel_id, entry);

    let lsp_state = Arc::clone(state);
    let lsp_out = out_tx.clone();
    tokio::spawn(async move {
        let mut buf = vec![0u8; 8192];
        loop {
            tokio::select! {
                n = stdout.read(&mut buf) => {
                    match n {
                        Ok(0) | Err(_) => break,
                        Ok(read_n) => {
                            lsp_state.touch_activity();
                            if lsp_out.send(Frame::stream_data(channel_id, buf[..read_n].to_vec())).await.is_err() {
                                break;
                            }
                        }
                    }
                }
                changed = kill_rx.changed() => {
                    if changed.is_ok() && *kill_rx.borrow() {
                        let _ = child.kill().await;
                        break;
                    }
                }
            }
        }
        let status = child.wait().await.ok().and_then(|s| s.code()).unwrap_or(-1);
        lsp_state.lsps.lock().await.remove(&channel_id);
        send_event(
            &lsp_out,
            &RpcEvent::LspExited {
                channel_id,
                exit_code: status,
            },
        )
        .await;
        let _ = lsp_out.send(Frame::stream_close(channel_id)).await;
    });

    Ok(ProcessSpawnResult { channel_id, pid })
}

fn command_for(cmd: &str, env: &BTreeMap<String, String>) -> Command {
    let Some((interpreter, leading_args)) = missing_interpreter(cmd, env.get("PATH").map(String::as_str)) else {
        return Command::new(cmd);
    };
    let mut command = Command::new(interpreter);
    command.args(leading_args);
    command
}

async fn handle_exec_oneshot(
    spec: core_protocol::OneshotSpec,
) -> Result<OneshotOutput, (i32, String)> {
    let mut cmd = command_for(&spec.cmd, &spec.env);
    cmd.args(&spec.args)
        .envs(&spec.env)
        .stdin(if spec.stdin_data.is_some() {
            std::process::Stdio::piped()
        } else {
            std::process::Stdio::null()
        })
        .stdout(std::process::Stdio::piped())
        .stderr(std::process::Stdio::piped());
    if let Some(cwd) = &spec.cwd {
        cmd.current_dir(cwd);
    }

    let mut child = cmd
        .spawn()
        .map_err(|e| (500, format!("Error ejecutando '{}': {e}", spec.cmd)))?;
    if let (Some(data), Some(mut stdin)) = (spec.stdin_data, child.stdin.take()) {
        let _ = stdin.write_all(&data).await;
    }

    let pid = child.id();
    let wait_dur = Duration::from_millis(spec.timeout_ms.max(100));
    match timeout(wait_dur, child.wait_with_output()).await {
        Ok(Ok(out)) => {
            let mut stdout = out.stdout;
            let mut stderr = out.stderr;
            stdout.truncate(MAX_ONESHOT_OUTPUT_BYTES);
            stderr.truncate(MAX_ONESHOT_OUTPUT_BYTES);
            Ok(OneshotOutput {
                exit_code: out.status.code().unwrap_or(-1),
                stdout,
                stderr,
            })
        }
        Ok(Err(e)) => Err((500, format!("Error esperando comando: {e}"))),
        Err(_) => {
            // Con SIGTERM le da tiempo a quitar sus archivos de bloqueo, como el `index.lock` de Git.
            if let Some(pid) = pid.and_then(|pid| libc::pid_t::try_from(pid).ok()) {
                // SAFETY: es un hijo directo que nadie ha recogido todavía, así que el número sigue siendo suyo.
                unsafe { libc::kill(pid, libc::SIGTERM) };
            }
            Err((408, "Timeout en ProcExecOneshot".into()))
        }
    }
}

pub fn print_ready_banner(port: u16, pid: u32, _started: Instant) -> String {
    serde_json::json!({
        "port": port,
        "pid": pid,
        "version": env!("CARGO_PKG_VERSION"),
    })
    .to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn the_kernel_checks_that_the_client_is_still_there() {
        let listener = bind_loopback_sync(0).unwrap();
        let _client = std::net::TcpStream::connect(listener.local_addr().unwrap()).unwrap();
        let (stream, _) = listener.accept().await.unwrap();
        notice_lost_peer(&stream);
        let option = |level, name| {
            let (mut value, mut size) = (0 as libc::c_int, size_of::<libc::c_int>() as libc::socklen_t);
            // SAFETY: `value` y `size` viven durante la llamada, y `size` es el tamaño de `value`.
            let result = unsafe { libc::getsockopt(stream.as_raw_fd(), level, name, std::ptr::from_mut(&mut value).cast(), &mut size) };
            assert_eq!(result, 0);
            value
        };
        assert_eq!(option(libc::SOL_SOCKET, libc::SO_KEEPALIVE), 1);
        assert_eq!(option(libc::IPPROTO_TCP, libc::TCP_KEEPIDLE), KEEPALIVE_IDLE_SECS);
        assert_eq!(option(libc::IPPROTO_TCP, libc::TCP_KEEPINTVL), KEEPALIVE_RETRY_SECS);
        assert_eq!(option(libc::IPPROTO_TCP, libc::TCP_KEEPCNT), KEEPALIVE_RETRIES);
    }
}
