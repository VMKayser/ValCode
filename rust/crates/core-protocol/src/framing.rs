//! Framing binario multiplexado de 12 bytes y serialización MessagePack para `core-protocol`.
//!
//! Formato del encabezado (Big-Endian):
//! - bytes `0..2`: Magic = `0x56, 0x43` (`"VC"`)
//! - byte `2`: Version = `1`
//! - byte `3`: `FrameType` (`0x01`..=`0x06`)
//! - bytes `4..8`: `channel_id` (`u32`, `0` para control/RPC global, `>= 1` para streams)
//! - bytes `8..12`: `payload_len` (`u32`, máximo estricto 16 MiB)

use core_l10n::t;
use serde::{de::DeserializeOwned, Serialize};
use thiserror::Error;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};

pub const FRAME_MAGIC: [u8; 2] = [0x56, 0x43];
pub const PROTOCOL_VERSION: u8 = 1;
pub const HEADER_LEN: usize = 12;
pub const MAX_PAYLOAD_LEN: usize = 16 * 1024 * 1024;

#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FrameType {
    Control = 0x01,
    RpcReq = 0x02,
    RpcRes = 0x03,
    RpcEvent = 0x04,
    StreamData = 0x05,
    StreamClose = 0x06,
}

impl TryFrom<u8> for FrameType {
    type Error = ProtocolError;

    fn try_from(value: u8) -> Result<Self, Self::Error> {
        match value {
            0x01 => Ok(Self::Control),
            0x02 => Ok(Self::RpcReq),
            0x03 => Ok(Self::RpcRes),
            0x04 => Ok(Self::RpcEvent),
            0x05 => Ok(Self::StreamData),
            0x06 => Ok(Self::StreamClose),
            other => Err(ProtocolError::InvalidFrameType(other)),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Frame {
    pub frame_type: FrameType,
    pub channel_id: u32,
    pub payload: Vec<u8>,
}

impl Frame {
    pub fn control(payload: Vec<u8>) -> Self {
        Self {
            frame_type: FrameType::Control,
            channel_id: 0,
            payload,
        }
    }

    pub fn rpc_req(payload: Vec<u8>) -> Self {
        Self {
            frame_type: FrameType::RpcReq,
            channel_id: 0,
            payload,
        }
    }

    pub fn rpc_res(payload: Vec<u8>) -> Self {
        Self {
            frame_type: FrameType::RpcRes,
            channel_id: 0,
            payload,
        }
    }

    pub fn rpc_event(payload: Vec<u8>) -> Self {
        Self {
            frame_type: FrameType::RpcEvent,
            channel_id: 0,
            payload,
        }
    }

    pub fn stream_data(channel_id: u32, payload: Vec<u8>) -> Self {
        Self {
            frame_type: FrameType::StreamData,
            channel_id,
            payload,
        }
    }

    pub fn stream_close(channel_id: u32) -> Self {
        Self {
            frame_type: FrameType::StreamClose,
            channel_id,
            payload: Vec::new(),
        }
    }
}

#[derive(Debug, Error)]
pub enum ProtocolError {
    #[error("{}", t!("Magic inválido en encabezado de frame (se esperaba 0x5643 'VC')"))]
    InvalidMagic,
    #[error("{}", t!("Versión de protocolo no soportada: {0}", .0))]
    UnsupportedVersion(u8),
    #[error("Tipo de frame desconocido: 0x{0:02x}")]
    InvalidFrameType(u8),
    #[error("{}", t!("Payload excede límite máximo de 16 MiB ({0} bytes)", .0))]
    PayloadTooLarge(usize),
    #[error("{}", t!("Conexión cerrada por el extremo remoto"))]
    Closed,
    #[error("{}", t!("Error de I/O: {0}", .0))]
    Io(#[from] std::io::Error),
    #[error("{}", t!("Error serializando MessagePack: {0}", .0))]
    Encode(String),
    #[error("{}", t!("Error deserializando MessagePack: {0}", .0))]
    Decode(String),
    #[error("{}", t!("Autenticación HMAC fallida: {0}", .0))]
    AuthFailed(String),
    #[error("{}", t!("Timeout en operación de protocolo"))]
    Timeout,
    #[error("{}", t!("Error RPC remoto ({0}): {1}", .code, .detail))]
    RpcRemote { code: i32, detail: String },
}

pub fn encode_header(frame_type: FrameType, channel_id: u32, payload_len: usize) -> Result<[u8; HEADER_LEN], ProtocolError> {
    if payload_len > MAX_PAYLOAD_LEN {
        return Err(ProtocolError::PayloadTooLarge(payload_len));
    }
    let len_u32 = u32::try_from(payload_len).map_err(|_| ProtocolError::PayloadTooLarge(payload_len))?;
    let mut header = [0u8; HEADER_LEN];
    header[0] = FRAME_MAGIC[0];
    header[1] = FRAME_MAGIC[1];
    header[2] = PROTOCOL_VERSION;
    header[3] = frame_type as u8;
    header[4..8].copy_from_slice(&channel_id.to_be_bytes());
    header[8..12].copy_from_slice(&len_u32.to_be_bytes());
    Ok(header)
}

pub fn decode_header(header: &[u8; HEADER_LEN]) -> Result<(FrameType, u32, usize), ProtocolError> {
    if header[0..2] != FRAME_MAGIC {
        return Err(ProtocolError::InvalidMagic);
    }
    if header[2] != PROTOCOL_VERSION {
        return Err(ProtocolError::UnsupportedVersion(header[2]));
    }
    let frame_type = FrameType::try_from(header[3])?;
    let channel_id = u32::from_be_bytes([header[4], header[5], header[6], header[7]]);
    let payload_len = u32::from_be_bytes([header[8], header[9], header[10], header[11]]) as usize;
    if payload_len > MAX_PAYLOAD_LEN {
        return Err(ProtocolError::PayloadTooLarge(payload_len));
    }
    Ok((frame_type, channel_id, payload_len))
}

pub async fn write_frame<W: AsyncWrite + Unpin>(writer: &mut W, frame: &Frame) -> Result<(), ProtocolError> {
    let header = encode_header(frame.frame_type, frame.channel_id, frame.payload.len())?;
    writer.write_all(&header).await?;
    if !frame.payload.is_empty() {
        writer.write_all(&frame.payload).await?;
    }
    writer.flush().await?;
    Ok(())
}

pub async fn read_frame<R: AsyncRead + Unpin>(reader: &mut R) -> Result<Frame, ProtocolError> {
    let mut header = [0u8; HEADER_LEN];
    match reader.read_exact(&mut header).await {
        Ok(_) => {}
        Err(err) if err.kind() == std::io::ErrorKind::UnexpectedEof => {
            return Err(ProtocolError::Closed);
        }
        Err(err) => return Err(ProtocolError::Io(err)),
    }
    let (frame_type, channel_id, payload_len) = decode_header(&header)?;
    let mut payload = vec![0u8; payload_len];
    if payload_len > 0 {
        match reader.read_exact(&mut payload).await {
            Ok(_) => {}
            Err(err) if err.kind() == std::io::ErrorKind::UnexpectedEof => {
                return Err(ProtocolError::Closed);
            }
            Err(err) => return Err(ProtocolError::Io(err)),
        }
    }
    Ok(Frame {
        frame_type,
        channel_id,
        payload,
    })
}

pub fn encode_msgpack<T: Serialize>(value: &T) -> Result<Vec<u8>, ProtocolError> {
    rmp_serde::to_vec_named(value).map_err(|e| ProtocolError::Encode(e.to_string()))
}

pub fn decode_msgpack<T: DeserializeOwned>(bytes: &[u8]) -> Result<T, ProtocolError> {
    rmp_serde::from_slice(bytes).map_err(|e| ProtocolError::Decode(e.to_string()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::io::duplex;

    #[tokio::test]
    async fn roundtrip_all_frame_types() {
        let types = [
            (FrameType::Control, 0, b"ctrl".to_vec()),
            (FrameType::RpcReq, 0, b"req".to_vec()),
            (FrameType::RpcRes, 0, b"res".to_vec()),
            (FrameType::RpcEvent, 0, b"evt".to_vec()),
            (FrameType::StreamData, 7, b"\x1b[32mhello\x1b[0m".to_vec()),
            (FrameType::StreamClose, 7, Vec::new()),
        ];

        let (mut client, mut server) = duplex(1024);
        for (ft, cid, payload) in types {
            let f = Frame {
                frame_type: ft,
                channel_id: cid,
                payload: payload.clone(),
            };
            write_frame(&mut client, &f).await.expect("write");
            let read = read_frame(&mut server).await.expect("read");
            assert_eq!(read.frame_type, ft);
            assert_eq!(read.channel_id, cid);
            assert_eq!(read.payload, payload);
        }
    }

    #[test]
    fn rejects_bad_magic_version_type_and_oversize() {
        let mut bad_magic = encode_header(FrameType::Control, 0, 4).unwrap();
        bad_magic[0] = 0x00;
        assert!(matches!(decode_header(&bad_magic), Err(ProtocolError::InvalidMagic)));

        let mut bad_ver = encode_header(FrameType::Control, 0, 4).unwrap();
        bad_ver[2] = 99;
        assert!(matches!(decode_header(&bad_ver), Err(ProtocolError::UnsupportedVersion(99))));

        let mut bad_type = encode_header(FrameType::Control, 0, 4).unwrap();
        bad_type[3] = 0x7f;
        assert!(matches!(decode_header(&bad_type), Err(ProtocolError::InvalidFrameType(0x7f))));

        assert!(matches!(
            encode_header(FrameType::StreamData, 1, MAX_PAYLOAD_LEN + 1),
            Err(ProtocolError::PayloadTooLarge(_))
        ));

        let mut oversized_header = [0x56, 0x43, 1, FrameType::StreamData as u8, 0, 0, 0, 1, 0, 0, 0, 0];
        let over = (MAX_PAYLOAD_LEN as u32 + 1).to_be_bytes();
        oversized_header[8..12].copy_from_slice(&over);
        assert!(matches!(
            decode_header(&oversized_header),
            Err(ProtocolError::PayloadTooLarge(_))
        ));
    }
}
