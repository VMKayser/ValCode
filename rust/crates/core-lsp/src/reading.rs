//! Si el servidor aún está leyendo el proyecto. Mientras lo hace contesta con lo que lleva leído, y
//! cambiar un nombre entonces dejaría archivos sin cambiar.

use std::collections::HashMap;
use std::time::Duration;

use serde_json::Value;
use tokio::sync::watch;
use tokio::time::{timeout, Instant};

use crate::types::LspError;

/// Lo que se espera a que termine antes de decir que aún no se puede.
const WAIT: Duration = Duration::from_secs(8);
/// Quien lleva tanto sin decir nada se olvidó de avisar de que terminó.
const FORGOTTEN: Duration = Duration::from_secs(60);

pub(crate) struct ProjectReading {
    /// Lo que tiene a medias y cuándo habló de ello por última vez.
    tasks: watch::Sender<HashMap<String, Instant>>,
}

impl Default for ProjectReading {
    fn default() -> Self {
        Self { tasks: watch::Sender::new(HashMap::new()) }
    }
}

impl ProjectReading {
    /// Un aviso `$/progress`.
    pub(crate) fn on_progress(&self, params: &Value) {
        let token = params["token"].to_string();
        // Compilar para buscar errores tarda, pero no cambia lo que sabe del código.
        if token.contains("flycheck") {
            return;
        }
        match params["value"]["kind"].as_str() {
            Some("begin" | "report") => self.tasks.send_modify(|tasks| {
                tasks.insert(token, Instant::now());
            }),
            Some("end") => self.tasks.send_modify(|tasks| {
                tasks.remove(&token);
            }),
            _ => {}
        }
    }

    pub(crate) async fn finished(&self) -> Result<(), LspError> {
        let mut tasks = self.tasks.subscribe();
        let is_done = |tasks: &HashMap<String, Instant>| tasks.values().all(|last| last.elapsed() > FORGOTTEN);
        let outcome = timeout(WAIT, tasks.wait_for(is_done)).await;
        outcome.map(|_| ()).map_err(|_| LspError::StillReading)
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    fn progress(reading: &ProjectReading, token: Value, kind: &str) {
        reading.on_progress(&json!({ "token": token, "value": { "kind": kind } }));
    }

    #[tokio::test(start_paused = true)]
    async fn waits_until_everything_is_read() {
        let reading = ProjectReading::default();
        assert!(reading.finished().await.is_ok());

        progress(&reading, json!("indexing"), "begin");
        progress(&reading, json!(7), "begin");
        assert!(matches!(reading.finished().await, Err(LspError::StillReading)));
        progress(&reading, json!("indexing"), "end");
        let (outcome, ()) = tokio::join!(reading.finished(), async {
            tokio::time::sleep(Duration::from_secs(2)).await;
            progress(&reading, json!(7), "end");
        });
        assert!(outcome.is_ok());
    }

    #[tokio::test(start_paused = true)]
    async fn checking_and_forgotten_tasks_do_not_block() {
        let reading = ProjectReading::default();
        progress(&reading, json!("rust-analyzer/flycheck/0"), "begin");
        assert!(reading.finished().await.is_ok());
        progress(&reading, json!("indexing"), "begin");
        tokio::time::advance(FORGOTTEN + Duration::from_secs(1)).await;
        assert!(reading.finished().await.is_ok());
    }
}
