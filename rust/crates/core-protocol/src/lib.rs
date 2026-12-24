//! Protocolo binario multiplexado, autenticación HMAC-SHA256 y `RuntimeBackend` de ValCode.

pub mod auth;
pub mod backend;
pub mod client;
pub mod framing;
pub mod rpc;

pub use auth::{
    client_handshake, compute_auth_mac, decode_hex, encode_hex, generate_nonce,
    generate_session_token, server_handshake, verify_auth_mac, ControlMessage, HandshakeInfo,
    SESSION_KEY_LEN,
};
pub use backend::{
    rename_without_replacing, BackendCapabilities, BackendError, ByteDuplexChannel, PtyChannel, RuntimeBackend,
};
pub use client::{AgentClient, AgentDuplexChannel, AgentPtyChannel, OutputSignal, PtyOutputPoll};
pub use framing::{
    decode_header, decode_msgpack, encode_header, encode_msgpack, read_frame, write_frame, Frame,
    FrameType, ProtocolError, FRAME_MAGIC, HEADER_LEN, MAX_PAYLOAD_LEN, PROTOCOL_VERSION,
};
pub use rpc::{
    DirEntryMeta, ExcludeRule, FileChunk, FileSnapshot, FileStatInfo, GrepFileMatch, GrepLineMatch,
    GrepSearchReq, OneshotOutput, OneshotSpec, ProcessSpawnResult, ProcessSpawnSpec,
    PtyInfo, PtySpawnResult, PtySpawnSpec, RpcEvent, RpcMethod, RpcOutcome, RpcRequest, RpcResponse,
    RpcResult, SysEnvInfo,
};
