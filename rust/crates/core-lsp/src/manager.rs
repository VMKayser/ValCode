//! Gestor LRU multi-servidor LSP con ahorro de RAM y batería (RAM & Battery Governor).

use std::collections::HashMap;
use std::path::Path;
use std::sync::{Arc, Mutex as StdMutex};
use std::time::{Duration, Instant};

use core_languages::LanguageDefinition;
use core_protocol::{ProcessSpawnSpec, RuntimeBackend};
use tokio::sync::Mutex;

use crate::client::{LspClient, SharedDiagnosticsMap};
use crate::types::{LspDiagnostic, LspError, LspServerStatus};

struct ManagedServer {
    language_id: String,
    command: String,
    root_path: String,
    client: Arc<LspClient>,
    last_used: Instant,
}

pub struct LspManager {
    max_active_servers: usize,
    servers: Mutex<HashMap<(String, String), ManagedServer>>,
    shared_diagnostics: SharedDiagnosticsMap,
}

impl Default for LspManager {
    fn default() -> Self {
        Self::new(2)
    }
}

impl LspManager {
    pub fn new(max_active_servers: usize) -> Self {
        Self {
            max_active_servers: max_active_servers.max(1),
            servers: Mutex::new(HashMap::new()),
            shared_diagnostics: Arc::new(StdMutex::new(HashMap::new())),
        }
    }

    pub async fn ensure_server(
        &self,
        backend: &dyn RuntimeBackend,
        lang: &LanguageDefinition,
        file_path: Option<&str>,
        workspace_root: &str,
    ) -> Result<Arc<LspClient>, LspError> {
        let lsp_cfg = lang
            .lsp
            .as_ref()
            .ok_or_else(|| LspError::UnsupportedLanguage(lang.id.clone()))?;

        let root_path = resolve_project_root(file_path, &lsp_cfg.root_markers, workspace_root);
        let key = (lang.id.clone(), root_path.clone());

        {
            let mut map = self.servers.lock().await;
            if let Some(entry) = map.get_mut(&key) {
                if entry.client.is_alive() {
                    entry.last_used = Instant::now();
                    return Ok(Arc::clone(&entry.client));
                }
                map.remove(&key);
            }

            // Expulsar servidor LRU si excedemos el límite de RAM configurado.
            while map.len() >= self.max_active_servers {
                let oldest_key = map
                    .iter()
                    .min_by_key(|(_, v)| v.last_used)
                    .map(|(k, _)| k.clone());
                if let Some(k) = oldest_key {
                    if let Some(evicted) = map.remove(&k) {
                        tokio::spawn(async move {
                            evicted.client.shutdown().await;
                        });
                    }
                } else {
                    break;
                }
            }
        }

        let spec = ProcessSpawnSpec {
            cmd: lsp_cfg.command.clone(),
            args: lsp_cfg.args.clone(),
            cwd: root_path.clone(),
            env: Default::default(),
        };
        let channel = backend
            .spawn_lsp(spec)
            .await
            .map_err(|e| LspError::Backend(e.to_string()))?;

        let client = LspClient::start(channel, &root_path, Arc::clone(&self.shared_diagnostics)).await?;

        let mut map = self.servers.lock().await;
        map.insert(
            key,
            ManagedServer {
                language_id: lang.id.clone(),
                command: lsp_cfg.command.clone(),
                root_path,
                client: Arc::clone(&client),
                last_used: Instant::now(),
            },
        );
        Ok(client)
    }

    pub async fn existing_server(
        &self,
        language_id: &str,
        file_path: &str,
        workspace_root: &str,
        root_markers: &[String],
    ) -> Option<Arc<LspClient>> {
        let root_path = resolve_project_root(Some(file_path), root_markers, workspace_root);
        let key = (language_id.to_string(), root_path);
        let mut map = self.servers.lock().await;
        if let Some(entry) = map.get_mut(&key) {
            if entry.client.is_alive() {
                entry.last_used = Instant::now();
                return Some(Arc::clone(&entry.client));
            }
            map.remove(&key);
        }
        // Respaldo: buscar servidor vivo del mismo language_id cuya raíz contenga al archivo.
        for ((lid, root), entry) in map.iter_mut() {
            if lid == language_id && entry.client.is_alive() && file_path.starts_with(root.as_str()) {
                entry.last_used = Instant::now();
                return Some(Arc::clone(&entry.client));
            }
        }
        None
    }

    pub async fn evict_idle(&self, max_idle: Duration) {
        let now = Instant::now();
        let to_shutdown: Vec<ManagedServer> = {
            let mut map = self.servers.lock().await;
            let keys: Vec<(String, String)> = map
                .iter()
                .filter(|(_, v)| !v.client.is_alive() || now.duration_since(v.last_used) >= max_idle)
                .map(|(k, _)| k.clone())
                .collect();
            keys.into_iter().filter_map(|k| map.remove(&k)).collect()
        };
        for srv in to_shutdown {
            srv.client.shutdown().await;
        }
    }

    pub async fn shutdown_all(&self) {
        let drained: Vec<ManagedServer> = {
            let mut map = self.servers.lock().await;
            map.drain().map(|(_, v)| v).collect()
        };
        for srv in drained {
            srv.client.shutdown().await;
        }
    }

    pub async fn active_servers(&self) -> Vec<LspServerStatus> {
        let map = self.servers.lock().await;
        let diags_guard = self.shared_diagnostics.lock().ok();
        map.values()
            .map(|srv| {
                let diag_count = diags_guard
                    .as_ref()
                    .map(|d| {
                        d.iter()
                            .filter(|(p, _)| p.starts_with(srv.root_path.as_str()))
                            .map(|(_, v)| v.len() as u32)
                            .sum()
                    })
                    .unwrap_or(0);
                LspServerStatus {
                    language_id: srv.language_id.clone(),
                    command: srv.command.clone(),
                    root_path: srv.root_path.clone(),
                    running: srv.client.is_alive(),
                    diagnostic_count: diag_count,
                }
            })
            .collect()
    }

    pub fn diagnostics_for_path(&self, path: &str) -> Vec<LspDiagnostic> {
        self.shared_diagnostics
            .lock()
            .ok()
            .and_then(|m| m.get(path).cloned())
            .unwrap_or_default()
    }

    pub fn all_diagnostics(&self) -> Vec<LspDiagnostic> {
        let Ok(map) = self.shared_diagnostics.lock() else {
            return Vec::new();
        };
        let mut all: Vec<LspDiagnostic> = map.values().flat_map(|v| v.iter().cloned()).collect();
        all.sort_by(|a, b| {
            a.severity
                .cmp(&b.severity)
                .then_with(|| a.path.cmp(&b.path))
                .then_with(|| a.line.cmp(&b.line))
        });
        all
    }
}

pub fn resolve_project_root(
    file_path: Option<&str>,
    markers: &[String],
    workspace_root: &str,
) -> String {
    if let Some(fp) = file_path {
        let mut cursor = Path::new(fp).parent();
        while let Some(dir) = cursor {
            if markers.iter().any(|m| dir.join(m).exists()) {
                return dir.to_string_lossy().into_owned();
            }
            if dir.to_string_lossy() == workspace_root {
                break;
            }
            cursor = dir.parent();
        }
    }
    workspace_root.to_string()
}
