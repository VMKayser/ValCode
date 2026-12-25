//! Abstracción `RuntimeBackend` unificada para almacenamiento local, agente Termux o futuro SSH.

use core_l10n::t;
use std::os::unix::fs::MetadataExt;
use std::path::Path;
use std::{fs, io};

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
    #[error("{}", t!("Operación no soportada por el backend: {0}", .0))]
    Unsupported(&'static str),
    #[error("{}", t!("Error de protocolo: {0}", .0))]
    Protocol(#[from] ProtocolError),
    #[error("{}", t!("Error de I/O: {0}", .0))]
    Io(#[from] std::io::Error),
    #[error("{}", t!("Error del backend: {0}", .0))]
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

/// `rename` borra sin avisar lo que hubiera en el destino; esto lo rechaza.
///
/// Cambiar solo mayúsculas sí vale en `/sdcard`, que no las distingue: ahí el destino «existe»
/// porque es el mismo archivo.
pub fn rename_without_replacing(from: &Path, to: &Path) -> io::Result<()> {
    if let Ok(there) = fs::symlink_metadata(to) {
        let ours = fs::symlink_metadata(from)?;
        if (there.dev(), there.ino()) != (ours.dev(), ours.ino()) {
            let name = to.file_name().unwrap_or_default().to_string_lossy();
            return Err(io::Error::new(io::ErrorKind::AlreadyExists, t!("ya existe «{0}» en esa carpeta", name)));
        }
    }
    fs::rename(from, to)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn renaming_never_destroys_another_file() {
        let dir = std::env::temp_dir().join(format!("valcode-rename-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        let (a, b, c) = (dir.join("a.txt"), dir.join("b.txt"), dir.join("c.txt"));
        fs::write(&a, "uno").unwrap();
        fs::write(&b, "dos").unwrap();

        let clash = rename_without_replacing(&a, &b).unwrap_err();
        assert_eq!(clash.kind(), io::ErrorKind::AlreadyExists);
        assert_eq!((fs::read_to_string(&a).unwrap(), fs::read_to_string(&b).unwrap()), ("uno".into(), "dos".into()));

        rename_without_replacing(&a, &c).unwrap();
        assert_eq!((a.exists(), fs::read_to_string(&c).unwrap()), (false, "uno".into()));
        fs::remove_dir_all(&dir).unwrap();
    }
}
