//! Framing incremental `Content-Length: N\r\n\r\n<JSON>` para LSP sobre `stdio`.

use core_l10n::t;
use serde_json::Value;

use crate::types::LspError;

const MAX_HEADER_BYTES: usize = 8 * 1024;
const MAX_LSP_BODY_BYTES: usize = 16 * 1024 * 1024;

#[derive(Default)]
pub struct LspFramingBuffer {
    buf: Vec<u8>,
}

impl LspFramingBuffer {
    pub fn push_bytes(&mut self, data: &[u8]) {
        self.buf.extend_from_slice(data);
    }

    /// Tras un error se puede seguir: lo que no se entendía ya no está.
    pub fn next_message(&mut self) -> Result<Option<Value>, LspError> {
        let Some(header_end) = find_header_end(&self.buf) else {
            if self.buf.len() > MAX_HEADER_BYTES {
                self.buf.clear();
                return Err(LspError::Protocol(t!("Encabezado LSP excede límite de 8 KiB").into()));
            }
            return Ok(None);
        };

        let Ok(header_str) = std::str::from_utf8(&self.buf[..header_end]) else {
            self.buf.clear();
            return Err(LspError::Protocol(t!("Encabezado LSP no es UTF-8").into()));
        };
        let mut content_length: Option<usize> = None;
        for line in header_str.split("\r\n") {
            if let Some((name, val)) = line.split_once(':') {
                if name.trim().eq_ignore_ascii_case("content-length") {
                    content_length = val.trim().parse::<usize>().ok();
                }
            }
        }

        let Some(body_len) = content_length else {
            self.buf.drain(..header_end + 4);
            return Err(LspError::Protocol(t!("Falta encabezado Content-Length en mensaje LSP").into()));
        };
        if body_len > MAX_LSP_BODY_BYTES {
            self.buf.clear();
            return Err(LspError::Protocol(t!("Cuerpo LSP demasiado grande ({0} bytes)", body_len)));
        }

        let body_start = header_end + 4;
        let frame_end = body_start + body_len;
        if self.buf.len() < frame_end {
            return Ok(None);
        }

        let parsed = serde_json::from_slice(&self.buf[body_start..frame_end]);
        self.buf.drain(..frame_end);
        parsed.map(Some).map_err(|e| LspError::Protocol(t!("JSON LSP inválido: {0}", e)))
    }
}

pub fn encode_lsp_message(msg: &Value) -> Result<Vec<u8>, LspError> {
    let body = serde_json::to_vec(msg).map_err(|e| LspError::Protocol(e.to_string()))?;
    let header = format!("Content-Length: {}\r\n\r\n", body.len());
    let mut out = Vec::with_capacity(header.len() + body.len());
    out.extend_from_slice(header.as_bytes());
    out.extend_from_slice(&body);
    Ok(out)
}

fn find_header_end(buf: &[u8]) -> Option<usize> {
    buf.windows(4).position(|w| w == b"\r\n\r\n")
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn parses_split_and_coalesced_lsp_frames() {
        let m1 = encode_lsp_message(&json!({"jsonrpc":"2.0","id":1,"result":{"ok":true}})).unwrap();
        let m2 = encode_lsp_message(&json!({"jsonrpc":"2.0","method":"textDocument/publishDiagnostics","params":{"uri":"file:///a.rs","diagnostics":[]}})).unwrap();

        let mut combined = Vec::new();
        combined.extend_from_slice(&m1);
        combined.extend_from_slice(&m2);

        let mut framer = LspFramingBuffer::default();
        // Alimentar byte a byte para validar reensamblado arbitrario.
        for chunk in combined.chunks(5) {
            framer.push_bytes(chunk);
        }
        let dec1 = framer.next_message().unwrap().unwrap();
        assert_eq!(dec1["id"], 1);
        let dec2 = framer.next_message().unwrap().unwrap();
        assert_eq!(dec2["method"], "textDocument/publishDiagnostics");
        assert!(framer.next_message().unwrap().is_none());

        for broken in ["Content-Length: 3\r\n\r\n{x}", "Otra-Cosa: 1\r\n\r\n"] {
            framer.push_bytes(broken.as_bytes());
            framer.push_bytes(&m1);
            assert!(framer.next_message().is_err());
            assert_eq!(framer.next_message().unwrap().unwrap()["id"], 1);
        }
    }
}
