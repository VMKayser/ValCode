//! Autenticación HMAC-SHA256 mutua con nonces de 16 bytes y comparación en tiempo constante.

use core_l10n::t;
use std::io::Read;
use std::time::Duration;

use hmac::{Hmac, Mac};
use serde::{Deserialize, Serialize};
use sha2::Sha256;
use subtle::ConstantTimeEq;
use tokio::io::{AsyncRead, AsyncWrite};
use tokio::time::timeout;

use crate::framing::{
    decode_msgpack, encode_msgpack, read_frame, write_frame, Frame, FrameType, ProtocolError,
    PROTOCOL_VERSION,
};

type HmacSha256 = Hmac<Sha256>;

pub const SESSION_KEY_LEN: usize = 32;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub enum ControlMessage {
    Hello {
        client_nonce: [u8; 16],
        protocol_version: u8,
    },
    Challenge {
        server_nonce: [u8; 16],
        agent_version: String,
        pid: u32,
    },
    Auth {
        hmac_sha256: [u8; 32],
    },
    AuthOk {
        server_hmac: [u8; 32],
        protocol_version: u8,
    },
    AuthErr {
        detail: String,
    },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HandshakeInfo {
    pub agent_version: String,
    pub pid: u32,
    pub protocol_version: u8,
}

pub fn fill_random_bytes(dest: &mut [u8]) -> Result<(), ProtocolError> {
    let mut urandom = std::fs::File::open("/dev/urandom")?;
    urandom.read_exact(dest)?;
    Ok(())
}

pub fn generate_nonce() -> Result<[u8; 16], ProtocolError> {
    let mut nonce = [0u8; 16];
    fill_random_bytes(&mut nonce)?;
    Ok(nonce)
}

pub fn generate_session_token() -> Result<(Vec<u8>, String), ProtocolError> {
    let mut bytes = vec![0u8; SESSION_KEY_LEN];
    fill_random_bytes(&mut bytes)?;
    let hex = encode_hex(&bytes);
    Ok((bytes, hex))
}

pub fn encode_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0x0f) as usize] as char);
    }
    out
}

pub fn decode_hex(hex: &str) -> Result<Vec<u8>, ProtocolError> {
    let trimmed = hex.trim();
    if trimmed.len() % 2 != 0 || trimmed.is_empty() {
        return Err(ProtocolError::AuthFailed(t!("Token hexadecimal con longitud inválida").into()));
    }
    let raw = trimmed.as_bytes();
    let mut out = Vec::with_capacity(raw.len() / 2);
    for pair in raw.chunks_exact(2) {
        let hi = from_hex_digit(pair[0])?;
        let lo = from_hex_digit(pair[1])?;
        out.push((hi << 4) | lo);
    }
    Ok(out)
}

fn from_hex_digit(b: u8) -> Result<u8, ProtocolError> {
    match b {
        b'0'..=b'9' => Ok(b - b'0'),
        b'a'..=b'f' => Ok(b - b'a' + 10),
        b'A'..=b'F' => Ok(b - b'A' + 10),
        _ => Err(ProtocolError::AuthFailed(t!("Carácter hexadecimal inválido en token").into())),
    }
}

pub fn compute_auth_mac(key: &[u8], first_nonce: &[u8; 16], second_nonce: &[u8; 16]) -> Result<[u8; 32], ProtocolError> {
    let mut mac = HmacSha256::new_from_slice(key)
        .map_err(|_| ProtocolError::AuthFailed(t!("Clave HMAC inválida").into()))?;
    mac.update(first_nonce);
    mac.update(second_nonce);
    Ok(mac.finalize().into_bytes().into())
}

pub fn verify_auth_mac(
    key: &[u8],
    first_nonce: &[u8; 16],
    second_nonce: &[u8; 16],
    candidate: &[u8; 32],
) -> bool {
    match compute_auth_mac(key, first_nonce, second_nonce) {
        Ok(expected) => expected.ct_eq(candidate).into(),
        Err(_) => false,
    }
}

async fn read_control<R: AsyncRead + Unpin>(
    reader: &mut R,
    max_wait: Duration,
) -> Result<ControlMessage, ProtocolError> {
    let frame = timeout(max_wait, read_frame(reader))
        .await
        .map_err(|_| ProtocolError::Timeout)??;
    if frame.frame_type != FrameType::Control || frame.channel_id != 0 {
        return Err(ProtocolError::AuthFailed(
            t!("Se esperaba frame Control en channel_id = 0").into(),
        ));
    }
    decode_msgpack(&frame.payload)
}

async fn write_control<W: AsyncWrite + Unpin>(
    writer: &mut W,
    msg: &ControlMessage,
    max_wait: Duration,
) -> Result<(), ProtocolError> {
    let payload = encode_msgpack(msg)?;
    let frame = Frame::control(payload);
    timeout(max_wait, write_frame(writer, &frame))
        .await
        .map_err(|_| ProtocolError::Timeout)??;
    Ok(())
}

pub async fn client_handshake<S: AsyncRead + AsyncWrite + Unpin>(
    stream: &mut S,
    session_key: &[u8],
    step_timeout: Duration,
) -> Result<HandshakeInfo, ProtocolError> {
    let client_nonce = generate_nonce()?;
    write_control(
        stream,
        &ControlMessage::Hello {
            client_nonce,
            protocol_version: PROTOCOL_VERSION,
        },
        step_timeout,
    )
    .await?;

    let (server_nonce, agent_version, pid) = match read_control(stream, step_timeout).await? {
        ControlMessage::Challenge {
            server_nonce,
            agent_version,
            pid,
        } => (server_nonce, agent_version, pid),
        ControlMessage::AuthErr { detail } => return Err(ProtocolError::AuthFailed(detail)),
        _ => return Err(ProtocolError::AuthFailed(t!("Respuesta inesperada tras Hello").into())),
    };

    let mac = compute_auth_mac(session_key, &client_nonce, &server_nonce)?;
    write_control(stream, &ControlMessage::Auth { hmac_sha256: mac }, step_timeout).await?;

    match read_control(stream, step_timeout).await? {
        ControlMessage::AuthOk {
            server_hmac,
            protocol_version,
        } => {
            if !verify_auth_mac(session_key, &server_nonce, &client_nonce, &server_hmac) {
                return Err(ProtocolError::AuthFailed(
                    t!("HMAC mutuo del servidor inválido").into(),
                ));
            }
            Ok(HandshakeInfo {
                agent_version,
                pid,
                protocol_version,
            })
        }
        ControlMessage::AuthErr { detail } => Err(ProtocolError::AuthFailed(detail)),
        _ => Err(ProtocolError::AuthFailed(t!("Respuesta inesperada tras Auth").into())),
    }
}

pub async fn server_handshake<S: AsyncRead + AsyncWrite + Unpin>(
    stream: &mut S,
    session_key: &[u8],
    agent_version: &str,
    step_timeout: Duration,
) -> Result<(), ProtocolError> {
    let client_nonce = match read_control(stream, step_timeout).await? {
        ControlMessage::Hello {
            client_nonce,
            protocol_version,
        } => {
            if protocol_version != PROTOCOL_VERSION {
                let _ = write_control(
                    stream,
                    &ControlMessage::AuthErr {
                        detail: t!("Versión no soportada: {0}", protocol_version),
                    },
                    step_timeout,
                )
                .await;
                return Err(ProtocolError::UnsupportedVersion(protocol_version));
            }
            client_nonce
        }
        _ => {
            let _ = write_control(
                stream,
                &ControlMessage::AuthErr {
                    detail: t!("Se esperaba ControlMessage::Hello").into(),
                },
                step_timeout,
            )
            .await;
            return Err(ProtocolError::AuthFailed(t!("Handshake sin Hello").into()));
        }
    };

    let server_nonce = generate_nonce()?;
    write_control(
        stream,
        &ControlMessage::Challenge {
            server_nonce,
            agent_version: agent_version.to_string(),
            pid: std::process::id(),
        },
        step_timeout,
    )
    .await?;

    let client_mac = match read_control(stream, step_timeout).await? {
        ControlMessage::Auth { hmac_sha256 } => hmac_sha256,
        _ => {
            let _ = write_control(
                stream,
                &ControlMessage::AuthErr {
                    detail: t!("Se esperaba ControlMessage::Auth").into(),
                },
                step_timeout,
            )
            .await;
            return Err(ProtocolError::AuthFailed(t!("Falta mensaje Auth").into()));
        }
    };

    if !verify_auth_mac(session_key, &client_nonce, &server_nonce, &client_mac) {
        let _ = write_control(
            stream,
            &ControlMessage::AuthErr {
                detail: t!("HMAC inválido").into(),
            },
            step_timeout,
        )
        .await;
        return Err(ProtocolError::AuthFailed(t!("HMAC del cliente rechazado").into()));
    }

    let server_hmac = compute_auth_mac(session_key, &server_nonce, &client_nonce)?;
    write_control(
        stream,
        &ControlMessage::AuthOk {
            server_hmac,
            protocol_version: PROTOCOL_VERSION,
        },
        step_timeout,
    )
    .await?;

    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::io::duplex;

    #[test]
    fn hmac_verify_detects_tampering_and_hex_roundtrips() {
        let (key, hex) = generate_session_token().expect("token");
        assert_eq!(hex.len(), 64);
        assert_eq!(decode_hex(&hex).unwrap(), key);

        let n1 = generate_nonce().unwrap();
        let n2 = generate_nonce().unwrap();
        assert_ne!(n1, n2);

        let mut mac = compute_auth_mac(&key, &n1, &n2).unwrap();
        assert!(verify_auth_mac(&key, &n1, &n2, &mac));
        mac[0] ^= 0xff;
        assert!(!verify_auth_mac(&key, &n1, &n2, &mac));
    }

    #[tokio::test]
    async fn mutual_handshake_succeeds_with_matching_key_and_rejects_wrong_key() {
        let (key, _) = generate_session_token().unwrap();
        let (mut c, mut s) = duplex(4096);
        let key_srv = key.clone();

        let srv = tokio::spawn(async move {
            server_handshake(&mut s, &key_srv, "0.1.0", Duration::from_secs(2)).await
        });
        let cli = tokio::spawn(async move {
            client_handshake(&mut c, &key, Duration::from_secs(2)).await
        });

        let (r_srv, r_cli) = tokio::join!(srv, cli);
        r_srv.unwrap().expect("server handshake");
        let info = r_cli.unwrap().expect("client handshake");
        assert_eq!(info.agent_version, "0.1.0");
        assert_eq!(info.protocol_version, PROTOCOL_VERSION);

        let (mut c2, mut s2) = duplex(4096);
        let (right_key, _) = generate_session_token().unwrap();
        let (wrong_key, _) = generate_session_token().unwrap();

        let srv2 = tokio::spawn(async move {
            server_handshake(&mut s2, &right_key, "0.1.0", Duration::from_secs(2)).await
        });
        let cli2 = tokio::spawn(async move {
            client_handshake(&mut c2, &wrong_key, Duration::from_secs(2)).await
        });
        let (r_srv2, r_cli2) = tokio::join!(srv2, cli2);
        assert!(matches!(r_srv2.unwrap(), Err(ProtocolError::AuthFailed(_))));
        assert!(matches!(r_cli2.unwrap(), Err(ProtocolError::AuthFailed(_))));
    }
}
