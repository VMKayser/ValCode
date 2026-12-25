//! Cliente multiplexado `AgentClient` sobre conexión TCP loopback única con HMAC-SHA256.

use core_l10n::t;
use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex as StdMutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use tokio::net::TcpStream;
use tokio::sync::{broadcast, mpsc, oneshot, Mutex};
use tokio::time::timeout;

use crate::auth::{client_handshake, HandshakeInfo};
use crate::backend::{
    BackendCapabilities, BackendError, ByteDuplexChannel, PtyChannel, RuntimeBackend,
};
use crate::framing::{
    decode_msgpack, encode_msgpack, read_frame, write_frame, Frame, FrameType, ProtocolError,
};
use crate::rpc::{
    DirEntryMeta, ExcludeRule, FileChunk, FileSnapshot, FileStatInfo, GrepFileMatch, GrepSearchReq,
    OneshotOutput, OneshotSpec, ProcessSpawnSpec, PtyInfo, PtySpawnSpec, RpcEvent, RpcMethod,
    RpcOutcome, RpcRequest, RpcResponse, RpcResult, SysEnvInfo,
};

const OUTBOUND_QUEUE_CAPACITY: usize = 256;
/// Si el consumidor FFI deja de drenar un PTY (app congelada), se conserva como máximo esto;
/// el agente guarda además su propio búfer circular para reenviar tras reconectar.
const PTY_CLIENT_BUFFER_LIMIT: usize = 4 * 1024 * 1024;
const DEFAULT_RPC_TIMEOUT: Duration = Duration::from_secs(15);
const READ_CHUNK_SIZE: u32 = 1024 * 1024;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PtyOutputPoll {
    pub bytes: Vec<u8>,
    /// `true` solo si el PTY terminó de verdad (no por perder la conexión con el agente).
    pub closed: bool,
    pub exit_code: Option<i32>,
}

/// Señal compartida entre conexiones: despierta a quien espere salida de PTY sin sondeo.
///
/// Se dispara con cada dato de PTY, cada cierre y cuando se cae la conexión, de modo que un
/// hilo de la app pueda dormir indefinidamente en [`OutputSignal::wait`] con 0 % de CPU.
#[derive(Default)]
pub struct OutputSignal {
    generation: StdMutex<u64>,
    cv: Condvar,
}

impl OutputSignal {
    pub fn new() -> Arc<Self> {
        Arc::new(Self::default())
    }

    pub fn generation(&self) -> u64 {
        self.generation.lock().map(|g| *g).unwrap_or(0)
    }

    pub fn notify(&self) {
        if let Ok(mut g) = self.generation.lock() {
            *g = g.wrapping_add(1);
        }
        self.cv.notify_all();
    }

    /// Espera hasta que la generación cambie respecto a `seen` o venza `max_wait`.
    /// Devuelve la generación actual (distinta de `seen` si hubo novedades).
    pub fn wait(&self, seen: u64, max_wait: Duration) -> u64 {
        let Ok(guard) = self.generation.lock() else {
            return seen;
        };
        match self.cv.wait_timeout_while(guard, max_wait, |g| *g == seen) {
            Ok((g, _)) => *g,
            Err(_) => seen,
        }
    }
}

struct ClientShared {
    next_req_id: AtomicU64,
    connected: AtomicBool,
    pending_rpcs: StdMutex<HashMap<u64, oneshot::Sender<RpcResponse>>>,
    stream_consumers: StdMutex<HashMap<u32, mpsc::UnboundedSender<Vec<u8>>>>,
    pty_buffers: StdMutex<HashMap<u32, PtyBufferState>>,
    events_tx: broadcast::Sender<RpcEvent>,
    output_signal: Arc<OutputSignal>,
}

#[derive(Default)]
struct PtyBufferState {
    pending_bytes: Vec<u8>,
    closed: bool,
    exit_code: Option<i32>,
    /// Bytes de salida del PTY recibidos (o descartados por límite) desde su creación:
    /// con [`Self::unread`], la secuencia desde la que el agente debe reenviar al reconectar.
    received_seq: u64,
    /// De ellos, los que aún no se han entregado con [`AgentClient::poll_pty_output`].
    unread: u64,
}

impl ClientShared {
    fn register_buffered_stream(&self, channel_id: u32) {
        if let Ok(mut map) = self.pty_buffers.lock() {
            map.entry(channel_id).or_default();
        }
    }

    fn register_resumed_stream(&self, channel_id: u32, from_seq: u64) {
        if let Ok(mut map) = self.pty_buffers.lock() {
            let state = map.entry(channel_id).or_default();
            // Si ya llegaron bytes del reenvío antes que la respuesta, se suman a la base.
            state.received_seq = state.received_seq.saturating_add(from_seq);
        }
    }

    fn register_stream_consumer(&self, channel_id: u32) -> mpsc::UnboundedReceiver<Vec<u8>> {
        let (tx, rx) = mpsc::unbounded_channel();
        let early_bytes = self
            .pty_buffers
            .lock()
            .ok()
            .and_then(|mut map| map.remove(&channel_id))
            .map(|state| state.pending_bytes)
            .filter(|b| !b.is_empty());
        if let Some(bytes) = early_bytes {
            let _ = tx.send(bytes);
        }
        if let Ok(mut map) = self.stream_consumers.lock() {
            map.insert(channel_id, tx);
        }
        rx
    }

    fn unregister_stream(&self, channel_id: u32) {
        if let Ok(mut map) = self.stream_consumers.lock() {
            map.remove(&channel_id);
        }
        if let Ok(mut map) = self.pty_buffers.lock() {
            map.remove(&channel_id);
        }
    }

    fn fail_all(&self) {
        let was_connected = self.connected.swap(false, Ordering::AcqRel);
        if let Ok(mut pending) = self.pending_rpcs.lock() {
            for (req_id, tx) in pending.drain() {
                let _ = tx.send(RpcResponse {
                    req_id,
                    outcome: RpcOutcome::Err {
                        code: -1,
                        detail: t!("Conexión cerrada con valcode-agent").into(),
                    },
                });
            }
        }
        if let Ok(mut consumers) = self.stream_consumers.lock() {
            consumers.clear();
        }
        // Los PTYs NO se marcan cerrados: siguen vivos en el agente y se pueden reenganchar.
        if was_connected {
            self.output_signal.notify();
        }
    }
}

pub struct AgentClient {
    handshake: HandshakeInfo,
    outbound_tx: mpsc::Sender<Frame>,
    shared: Arc<ClientShared>,
    _reader_handle: tokio::task::JoinHandle<()>,
    _writer_handle: tokio::task::JoinHandle<()>,
}

impl Drop for AgentClient {
    fn drop(&mut self) {
        self.shared.fail_all();
        self._reader_handle.abort();
        self._writer_handle.abort();
    }
}

impl AgentClient {
    pub async fn connect(addr: &str, session_key: &[u8]) -> Result<Arc<Self>, ProtocolError> {
        Self::connect_with_signal(addr, session_key, OutputSignal::new()).await
    }

    /// Conecta compartiendo una [`OutputSignal`] que sobrevive a las reconexiones.
    pub async fn connect_with_signal(
        addr: &str,
        session_key: &[u8],
        output_signal: Arc<OutputSignal>,
    ) -> Result<Arc<Self>, ProtocolError> {
        let mut stream = timeout(Duration::from_secs(3), TcpStream::connect(addr))
            .await
            .map_err(|_| ProtocolError::Timeout)??;
        let _ = stream.set_nodelay(true);
        let handshake = client_handshake(&mut stream, session_key, Duration::from_secs(2)).await?;

        let (mut reader, mut writer) = stream.into_split();
        let (outbound_tx, mut outbound_rx) = mpsc::channel::<Frame>(OUTBOUND_QUEUE_CAPACITY);
        let (events_tx, _) = broadcast::channel(64);

        let shared = Arc::new(ClientShared {
            next_req_id: AtomicU64::new(1),
            connected: AtomicBool::new(true),
            pending_rpcs: StdMutex::new(HashMap::new()),
            stream_consumers: StdMutex::new(HashMap::new()),
            pty_buffers: StdMutex::new(HashMap::new()),
            events_tx,
            output_signal,
        });

        let writer_shared = Arc::clone(&shared);
        let writer_handle = tokio::spawn(async move {
            while let Some(frame) = outbound_rx.recv().await {
                if write_frame(&mut writer, &frame).await.is_err() {
                    break;
                }
            }
            writer_shared.fail_all();
        });

        let reader_shared = Arc::clone(&shared);
        let reader_handle = tokio::spawn(async move {
            loop {
                let frame = match read_frame(&mut reader).await {
                    Ok(f) => f,
                    Err(_) => break,
                };
                match frame.frame_type {
                    FrameType::RpcRes => {
                        if let Ok(res) = decode_msgpack::<RpcResponse>(&frame.payload) {
                            let tx = reader_shared
                                .pending_rpcs
                                .lock()
                                .ok()
                                .and_then(|mut map| map.remove(&res.req_id));
                            if let Some(tx) = tx {
                                let _ = tx.send(res);
                            }
                        }
                    }
                    FrameType::RpcEvent => {
                        if let Ok(evt) = decode_msgpack::<RpcEvent>(&frame.payload) {
                            if let RpcEvent::PtyExited {
                                channel_id,
                                exit_code,
                            } = &evt
                            {
                                if let Ok(mut bufs) = reader_shared.pty_buffers.lock() {
                                    let state = bufs.entry(*channel_id).or_default();
                                    state.exit_code = Some(*exit_code);
                                    state.closed = true;
                                }
                                reader_shared.output_signal.notify();
                            }
                            let _ = reader_shared.events_tx.send(evt);
                        }
                    }
                    FrameType::StreamData => {
                        let consumer_tx = reader_shared
                            .stream_consumers
                            .lock()
                            .ok()
                            .and_then(|map| map.get(&frame.channel_id).cloned());
                        // Nunca se espera aquí: un consumidor lento no puede frenar las respuestas
                        // RPC ni la salida de las demás terminales del mismo socket.
                        if let Some(tx) = consumer_tx {
                            let _ = tx.send(frame.payload);
                        } else {
                            if let Ok(mut bufs) = reader_shared.pty_buffers.lock() {
                                let state = bufs.entry(frame.channel_id).or_default();
                                state.received_seq += frame.payload.len() as u64;
                                state.unread += frame.payload.len() as u64;
                                if state.pending_bytes.len() < PTY_CLIENT_BUFFER_LIMIT {
                                    state.pending_bytes.extend_from_slice(&frame.payload);
                                }
                            }
                            reader_shared.output_signal.notify();
                        }
                    }
                    FrameType::StreamClose => {
                        let removed = reader_shared
                            .stream_consumers
                            .lock()
                            .ok()
                            .and_then(|mut map| map.remove(&frame.channel_id));
                        drop(removed);
                        if let Ok(mut bufs) = reader_shared.pty_buffers.lock() {
                            let state = bufs.entry(frame.channel_id).or_default();
                            state.closed = true;
                        }
                        reader_shared.output_signal.notify();
                    }
                    FrameType::Control | FrameType::RpcReq => {}
                }
            }
            reader_shared.fail_all();
        });

        Ok(Arc::new(Self {
            handshake,
            outbound_tx,
            shared,
            _reader_handle: reader_handle,
            _writer_handle: writer_handle,
        }))
    }

    pub fn handshake_info(&self) -> &HandshakeInfo {
        &self.handshake
    }

    pub fn is_connected(&self) -> bool {
        self.shared.connected.load(Ordering::Acquire)
    }

    pub fn subscribe_events(&self) -> broadcast::Receiver<RpcEvent> {
        self.shared.events_tx.subscribe()
    }

    pub fn output_signal(&self) -> Arc<OutputSignal> {
        Arc::clone(&self.shared.output_signal)
    }

    pub async fn call(&self, method: RpcMethod) -> Result<RpcResult, ProtocolError> {
        self.call_with_timeout(method, DEFAULT_RPC_TIMEOUT).await
    }

    pub async fn call_with_timeout(
        &self,
        method: RpcMethod,
        rpc_timeout: Duration,
    ) -> Result<RpcResult, ProtocolError> {
        if !self.is_connected() {
            return Err(ProtocolError::Closed);
        }
        let req_id = self.shared.next_req_id.fetch_add(1, Ordering::Relaxed);
        let req = RpcRequest { req_id, method };
        let payload = encode_msgpack(&req)?;

        let (tx, rx) = oneshot::channel();
        {
            let mut map = self
                .shared
                .pending_rpcs
                .lock()
                .map_err(|_| ProtocolError::Closed)?;
            map.insert(req_id, tx);
        }

        if self.outbound_tx.send(Frame::rpc_req(payload)).await.is_err() {
            if let Ok(mut map) = self.shared.pending_rpcs.lock() {
                map.remove(&req_id);
            }
            return Err(ProtocolError::Closed);
        }

        let res = match timeout(rpc_timeout, rx).await {
            Ok(Ok(r)) => r,
            Ok(Err(_)) => return Err(ProtocolError::Closed),
            Err(_) => {
                if let Ok(mut map) = self.shared.pending_rpcs.lock() {
                    map.remove(&req_id);
                }
                return Err(ProtocolError::Timeout);
            }
        };

        match res.outcome {
            RpcOutcome::Ok(result) => Ok(result),
            RpcOutcome::Err { code, detail } => Err(ProtocolError::RpcRemote { code, detail }),
        }
    }

    pub async fn ping(&self) -> Result<u64, ProtocolError> {
        self.ping_with_timeout(DEFAULT_RPC_TIMEOUT).await
    }

    /// Ping con plazo corto: un agente congelado por el sistema acepta la conexión TCP pero no
    /// responde, y no conviene esperar los 15 s de una RPC normal para notarlo.
    pub async fn ping_with_timeout(&self, max_wait: Duration) -> Result<u64, ProtocolError> {
        let now_ms = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_millis() as u64)
            .unwrap_or(0);
        match self
            .call_with_timeout(RpcMethod::SysPing { ts_ms: now_ms }, max_wait)
            .await?
        {
            RpcResult::Pong { ts_ms, .. } => {
                let end_ms = SystemTime::now()
                    .duration_since(UNIX_EPOCH)
                    .map(|d| d.as_millis() as u64)
                    .unwrap_or(ts_ms);
                Ok(end_ms.saturating_sub(ts_ms))
            }
            _ => Err(ProtocolError::Decode(t!("Respuesta RPC inválida para SysPing").into())),
        }
    }

    pub async fn env_info(&self) -> Result<SysEnvInfo, ProtocolError> {
        match self.call(RpcMethod::SysEnvInfo).await? {
            RpcResult::EnvInfo(info) => Ok(info),
            _ => Err(ProtocolError::Decode(t!("Respuesta RPC inválida para SysEnvInfo").into())),
        }
    }

    pub async fn shutdown(&self, reason: &str) -> Result<(), ProtocolError> {
        match self
            .call(RpcMethod::SysShutdown {
                reason: reason.to_string(),
            })
            .await?
        {
            RpcResult::Ack => Ok(()),
            _ => Err(ProtocolError::Decode(t!("Respuesta RPC inválida para SysShutdown").into())),
        }
    }

    pub async fn fs_stat(&self, path: &str) -> Result<FileStatInfo, ProtocolError> {
        match self
            .call(RpcMethod::FsStat {
                path: path.to_string(),
            })
            .await?
        {
            RpcResult::Stat(st) => Ok(st),
            _ => Err(ProtocolError::Decode(t!("Respuesta RPC inválida para FsStat").into())),
        }
    }

    pub async fn fs_list_dir(
        &self,
        path: &str,
        show_hidden: bool,
    ) -> Result<Vec<DirEntryMeta>, ProtocolError> {
        match self
            .call(RpcMethod::FsListDir {
                path: path.to_string(),
                show_hidden,
            })
            .await?
        {
            RpcResult::DirListing(entries) => Ok(entries),
            _ => Err(ProtocolError::Decode(t!("Respuesta RPC inválida para FsListDir").into())),
        }
    }

    pub async fn fs_list_files(&self, root: &str, max_files: u32, exclude: Vec<ExcludeRule>) -> Result<Vec<String>, ProtocolError> {
        let method = RpcMethod::FsListFiles { root: root.to_string(), max_files, exclude };
        match self.call(method).await? {
            RpcResult::FileList(files) => Ok(files),
            _ => Err(ProtocolError::Decode(t!("Respuesta inválida para FsListFiles").into())),
        }
    }

    pub async fn fs_read_chunk(
        &self,
        path: &str,
        offset: u64,
        max_bytes: u32,
    ) -> Result<FileChunk, ProtocolError> {
        match self
            .call(RpcMethod::FsReadChunk {
                path: path.to_string(),
                offset,
                max_bytes,
            })
            .await?
        {
            RpcResult::Chunk(chunk) => Ok(chunk),
            _ => Err(ProtocolError::Decode(t!("Respuesta RPC inválida para FsReadChunk").into())),
        }
    }

    pub async fn fs_read_all(&self, path: &str) -> Result<FileSnapshot, ProtocolError> {
        let mut offset = 0u64;
        let mut bytes = Vec::new();
        let mut mtime_ns;
        loop {
            let chunk = self.fs_read_chunk(path, offset, READ_CHUNK_SIZE).await?;
            mtime_ns = chunk.mtime_ns;
            if bytes.is_empty() && chunk.total_size > 0 {
                bytes.reserve(chunk.total_size.min(64 * 1024 * 1024) as usize);
            }
            offset += chunk.bytes.len() as u64;
            bytes.extend_from_slice(&chunk.bytes);
            if chunk.eof || chunk.bytes.is_empty() {
                break;
            }
        }
        Ok(FileSnapshot {
            path: path.to_string(),
            bytes,
            mtime_ns,
        })
    }

    pub async fn fs_write_atomic(
        &self,
        path: &str,
        expected_mtime_ns: Option<u64>,
        bytes: Vec<u8>,
    ) -> Result<u64, ProtocolError> {
        match self
            .call(RpcMethod::FsWriteAtomic {
                path: path.to_string(),
                expected_mtime_ns,
                bytes,
            })
            .await?
        {
            RpcResult::Written { new_mtime_ns } => Ok(new_mtime_ns),
            _ => Err(ProtocolError::Decode(t!("Respuesta RPC inválida para FsWriteAtomic").into())),
        }
    }

    pub async fn proc_which(
        &self,
        binaries: Vec<String>,
    ) -> Result<std::collections::BTreeMap<String, Option<String>>, ProtocolError> {
        match self.call(RpcMethod::ProcWhich { binaries }).await? {
            RpcResult::WhichMap(map) => Ok(map),
            _ => Err(ProtocolError::Decode(t!("Respuesta RPC inválida para ProcWhich").into())),
        }
    }

    /// Crea un PTY remoto cuya salida se acumula en un buffer interno listo para lectura por `poll_pty_output`.
    pub async fn spawn_buffered_pty(
        &self,
        spec: PtySpawnSpec,
    ) -> Result<crate::rpc::PtySpawnResult, ProtocolError> {
        match self.call(RpcMethod::PtySpawn(spec)).await? {
            RpcResult::PtySpawned(res) => {
                self.shared.register_buffered_stream(res.channel_id);
                Ok(res)
            }
            _ => Err(ProtocolError::Decode(t!("Respuesta RPC inválida para PtySpawn").into())),
        }
    }

    /// PTYs que el agente conserva (vivos o terminados con salida pendiente).
    pub async fn list_ptys(&self) -> Result<Vec<PtyInfo>, ProtocolError> {
        match self.call(RpcMethod::PtyList).await? {
            RpcResult::PtyList(list) => Ok(list),
            _ => Err(ProtocolError::Decode(t!("Respuesta RPC inválida para PtyList").into())),
        }
    }

    /// Reengancha un PTY tras reconectar: el agente reenvía la salida desde `from_seq`.
    /// Devuelve `(secuencia_reanudada, hubo_pérdida)`.
    pub async fn attach_pty(
        &self,
        channel_id: u32,
        from_seq: u64,
    ) -> Result<(u64, bool), ProtocolError> {
        // Registrar antes de pedirlo: los primeros bytes pueden adelantarse a la respuesta.
        self.shared.register_resumed_stream(channel_id, from_seq);
        let res = self
            .call(RpcMethod::PtyAttach {
                channel_id,
                from_seq,
            })
            .await;
        match res {
            Ok(RpcResult::PtyAttached {
                resumed_from_seq,
                gap,
                ..
            }) => {
                if resumed_from_seq != from_seq {
                    if let Ok(mut map) = self.shared.pty_buffers.lock() {
                        if let Some(state) = map.get_mut(&channel_id) {
                            state.received_seq = state
                                .received_seq
                                .saturating_add(resumed_from_seq.saturating_sub(from_seq));
                        }
                    }
                }
                Ok((resumed_from_seq, gap))
            }
            Ok(_) => {
                self.shared.unregister_stream(channel_id);
                Err(ProtocolError::Decode(t!("Respuesta RPC inválida para PtyAttach").into()))
            }
            Err(e) => {
                self.shared.unregister_stream(channel_id);
                Err(e)
            }
        }
    }

    /// Hasta dónde se ha leído cada PTY abierto en esta conexión, para reanudar en otra desde ahí.
    /// Lo recibido sin leer no cuenta: se pierde con esta conexión y hay que volver a pedirlo.
    pub fn pty_read_seqs(&self) -> Vec<(u32, u64)> {
        self.shared
            .pty_buffers
            .lock()
            .map(|map| {
                map.iter()
                    .filter(|(_, st)| !st.closed)
                    .map(|(cid, st)| (*cid, st.received_seq.saturating_sub(st.unread)))
                    .collect()
            })
            .unwrap_or_default()
    }

    pub fn poll_pty_output(&self, channel_id: u32) -> PtyOutputPoll {
        if let Ok(mut bufs) = self.shared.pty_buffers.lock() {
            if let Some(state) = bufs.get_mut(&channel_id) {
                let bytes = std::mem::take(&mut state.pending_bytes);
                state.unread = 0;
                return PtyOutputPoll {
                    bytes,
                    closed: state.closed,
                    exit_code: state.exit_code,
                };
            }
        }
        PtyOutputPoll {
            bytes: Vec::new(),
            closed: true,
            exit_code: None,
        }
    }

    pub async fn write_stream(&self, channel_id: u32, data: Vec<u8>) -> Result<(), ProtocolError> {
        if !self.is_connected() {
            return Err(ProtocolError::Closed);
        }
        self.outbound_tx
            .send(Frame::stream_data(channel_id, data))
            .await
            .map_err(|_| ProtocolError::Closed)
    }

    pub async fn close_stream(&self, channel_id: u32) -> Result<(), ProtocolError> {
        self.shared.unregister_stream(channel_id);
        if !self.is_connected() {
            return Ok(());
        }
        let _ = self.outbound_tx.send(Frame::stream_close(channel_id)).await;
        Ok(())
    }

    pub async fn resize_pty(&self, channel_id: u32, cols: u16, rows: u16) -> Result<(), ProtocolError> {
        match self
            .call(RpcMethod::PtyResize {
                channel_id,
                cols,
                rows,
            })
            .await?
        {
            RpcResult::Ack => Ok(()),
            _ => Err(ProtocolError::Decode(t!("Respuesta RPC inválida para PtyResize").into())),
        }
    }

    pub async fn signal_pty(&self, channel_id: u32, signal: i32) -> Result<(), ProtocolError> {
        match self
            .call(RpcMethod::PtySignal { channel_id, signal })
            .await?
        {
            RpcResult::Ack => Ok(()),
            _ => Err(ProtocolError::Decode(t!("Respuesta RPC inválida para PtySignal").into())),
        }
    }
}

pub struct AgentDuplexChannel {
    channel_id: u32,
    pid: u32,
    outbound_tx: mpsc::Sender<Frame>,
    shared: Arc<ClientShared>,
    rx: Mutex<mpsc::UnboundedReceiver<Vec<u8>>>,
}

#[async_trait::async_trait]
impl ByteDuplexChannel for AgentDuplexChannel {
    fn channel_id(&self) -> u32 {
        self.channel_id
    }

    async fn send(&self, data: Vec<u8>) -> Result<(), BackendError> {
        self.outbound_tx
            .send(Frame::stream_data(self.channel_id, data))
            .await
            .map_err(|_| BackendError::Protocol(ProtocolError::Closed))
    }

    async fn recv(&self) -> Option<Vec<u8>> {
        let mut rx = self.rx.lock().await;
        rx.recv().await
    }

    async fn close(&self) -> Result<(), BackendError> {
        self.shared.unregister_stream(self.channel_id);
        let _ = self
            .outbound_tx
            .send(Frame::stream_close(self.channel_id))
            .await;
        Ok(())
    }
}

pub struct AgentPtyChannel {
    client: Arc<AgentClient>,
    inner: AgentDuplexChannel,
}

#[async_trait::async_trait]
impl ByteDuplexChannel for AgentPtyChannel {
    fn channel_id(&self) -> u32 {
        self.inner.channel_id()
    }

    async fn send(&self, data: Vec<u8>) -> Result<(), BackendError> {
        self.inner.send(data).await
    }

    async fn recv(&self) -> Option<Vec<u8>> {
        self.inner.recv().await
    }

    async fn close(&self) -> Result<(), BackendError> {
        self.inner.close().await
    }
}

#[async_trait::async_trait]
impl PtyChannel for AgentPtyChannel {
    fn pid(&self) -> u32 {
        self.inner.pid
    }

    async fn resize(&self, cols: u16, rows: u16) -> Result<(), BackendError> {
        self.client
            .resize_pty(self.inner.channel_id, cols, rows)
            .await
            .map_err(BackendError::from)
    }

    async fn send_signal(&self, signal: i32) -> Result<(), BackendError> {
        self.client
            .signal_pty(self.inner.channel_id, signal)
            .await
            .map_err(BackendError::from)
    }
}

#[async_trait::async_trait]
impl RuntimeBackend for Arc<AgentClient> {
    fn backend_id(&self) -> &'static str {
        "termux-agent"
    }

    fn capabilities(&self) -> BackendCapabilities {
        BackendCapabilities {
            supports_pty: true,
            supports_lsp: true,
            supports_watch: true,
            supports_remote_grep: true,
        }
    }

    async fn list_dir(&self, path: &str, show_hidden: bool) -> Result<Vec<DirEntryMeta>, BackendError> {
        self.fs_list_dir(path, show_hidden).await.map_err(Into::into)
    }

    async fn read_file(&self, path: &str) -> Result<FileSnapshot, BackendError> {
        self.fs_read_all(path).await.map_err(Into::into)
    }

    async fn write_file_atomic(
        &self,
        path: &str,
        expected_mtime_ns: Option<u64>,
        data: &[u8],
    ) -> Result<u64, BackendError> {
        self.fs_write_atomic(path, expected_mtime_ns, data.to_vec())
            .await
            .map_err(Into::into)
    }

    async fn spawn_pty(&self, spec: PtySpawnSpec) -> Result<Box<dyn PtyChannel>, BackendError> {
        let spawned = match self.call(RpcMethod::PtySpawn(spec)).await? {
            RpcResult::PtySpawned(res) => res,
            _ => return Err(BackendError::Other(t!("Respuesta inválida para PtySpawn").into())),
        };
        let rx = self.shared.register_stream_consumer(spawned.channel_id);
        Ok(Box::new(AgentPtyChannel {
            client: Arc::clone(self),
            inner: AgentDuplexChannel {
                channel_id: spawned.channel_id,
                pid: spawned.pid,
                outbound_tx: self.outbound_tx.clone(),
                shared: Arc::clone(&self.shared),
                rx: Mutex::new(rx),
            },
        }))
    }

    async fn spawn_lsp(
        &self,
        spec: ProcessSpawnSpec,
    ) -> Result<Box<dyn ByteDuplexChannel>, BackendError> {
        let spawned = match self.call(RpcMethod::LspSpawn(spec)).await? {
            RpcResult::LspSpawned(res) => res,
            _ => return Err(BackendError::Other(t!("Respuesta inválida para LspSpawn").into())),
        };
        let rx = self.shared.register_stream_consumer(spawned.channel_id);
        Ok(Box::new(AgentDuplexChannel {
            channel_id: spawned.channel_id,
            pid: spawned.pid,
            outbound_tx: self.outbound_tx.clone(),
            shared: Arc::clone(&self.shared),
            rx: Mutex::new(rx),
        }))
    }

    async fn exec_oneshot(&self, spec: OneshotSpec) -> Result<OneshotOutput, BackendError> {
        match self
            .call_with_timeout(
                RpcMethod::ProcExecOneshot(spec.clone()),
                Duration::from_millis(spec.timeout_ms.max(1_000) + 2_000),
            )
            .await?
        {
            RpcResult::Oneshot(out) => Ok(out),
            _ => Err(BackendError::Other(t!("Respuesta inválida para ProcExecOneshot").into())),
        }
    }

    async fn grep_search(&self, req: GrepSearchReq) -> Result<Vec<GrepFileMatch>, BackendError> {
        match self.call(RpcMethod::FsSearchGrep(req)).await? {
            RpcResult::GrepMatches(matches) => Ok(matches),
            _ => Err(BackendError::Other(t!("Respuesta inválida para FsSearchGrep").into())),
        }
    }
}
