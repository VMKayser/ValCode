//! Tipos y errores para Debug Adapter Protocol (DAP).

use core_l10n::t;
use serde::{Deserialize, Serialize};
use thiserror::Error;

#[derive(Debug, Error)]
pub enum DapError {
    #[error("{}", t!("Error de protocolo DAP: {0}", .0))]
    Protocol(String),
    #[error("{}", t!("Error del adaptador DAP: {0}", .0))]
    Adapter(String),
    #[error("{}", t!("Timeout en operación DAP: {0}", .0))]
    Timeout(&'static str),
    #[error("{}", t!("Canal DAP cerrado"))]
    ChannelClosed,
    #[error("{}", t!("Estado DAP inválido: {0}", .0))]
    InvalidState(&'static str),
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub enum DapSessionState {
    Idle,
    Initializing,
    Running,
    Stopped,
    Terminated,
}

impl DapSessionState {
    pub fn as_str(self) -> &'static str {
        match self {
            DapSessionState::Idle => "idle",
            DapSessionState::Initializing => "initializing",
            DapSessionState::Running => "running",
            DapSessionState::Stopped => "stopped",
            DapSessionState::Terminated => "terminated",
        }
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DapBreakpoint {
    pub path: String,
    pub line_0based: u32,
    pub verified: bool,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DapStackFrame {
    pub id: i64,
    pub name: String,
    pub source_path: Option<String>,
    pub line_1based: u32,
    pub column: u32,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DapScope {
    pub name: String,
    pub variables_reference: i64,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DapVariable {
    pub name: String,
    pub value: String,
    pub var_type: Option<String>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DapConsoleLine {
    pub category: String,
    pub text: String,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DapSnapshot {
    pub state: DapSessionState,
    pub language_id: String,
    pub program: String,
    pub active_path: Option<String>,
    pub active_line_1based: Option<u32>,
    pub stop_reason: Option<String>,
    pub frames: Vec<DapStackFrame>,
    pub selected_frame_id: Option<i64>,
    pub variables: Vec<DapVariable>,
    pub console: Vec<DapConsoleLine>,
}

impl DapSnapshot {
    pub fn idle() -> Self {
        Self {
            state: DapSessionState::Idle,
            language_id: String::new(),
            program: String::new(),
            active_path: None,
            active_line_1based: None,
            stop_reason: None,
            frames: Vec::new(),
            selected_frame_id: None,
            variables: Vec::new(),
            console: Vec::new(),
        }
    }
}
