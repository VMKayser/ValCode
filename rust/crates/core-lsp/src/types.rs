//! Tipos compartidos y utilidades URI para `core-lsp`.

use core_l10n::t;
use serde_json::Value;
use thiserror::Error;

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct LspDiagnostic {
    pub path: String,
    pub line: u32,
    pub start_col_utf16: u32,
    pub end_line: u32,
    pub end_col_utf16: u32,
    /// 1 = Error, 2 = Warning, 3 = Information, 4 = Hint.
    pub severity: u8,
    pub message: String,
    pub source: Option<String>,
    /// Tal como lo mandó el servidor, que lo pide así para corregirlo. Los de ValCode no lo tienen.
    pub raw: Value,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct LspCompletionItem {
    pub label: String,
    /// Lo que va pegado al nombre, como los parámetros.
    pub signature: Option<String>,
    /// De dónde sale, como el módulo.
    pub origin: Option<String>,
    pub detail: Option<String>,
    pub insert_text: String,
    /// `insert_text` es una plantilla con huecos.
    pub is_snippet: bool,
    pub kind: u8,
    pub documentation: Option<String>,
    /// Lo que se compara con lo escrito, si no es `label`.
    pub filter_text: Option<String>,
    pub sort_text: Option<String>,
    pub is_preselected: bool,
    pub is_deprecated: bool,
    /// Columnas que reemplaza en la línea del cursor.
    pub edit_cols_utf16: Option<(u32, u32)>,
    /// Lo que cambia en otra parte, como un `import`.
    pub additional_edits: Vec<LspTextEdit>,
    /// Tal como la mandó el servidor, si todavía puede contar más de ella: su documentación o su `import`.
    pub unresolved: Option<Value>,
    /// Lo que pide hacer después de escribirla: `command` y `arguments`.
    pub command: Option<Value>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct LspCompletionList {
    pub items: Vec<LspCompletionItem>,
    /// Con otra letra hay que volver a preguntar.
    pub is_incomplete: bool,
}

/// Un elemento del esquema. Van en el orden del texto, con cada uno detrás del que lo contiene.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LspSymbol {
    pub name: String,
    pub detail: String,
    /// `SymbolKind` del protocolo, de 1 a 26.
    pub kind: u8,
    pub depth: u32,
    pub start_line: u32,
    pub end_line: u32,
    pub name_line: u32,
    pub name_col_utf16: u32,
    pub is_deprecated: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LspHoverInfo {
    pub markdown: String,
    pub start_line: Option<u32>,
    pub start_col_utf16: Option<u32>,
    pub end_line: Option<u32>,
    pub end_col_utf16: Option<u32>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LspLocation {
    pub path: String,
    pub line: u32,
    pub col_utf16: u32,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LspTextEdit {
    pub start_line: u32,
    pub start_col_utf16: u32,
    pub end_line: u32,
    pub end_col_utf16: u32,
    pub new_text: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LspServerStatus {
    pub language_id: String,
    pub command: String,
    pub root_path: String,
    pub running: bool,
    pub diagnostic_count: u32,
}

#[derive(Debug, Error)]
pub enum LspError {
    #[error("{}", t!("el lenguaje '{0}' no tiene servidor LSP configurado en languages.toml", .0))]
    UnsupportedLanguage(String),
    #[error("{}", t!("error del backend de procesos LSP: {0}", .0))]
    Backend(String),
    #[error("{}", t!("canal LSP cerrado"))]
    ChannelClosed,
    #[error("{}", t!("timeout esperando respuesta del servidor LSP"))]
    Timeout,
    #[error("{}", t!("error JSON-RPC ({0}): {1}", .code, .detail))]
    Rpc { code: i64, detail: String },
    #[error("{}", t!("El servidor aún está leyendo el proyecto. Vuelve a intentarlo en un momento."))]
    StillReading,
    #[error("{}", t!("error parseando mensaje LSP: {0}", .0))]
    Protocol(String),
}

pub fn path_to_file_uri(path: &str) -> String {
    if path.starts_with("file://") {
        return path.to_string();
    }
    let normalized = if path.starts_with('/') {
        path.to_string()
    } else {
        format!("/{path}")
    };
    let mut out = String::with_capacity(7 + normalized.len());
    out.push_str("file://");
    for byte in normalized.bytes() {
        match byte {
            b'A'..=b'Z'
            | b'a'..=b'z'
            | b'0'..=b'9'
            | b'/'
            | b'-'
            | b'_'
            | b'.'
            | b'~'
            | b':' => out.push(byte as char),
            other => {
                out.push('%');
                const HEX: &[u8; 16] = b"0123456789ABCDEF";
                out.push(HEX[(other >> 4) as usize] as char);
                out.push(HEX[(other & 0x0f) as usize] as char);
            }
        }
    }
    out
}

pub fn file_uri_to_path(uri: &str) -> String {
    let raw = uri.strip_prefix("file://").unwrap_or(uri);
    let bytes = raw.as_bytes();
    let mut decoded = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(hi), Some(lo)) = (hex_val(bytes[i + 1]), hex_val(bytes[i + 2])) {
                decoded.push((hi << 4) | lo);
                i += 3;
                continue;
            }
        }
        decoded.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&decoded).into_owned()
}

fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn file_uri_roundtrips_with_spaces_and_accents() {
        let p = "/data/data/com.termux/files/home/mi proyecto/código.rs";
        let uri = path_to_file_uri(p);
        assert!(uri.starts_with("file:///data/data/"));
        assert!(!uri.contains(' '));
        assert_eq!(file_uri_to_path(&uri), p);
    }
}
