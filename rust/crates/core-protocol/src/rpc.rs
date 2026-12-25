//! Catálogo completo de mensajes RPC y eventos serializados por MessagePack.

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};

mod raw_bytes {
    use serde::{de::Visitor, Deserializer, Serializer};
    use std::fmt;

    pub fn serialize<S: Serializer>(data: &[u8], serializer: S) -> Result<S::Ok, S::Error> {
        serializer.serialize_bytes(data)
    }

    pub fn deserialize<'de, D: Deserializer<'de>>(deserializer: D) -> Result<Vec<u8>, D::Error> {
        struct BytesVisitor;

        impl<'de> Visitor<'de> for BytesVisitor {
            type Value = Vec<u8>;

            fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
                f.write_str("bytes crudos o secuencia de bytes")
            }

            fn visit_bytes<E: serde::de::Error>(self, v: &[u8]) -> Result<Vec<u8>, E> {
                Ok(v.to_vec())
            }

            fn visit_byte_buf<E: serde::de::Error>(self, v: Vec<u8>) -> Result<Vec<u8>, E> {
                Ok(v)
            }

            fn visit_seq<A: serde::de::SeqAccess<'de>>(
                self,
                mut seq: A,
            ) -> Result<Vec<u8>, A::Error> {
                let mut out = Vec::with_capacity(seq.size_hint().unwrap_or(0));
                while let Some(b) = seq.next_element::<u8>()? {
                    out.push(b);
                }
                Ok(out)
            }
        }

        deserializer.deserialize_any(BytesVisitor)
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct SysEnvInfo {
    pub home: String,
    pub prefix: String,
    pub path: String,
    pub shell: String,
    pub arch: String,
    pub ram_mb: u64,
    pub agent_version: String,
    pub pid: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct DirEntryMeta {
    pub name: String,
    pub path: String,
    pub is_dir: bool,
    pub is_symlink: bool,
    pub size: u64,
    pub mtime_ns: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct FileStatInfo {
    pub path: String,
    pub size: u64,
    pub mtime_ns: u64,
    pub is_dir: bool,
    pub is_symlink: bool,
    pub readonly: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct FileChunk {
    #[serde(with = "raw_bytes")]
    pub bytes: Vec<u8>,
    pub eof: bool,
    pub total_size: u64,
    pub mtime_ns: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct FileSnapshot {
    pub path: String,
    #[serde(with = "raw_bytes")]
    pub bytes: Vec<u8>,
    pub mtime_ns: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct GrepLineMatch {
    pub line_number: u32,
    pub line_text: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct GrepFileMatch {
    pub path: String,
    pub matches: Vec<GrepLineMatch>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct GrepSearchReq {
    pub root: String,
    pub query: String,
    pub regex: bool,
    pub case_sensitive: bool,
    pub max_results: u32,
    #[serde(default)]
    pub exclude: Vec<ExcludeRule>,
}

/// Algo que no se enseña ni se busca.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct ExcludeRule {
    /// Con rutas relativas a la raíz del proyecto.
    pub glob: String,
    /// Solo si al lado hay algo con este nombre, donde `$(basename)` es el suyo sin extensión.
    pub when: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct PtySpawnSpec {
    pub cmd: Option<String>,
    pub args: Vec<String>,
    pub cwd: String,
    pub env: BTreeMap<String, String>,
    pub cols: u16,
    pub rows: u16,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct PtySpawnResult {
    pub channel_id: u32,
    pub pid: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct PtyInfo {
    pub channel_id: u32,
    pub pid: u32,
    /// `Some` si el proceso ya terminó pero aún queda salida o el aviso de salida por entregar.
    pub exit_code: Option<i32>,
    /// Total de bytes que el PTY ha producido desde que se creó.
    pub end_seq: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct ProcessSpawnSpec {
    pub cmd: String,
    pub args: Vec<String>,
    pub cwd: String,
    pub env: BTreeMap<String, String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct ProcessSpawnResult {
    pub channel_id: u32,
    pub pid: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct OneshotSpec {
    pub cmd: String,
    pub args: Vec<String>,
    pub cwd: Option<String>,
    pub env: BTreeMap<String, String>,
    pub stdin_data: Option<Vec<u8>>,
    pub timeout_ms: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct OneshotOutput {
    pub exit_code: i32,
    #[serde(with = "raw_bytes")]
    pub stdout: Vec<u8>,
    #[serde(with = "raw_bytes")]
    pub stderr: Vec<u8>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct RpcRequest {
    pub req_id: u64,
    pub method: RpcMethod,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub enum RpcMethod {
    SysPing {
        ts_ms: u64,
    },
    SysEnvInfo,
    SysShutdown {
        reason: String,
    },
    FsListDir {
        path: String,
        show_hidden: bool,
    },
    FsStat {
        path: String,
    },
    FsReadChunk {
        path: String,
        offset: u64,
        max_bytes: u32,
    },
    FsWriteAtomic {
        path: String,
        expected_mtime_ns: Option<u64>,
        #[serde(with = "raw_bytes")]
        bytes: Vec<u8>,
    },
    FsMkdir {
        path: String,
        recursive: bool,
    },
    FsDelete {
        path: String,
        recursive: bool,
    },
    FsRename {
        from: String,
        to: String,
    },
    FsWatchStart {
        root_path: String,
    },
    FsWatchStop {
        watch_id: u64,
    },
    FsSearchGrep(GrepSearchReq),
    PtySpawn(PtySpawnSpec),
    PtyResize {
        channel_id: u32,
        cols: u16,
        rows: u16,
    },
    PtySignal {
        channel_id: u32,
        signal: i32,
    },
    LspSpawn(ProcessSpawnSpec),
    ProcExecOneshot(OneshotSpec),
    ProcWhich {
        binaries: Vec<String>,
    },
    /// Lista los PTYs vivos o terminados sin entregar (para reanudar tras reconectar).
    PtyList,
    /// Reengancha un PTY existente a esta conexión reenviando la salida desde `from_seq`.
    PtyAttach {
        channel_id: u32,
        from_seq: u64,
    },
    /// Rutas de los archivos bajo `root`, relativas a él y sin lo que excluye `.gitignore`.
    FsListFiles {
        root: String,
        max_files: u32,
        #[serde(default)]
        exclude: Vec<ExcludeRule>,
    },
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct RpcResponse {
    pub req_id: u64,
    pub outcome: RpcOutcome,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub enum RpcOutcome {
    Ok(RpcResult),
    Err { code: i32, detail: String },
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub enum RpcResult {
    Pong {
        ts_ms: u64,
        server_ts_ms: u64,
    },
    EnvInfo(SysEnvInfo),
    Ack,
    DirListing(Vec<DirEntryMeta>),
    Stat(FileStatInfo),
    Chunk(FileChunk),
    Written {
        new_mtime_ns: u64,
    },
    WatchStarted {
        watch_id: u64,
    },
    GrepMatches(Vec<GrepFileMatch>),
    PtySpawned(PtySpawnResult),
    LspSpawned(ProcessSpawnResult),
    Oneshot(OneshotOutput),
    WhichMap(BTreeMap<String, Option<String>>),
    PtyList(Vec<PtyInfo>),
    PtyAttached {
        channel_id: u32,
        /// Secuencia (bytes totales emitidos por el PTY) desde la que se reanuda el envío.
        resumed_from_seq: u64,
        /// `true` si parte de la salida pedida ya salió del búfer circular y se perdió.
        gap: bool,
    },
    FileList(Vec<String>),
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub enum RpcEvent {
    PtyExited {
        channel_id: u32,
        exit_code: i32,
    },
    LspExited {
        channel_id: u32,
        exit_code: i32,
    },
    FsWatchEvent {
        watch_id: u64,
        path: String,
        kind: String,
    },
    AgentShuttingDown {
        reason: String,
    },
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::framing::{decode_msgpack, encode_msgpack};

    #[test]
    fn roundtrip_rpc_request_with_raw_bytes_and_response() {
        let req = RpcRequest {
            req_id: 42,
            method: RpcMethod::FsWriteAtomic {
                path: "/data/data/com.termux/files/home/app.rs".into(),
                expected_mtime_ns: Some(123_456_789),
                bytes: vec![0, 1, 2, 255, b'a', b'b'],
            },
        };
        let encoded = encode_msgpack(&req).expect("encode req");
        let decoded: RpcRequest = decode_msgpack(&encoded).expect("decode req");
        assert_eq!(decoded, req);

        let res = RpcResponse {
            req_id: 42,
            outcome: RpcOutcome::Ok(RpcResult::Written {
                new_mtime_ns: 987_654_321,
            }),
        };
        let encoded_res = encode_msgpack(&res).expect("encode res");
        let decoded_res: RpcResponse = decode_msgpack(&encoded_res).expect("decode res");
        assert_eq!(decoded_res, res);
    }
}
