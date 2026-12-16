//! Abstracción `RuntimeBackend` unificada para almacenamiento local, agente Termux o futuro SSH.

use thiserror::Error;

use crate::framing::ProtocolError;
use crate::rpc::{
    DirEntryMeta, FileSnapshot, GrepFileMatch, GrepSearchReq, OneshotOutput, OneshotSpec,
    ProcessSpawnSpec, PtySpawnSpec,
};

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BackendCapabilities {
    pub supports_pty: bool,
    pub supports_lsp: bool,
    pub supports_watch: bool,
    pub supports_remote_grep: bool,
}

#[derive(Debug, Error)]
pub enum BackendError {
    #[error("Operación no soportada por el backend: {0}")]
    Unsupported(&'static str),
    #[error("Error de protocolo: {0}")]
    Protocol(#[from] ProtocolError),
    #[error("Error de I/O: {0}")]
    Io(#[from] std::io::Error),
    #[error("Error del backend: {0}")]
    Other(String),
}

#[async_trait::async_trait]
pub trait ByteDuplexChannel: Send + Sync {
    fn channel_id(&self) -> u32;
    async fn send(&self, data: Vec<u8>) -> Result<(), BackendError>;
    async fn recv(&self) -> Option<Vec<u8>>;
    async fn close(&self) -> Result<(), BackendError>;
}

#[async_trait::async_trait]
pub trait PtyChannel: ByteDuplexChannel {
    fn pid(&self) -> u32;
    async fn resize(&self, cols: u16, rows: u16) -> Result<(), BackendError>;
    async fn send_signal(&self, signal: i32) -> Result<(), BackendError>;
}

#[async_trait::async_trait]
pub trait RuntimeBackend: Send + Sync {
    fn backend_id(&self) -> &'static str;
    fn capabilities(&self) -> BackendCapabilities;

    async fn list_dir(&self, path: &str, show_hidden: bool) -> Result<Vec<DirEntryMeta>, BackendError>;
    async fn read_file(&self, path: &str) -> Result<FileSnapshot, BackendError>;
    async fn write_file_atomic(
        &self,
        path: &str,
        expected_mtime_ns: Option<u64>,
        data: &[u8],
    ) -> Result<u64, BackendError>;

    async fn spawn_pty(&self, spec: PtySpawnSpec) -> Result<Box<dyn PtyChannel>, BackendError>;
    async fn spawn_lsp(
        &self,
        spec: ProcessSpawnSpec,
    ) -> Result<Box<dyn ByteDuplexChannel>, BackendError>;
    async fn exec_oneshot(&self, spec: OneshotSpec) -> Result<OneshotOutput, BackendError>;
    async fn grep_search(&self, req: GrepSearchReq) -> Result<Vec<GrepFileMatch>, BackendError>;
}
