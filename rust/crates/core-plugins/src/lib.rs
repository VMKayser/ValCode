//! Motor de plugins WebAssembly aislado (`wasmi`, 100% compatible con W^X).

pub mod builtins;
pub mod sandbox;

use core_l10n::{t, t_later};
use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use thiserror::Error;

use builtins::{CASE_TRANSFORM_WAT, TRIM_WHITESPACE_WAT};
use sandbox::{execute_wasm_bytes, validate_wasm_module, DEFAULT_PLUGIN_FUEL};

#[derive(Debug, Error)]
pub enum PluginError {
    #[error("{}", t!("Error de I/O en plugin WASM: {0}", .0))]
    Io(String),
    #[error("{}", t!("Manifiesto/módulo WASM inválido: {0}", .0))]
    InvalidManifest(String),
    #[error("{}", t!("Error compilando WASM: {0}", .0))]
    Compile(String),
    #[error("{}", t!("Plugin WASM excedió el límite de CPU (fuel agotado)"))]
    FuelExhausted,
    #[error("{}", t!("Plugin WASM excedió el límite de 4 MiB de memoria"))]
    MemoryLimitExceeded,
    #[error("{}", t!("Error en ejecución WASM: {0}", .0))]
    Runtime(String),
    #[error("{}", t!("Plugin WASM no encontrado: {0}", .0))]
    NotFound(String),
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub struct WasmPluginCommand {
    pub id: String,
    pub title: String,
    #[serde(default)]
    pub languages: Vec<String>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WasmPluginInfo {
    pub id: String,
    pub name: String,
    pub version: String,
    pub description: String,
    pub is_builtin: bool,
    pub commands: Vec<WasmPluginCommand>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct WasmExecOutcome {
    pub output_text: String,
    pub replaced_document: bool,
    pub fuel_consumed: u64,
    pub message: String,
}

#[derive(Serialize, Deserialize)]
struct PluginManifestFile {
    id: String,
    name: String,
    version: String,
    #[serde(default)]
    description: String,
    entry: String,
    #[serde(default)]
    commands: Vec<WasmPluginCommand>,
}

struct RegisteredPlugin {
    info: WasmPluginInfo,
    bytes: Vec<u8>,
}

pub struct PluginRegistry {
    plugins: BTreeMap<String, RegisteredPlugin>,
}

impl Default for PluginRegistry {
    fn default() -> Self {
        Self::new_with_builtins()
    }
}

impl PluginRegistry {
    pub fn new_with_builtins() -> Self {
        let mut reg = Self {
            plugins: BTreeMap::new(),
        };
        reg.register_builtins();
        reg
    }

    fn register_builtins(&mut self) {
        let trim_info = WasmPluginInfo {
            id: "valcode.builtin.whitespace".to_owned(),
            name: "Trim Whitespace (WASM)".to_owned(),
            version: "1.0.0".to_owned(),
            description: t_later!("Elimina espacios y tabs al final de cada línea dentro del sandbox WASM.").to_owned(),
            is_builtin: true,
            commands: vec![WasmPluginCommand {
                id: "trim-trailing-whitespace".to_owned(),
                title: t_later!("WASM: Limpiar espacios finales").to_owned(),
                languages: Vec::new(),
            }],
        };
        self.plugins.insert(
            trim_info.id.clone(),
            RegisteredPlugin {
                info: trim_info,
                bytes: TRIM_WHITESPACE_WAT.as_bytes().to_vec(),
            },
        );

        let case_info = WasmPluginInfo {
            id: "valcode.builtin.case".to_owned(),
            name: "Text Case Tools (WASM)".to_owned(),
            version: "1.0.0".to_owned(),
            description: t_later!("Convierte texto o selección a MAYÚSCULAS o minúsculas en sandbox WASM.").to_owned(),
            is_builtin: true,
            commands: vec![
                WasmPluginCommand {
                    id: "uppercase-text".to_owned(),
                    title: t_later!("WASM: Convertir a MAYÚSCULAS").to_owned(),
                    languages: Vec::new(),
                },
                WasmPluginCommand {
                    id: "lowercase-text".to_owned(),
                    title: t_later!("WASM: Convertir a minúsculas").to_owned(),
                    languages: Vec::new(),
                },
            ],
        };
        self.plugins.insert(
            case_info.id.clone(),
            RegisteredPlugin {
                info: case_info,
                bytes: CASE_TRANSFORM_WAT.as_bytes().to_vec(),
            },
        );
    }

    pub fn reload_from_dir(&mut self, storage_dir: &Path) -> Vec<WasmPluginInfo> {
        self.plugins.retain(|_, p| p.info.is_builtin);
        if let Ok(rd) = fs::read_dir(storage_dir) {
            for entry in rd.flatten() {
                let dir = entry.path();
                if !dir.is_dir() {
                    continue;
                }
                let manifest_path = dir.join("plugin.json");
                let Ok(raw_manifest) = fs::read(&manifest_path) else {
                    continue;
                };
                let Ok(manifest) = serde_json::from_slice::<PluginManifestFile>(&raw_manifest) else {
                    continue;
                };
                if !is_safe_plugin_id(&manifest.id) {
                    continue;
                }
                let Some(entry_path) = resolve_entry_under_dir(&dir, &manifest.entry) else {
                    continue;
                };
                let Ok(bytes) = fs::read(&entry_path) else {
                    continue;
                };
                if validate_wasm_module(&bytes).is_err() {
                    continue;
                }
                let info = WasmPluginInfo {
                    id: manifest.id.clone(),
                    name: manifest.name,
                    version: manifest.version,
                    description: manifest.description,
                    is_builtin: false,
                    commands: manifest.commands,
                };
                self.plugins
                    .insert(manifest.id, RegisteredPlugin { info, bytes });
            }
        }
        self.list_plugins()
    }

    pub fn list_plugins(&self) -> Vec<WasmPluginInfo> {
        let mut out: Vec<WasmPluginInfo> = self.plugins.values().map(|p| p.info.clone()).collect();
        out.sort_by(|a, b| {
            b.is_builtin
                .cmp(&a.is_builtin)
                .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
        });
        out
    }

    pub fn install_wasm_file(
        &mut self,
        wasm_path: &Path,
        storage_dir: &Path,
        display_name: &str,
    ) -> Result<WasmPluginInfo, PluginError> {
        let bytes = fs::read(wasm_path).map_err(|e| PluginError::Io(e.to_string()))?;
        validate_wasm_module(&bytes)?;

        let stem = wasm_path
            .file_stem()
            .and_then(|s| s.to_str())
            .filter(|s| !s.is_empty())
            .unwrap_or("plugin");
        let slug: String = stem
            .chars()
            .map(|c| if c.is_ascii_alphanumeric() { c.to_ascii_lowercase() } else { '_' })
            .collect();
        let plugin_id = format!("local.{slug}");
        if !is_safe_plugin_id(&plugin_id) {
            return Err(PluginError::InvalidManifest(t!("Nombre de plugin inválido").into()));
        }

        let ext = wasm_path
            .extension()
            .and_then(|e| e.to_str())
            .filter(|e| e.eq_ignore_ascii_case("wat") || e.eq_ignore_ascii_case("wasm"))
            .unwrap_or("wasm")
            .to_ascii_lowercase();
        let entry_name = format!("module.{ext}");

        let plugin_dir = storage_dir.join(&plugin_id);
        fs::create_dir_all(&plugin_dir).map_err(|e| PluginError::Io(e.to_string()))?;
        fs::write(plugin_dir.join(&entry_name), &bytes).map_err(|e| PluginError::Io(e.to_string()))?;

        let name = if display_name.trim().is_empty() {
            stem.to_owned()
        } else {
            display_name.trim().to_owned()
        };
        let manifest = PluginManifestFile {
            id: plugin_id.clone(),
            name: name.clone(),
            version: "1.0.0".to_owned(),
            description: t_later!("Plugin WASM local en sandbox (máx. 4 MiB RAM, sin acceso a disco/red).").to_owned(),
            entry: entry_name,
            commands: vec![WasmPluginCommand {
                id: "run".to_owned(),
                title: format!("WASM: Ejecutar {name}"),
                languages: Vec::new(),
            }],
        };
        let manifest_json = serde_json::to_vec_pretty(&manifest)
            .map_err(|e| PluginError::InvalidManifest(e.to_string()))?;
        fs::write(plugin_dir.join("plugin.json"), manifest_json)
            .map_err(|e| PluginError::Io(e.to_string()))?;

        let info = WasmPluginInfo {
            id: plugin_id.clone(),
            name: manifest.name,
            version: manifest.version,
            description: manifest.description,
            is_builtin: false,
            commands: manifest.commands,
        };
        self.plugins.insert(
            plugin_id,
            RegisteredPlugin {
                info: info.clone(),
                bytes,
            },
        );
        Ok(info)
    }

    pub fn uninstall_plugin(
        &mut self,
        storage_dir: &Path,
        plugin_id: &str,
    ) -> Result<Vec<WasmPluginInfo>, PluginError> {
        if let Some(existing) = self.plugins.get(plugin_id) {
            if existing.info.is_builtin {
                return Err(PluginError::InvalidManifest(
                    t!("Los plugins integrados no se pueden desinstalar").into(),
                ));
            }
        }
        if !is_safe_plugin_id(plugin_id) {
            return Err(PluginError::InvalidManifest(t!("ID de plugin inválido").into()));
        }
        let target = storage_dir.join(plugin_id);
        if target.is_dir() {
            fs::remove_dir_all(&target).map_err(|e| PluginError::Io(e.to_string()))?;
        }
        Ok(self.reload_from_dir(storage_dir))
    }

    pub fn execute(
        &self,
        plugin_id: &str,
        command_id: &str,
        input_text: &str,
    ) -> Result<WasmExecOutcome, PluginError> {
        let plugin = self
            .plugins
            .get(plugin_id)
            .ok_or_else(|| PluginError::NotFound(plugin_id.to_owned()))?;
        let out = execute_wasm_bytes(&plugin.bytes, command_id, input_text, DEFAULT_PLUGIN_FUEL)?;
        let changed = out.output_text != input_text;
        let msg = if changed {
            t!("{0} ejecutado ({1} fuel)", plugin.info.name, out.fuel_consumed)
        } else {
            t!("{0} sin cambios ({1} fuel)", plugin.info.name, out.fuel_consumed)
        };
        Ok(WasmExecOutcome {
            output_text: out.output_text,
            replaced_document: changed,
            fuel_consumed: out.fuel_consumed,
            message: msg,
        })
    }
}

fn is_safe_plugin_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 80
        && !id.contains("..")
        && id
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-')
}

fn resolve_entry_under_dir(dir: &Path, entry: &str) -> Option<PathBuf> {
    if entry.contains('/') || entry.contains('\\') || entry.contains("..") {
        return None;
    }
    let p = dir.join(entry);
    if p.is_file() {
        Some(p)
    } else {
        None
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    #[test]
    fn builtin_wasm_plugins_transform_text_and_consume_fuel() {
        let reg = PluginRegistry::new_with_builtins();
        let trimmed = reg
            .execute(
                "valcode.builtin.whitespace",
                "trim-trailing-whitespace",
                "let a = 1;   \t\r\nfn ok() {}\t  \nfinal  ",
            )
            .unwrap();
        assert_eq!(trimmed.output_text, "let a = 1;\r\nfn ok() {}\nfinal");
        assert!(trimmed.replaced_document);
        assert!(trimmed.fuel_consumed > 0);

        let upper = reg
            .execute("valcode.builtin.case", "uppercase-text", "Hola Ñandú 42")
            .unwrap();
        assert_eq!(upper.output_text, "HOLA ÑANDú 42");

        let lower = reg
            .execute("valcode.builtin.case", "lowercase-text", "VALCODE IDE")
            .unwrap();
        assert_eq!(lower.output_text, "valcode ide");
    }

    #[test]
    fn sandbox_stops_infinite_loop_with_fuel_exhausted() {
        let evil_wat = br#"(module
            (memory (export "memory") 1 2)
            (func (export "alloc") (param i32) (result i32) (i32.const 1024))
            (func (export "run") (param i32 i32 i32 i32) (result i64)
              (loop $inf (br $inf))
              (i64.const 0)
            )
        )"#;
        let err = execute_wasm_bytes(evil_wat, "run", "test", 5_000)
            .err()
            .expect("infinite loop must trap on fuel exhaustion");
        assert!(matches!(err, PluginError::FuelExhausted));
    }

    #[test]
    fn install_reload_execute_and_uninstall_custom_wat_plugin() {
        let dir = tempdir().unwrap();
        let src_wat = dir.path().join("reverse_ascii.wat");
        let wat_code = r#"(module
            (memory (export "memory") 1 4)
            (global $heap (mut i32) (i32.const 1024))
            (func (export "alloc") (param $len i32) (result i32)
              (local $p i32)
              (local.set $p (global.get $heap))
              (global.set $heap (i32.add (local.get $p) (local.get $len)))
              (local.get $p)
            )
            (func (export "run") (param $c i32) (param $cl i32) (param $ip i32) (param $il i32) (result i64)
              (local $op i32)
              (local $i i32)
              (local.set $op (call 0 (local.get $il)))
              (local.set $i (i32.const 0))
              (block $done
                (loop $rev
                  (br_if $done (i32.ge_u (local.get $i) (local.get $il)))
                  (i32.store8
                    (i32.add (local.get $op) (local.get $i))
                    (i32.load8_u (i32.add (local.get $ip) (i32.sub (i32.sub (local.get $il) (i32.const 1)) (local.get $i)))))
                  (local.set $i (i32.add (local.get $i) (i32.const 1)))
                  (br $rev)
                )
              )
              (i64.or (i64.shl (i64.extend_i32_u (local.get $op)) (i64.const 32)) (i64.extend_i32_u (local.get $il)))
            )
        )"#;
        fs::write(&src_wat, wat_code).unwrap();

        let store_dir = dir.path().join("plugins");
        let mut reg = PluginRegistry::new_with_builtins();
        let installed = reg
            .install_wasm_file(&src_wat, &store_dir, "Reverse ASCII")
            .unwrap();
        assert_eq!(installed.id, "local.reverse_ascii");

        let mut fresh = PluginRegistry::new_with_builtins();
        let loaded = fresh.reload_from_dir(&store_dir);
        assert!(loaded.iter().any(|p| p.id == "local.reverse_ascii"));

        let res = fresh.execute("local.reverse_ascii", "run", "abcde").unwrap();
        assert_eq!(res.output_text, "edcba");

        let remaining = fresh
            .uninstall_plugin(&store_dir, "local.reverse_ascii")
            .unwrap();
        assert!(!remaining.iter().any(|p| p.id == "local.reverse_ascii"));
    }
}
