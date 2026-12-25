//! Gestor LRU multi-servidor LSP con ahorro de RAM y batería (RAM & Battery Governor).

use std::collections::HashMap;
use std::path::Path;
use std::sync::{Arc, Mutex as StdMutex};
use std::time::{Duration, Instant};

use core_languages::LanguageDefinition;
use core_protocol::{ProcessSpawnSpec, RuntimeBackend};
use tokio::sync::Mutex;

use crate::client::{Diagnostics, Finder, LspClient, ServerSettings};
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
    /// Por orden que los arranca y carpeta: `clangd` sirve a la vez para C y para C++.
    servers: Mutex<HashMap<(String, String), ManagedServer>>,
    diagnostics: Arc<Diagnostics>,
    settings: Arc<StdMutex<ServerSettings>>,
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
            diagnostics: Arc::default(),
            settings: Arc::default(),
        }
    }

    /// Los ajustes para los servidores, de ahora en adelante. Si devuelve que cambiaron, falta
    /// contárselo a los que ya andan con [`Self::announce_settings`].
    pub fn set_settings(&self, new: ServerSettings) -> bool {
        let mut settings = self.settings.lock().unwrap_or_else(|p| p.into_inner());
        let is_news = settings.all != new.all && (settings.is_custom || new.is_custom);
        *settings = new;
        is_news
    }

    pub fn settings(&self) -> serde_json::Value {
        self.settings.lock().unwrap_or_else(|p| p.into_inner()).all.clone()
    }

    pub async fn announce_settings(&self) {
        let clients: Vec<_> = self.servers.lock().await.values().map(|server| Arc::clone(&server.client)).collect();
        let all = self.settings();
        for client in clients {
            let _ = client.settings_changed(all.clone()).await;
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
        let key = (lsp_cfg.command.clone(), root_path.clone());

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

        let client = LspClient::start(channel, &root_path, Arc::clone(&self.diagnostics), Arc::clone(&self.settings)).await?;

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

    /// Avisa de que un documento se cerró al servidor que lo tenga.
    pub async fn close_document(&self, path: &str) {
        let servers = self.servers.lock().await;
        let clients: Vec<_> = servers.values().map(|server| &server.client).filter(|client| client.has_open(path)).cloned().collect();
        drop(servers);
        for client in clients {
            let _ = client.did_close(path).await;
        }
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
        map.values()
            .map(|srv| {
                let is_inside = |path: &str| path.starts_with(srv.root_path.as_str());
                let diag_count = self.diagnostics.read(Finder::Server, |all| all.iter().filter(|(path, _)| is_inside(path)).map(|(_, found)| found.len() as u32).sum());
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

    pub fn diagnostics(&self) -> Arc<Diagnostics> {
        Arc::clone(&self.diagnostics)
    }

    pub fn diagnostics_for_path(&self, path: &str) -> Vec<LspDiagnostic> {
        self.diagnostics.for_path(path)
    }

    pub fn all_diagnostics(&self) -> Vec<LspDiagnostic> {
        let mut all = self.diagnostics.all();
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
