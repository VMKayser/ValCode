//! Cliente Debug Adapter Protocol (DAP) asíncrono para ValCode.

pub mod client;
pub mod transport;
pub mod types;

pub use client::DapClient;
pub use types::{
    DapBreakpoint, DapConsoleLine, DapError, DapScope, DapSessionState, DapSnapshot,
    DapStackFrame, DapVariable,
};

#[cfg(test)]
mod tests {
    use super::*;
    use crate::transport::{encode_dap_message, DapFramingBuffer};
    use core_protocol::{BackendError, ByteDuplexChannel};
    use serde_json::{json, Value};
    use tokio::sync::{mpsc, Mutex};

    struct MockDuplexChannel {
        to_server: mpsc::Sender<Vec<u8>>,
        from_server: Mutex<mpsc::Receiver<Vec<u8>>>,
    }

    #[async_trait::async_trait]
    impl ByteDuplexChannel for MockDuplexChannel {
        fn channel_id(&self) -> u32 {
            42
        }

        async fn send(&self, data: Vec<u8>) -> Result<(), BackendError> {
            self.to_server
                .send(data)
                .await
                .map_err(|e| BackendError::Other(e.to_string()))
        }

        async fn recv(&self) -> Option<Vec<u8>> {
            self.from_server.lock().await.recv().await
        }

        async fn close(&self) -> Result<(), BackendError> {
            Ok(())
        }
    }

    async fn send_dap(tx: &mpsc::Sender<Vec<u8>>, v: Value) {
        let _ = tx.send(encode_dap_message(&v).unwrap()).await;
    }

    #[tokio::test]
    async fn mock_dap_end_to_end_session_breakpoints_vars_and_eval() {
        let (c2s_tx, mut c2s_rx) = mpsc::channel::<Vec<u8>>(32);
        let (s2c_tx, s2c_rx) = mpsc::channel::<Vec<u8>>(32);

        tokio::spawn(async move {
            let mut framer = DapFramingBuffer::default();
            let mut seq_out = 1u64;
            let mut launch_seq: Option<u64> = None;
            while let Some(chunk) = c2s_rx.recv().await {
                framer.push_bytes(&chunk);
                while let Ok(Some(req)) = framer.next_message() {
                    let req_seq = req["seq"].as_u64().unwrap_or(0);
                    let cmd = req["command"].as_str().unwrap_or("");
                    match cmd {
                        "initialize" => {
                            seq_out += 1;
                            send_dap(
                                &s2c_tx,
                                json!({
                                    "seq": seq_out,
                                    "type": "response",
                                    "request_seq": req_seq,
                                    "success": true,
                                    "command": "initialize",
                                    "body": { "supportsConfigurationDoneRequest": true }
                                }),
                            )
                            .await;
                        }
                        "launch" => {
                            launch_seq = Some(req_seq);
                            seq_out += 1;
                            send_dap(
                                &s2c_tx,
                                json!({ "seq": seq_out, "type": "event", "event": "initialized" }),
                            )
                            .await;
                        }
                        "setBreakpoints" => {
                            seq_out += 1;
                            send_dap(
                                &s2c_tx,
                                json!({
                                    "seq": seq_out,
                                    "type": "response",
                                    "request_seq": req_seq,
                                    "success": true,
                                    "command": "setBreakpoints",
                                    "body": { "breakpoints": [{ "verified": true, "line": 4 }] }
                                }),
                            )
                            .await;
                        }
                        "configurationDone" => {
                            seq_out += 1;
                            send_dap(
                                &s2c_tx,
                                json!({
                                    "seq": seq_out,
                                    "type": "response",
                                    "request_seq": req_seq,
                                    "success": true,
                                    "command": "configurationDone"
                                }),
                            )
                            .await;
                            if let Some(lseq) = launch_seq.take() {
                                seq_out += 1;
                                send_dap(
                                    &s2c_tx,
                                    json!({
                                        "seq": seq_out,
                                        "type": "response",
                                        "request_seq": lseq,
                                        "success": true,
                                        "command": "launch"
                                    }),
                                )
                                .await;
                            }
                            seq_out += 1;
                            send_dap(
                                &s2c_tx,
                                json!({
                                    "seq": seq_out,
                                    "type": "event",
                                    "event": "output",
                                    "body": { "category": "stdout", "output": "Hola DAP\n" }
                                }),
                            )
                            .await;
                            seq_out += 1;
                            send_dap(
                                &s2c_tx,
                                json!({
                                    "seq": seq_out,
                                    "type": "event",
                                    "event": "stopped",
                                    "body": { "reason": "breakpoint", "threadId": 1 }
                                }),
                            )
                            .await;
                        }
                        "stackTrace" => {
                            seq_out += 1;
                            send_dap(
                                &s2c_tx,
                                json!({
                                    "seq": seq_out,
                                    "type": "response",
                                    "request_seq": req_seq,
                                    "success": true,
                                    "command": "stackTrace",
                                    "body": {
                                        "stackFrames": [{
                                            "id": 100,
                                            "name": "main",
                                            "source": { "path": "/tmp/app.py" },
                                            "line": 4,
                                            "column": 1
                                        }]
                                    }
                                }),
                            )
                            .await;
                        }
                        "scopes" => {
                            seq_out += 1;
                            send_dap(
                                &s2c_tx,
                                json!({
                                    "seq": seq_out,
                                    "type": "response",
                                    "request_seq": req_seq,
                                    "success": true,
                                    "command": "scopes",
                                    "body": { "scopes": [{ "name": "Locals", "variablesReference": 7 }] }
                                }),
                            )
                            .await;
                        }
                        "variables" => {
                            seq_out += 1;
                            send_dap(
                                &s2c_tx,
                                json!({
                                    "seq": seq_out,
                                    "type": "response",
                                    "request_seq": req_seq,
                                    "success": true,
                                    "command": "variables",
                                    "body": { "variables": [{ "name": "x", "value": "42", "type": "int" }] }
                                }),
                            )
                            .await;
                        }
                        "evaluate" => {
                            seq_out += 1;
                            send_dap(
                                &s2c_tx,
                                json!({
                                    "seq": seq_out,
                                    "type": "response",
                                    "request_seq": req_seq,
                                    "success": true,
                                    "command": "evaluate",
                                    "body": { "result": "84" }
                                }),
                            )
                            .await;
                        }
                        "continue" | "disconnect" => {
                            seq_out += 1;
                            send_dap(
                                &s2c_tx,
                                json!({
                                    "seq": seq_out,
                                    "type": "response",
                                    "request_seq": req_seq,
                                    "success": true,
                                    "command": cmd
                                }),
                            )
                            .await;
                        }
                        _ => {}
                    }
                }
            }
        });

        let channel = Box::new(MockDuplexChannel {
            to_server: c2s_tx,
            from_server: Mutex::new(s2c_rx),
        });
        let client = DapClient::start_launch(
            channel,
            "python",
            "python",
            "/tmp/app.py",
            "/tmp",
            Vec::new(),
            vec![("/tmp/app.py".to_owned(), vec![4])],
        )
        .await
        .expect("DAP session must launch");

        // Wait briefly for stopped -> stackTrace -> variables refresh
        let mut snap = client.snapshot();
        for _ in 0..30 {
            if !snap.variables.is_empty() {
                break;
            }
            tokio::time::sleep(std::time::Duration::from_millis(15)).await;
            snap = client.snapshot();
        }
        assert_eq!(snap.state, DapSessionState::Stopped);
        assert_eq!(snap.active_line_1based, Some(4));
        assert_eq!(snap.frames.len(), 1);
        assert_eq!(snap.variables[0].name, "x");
        assert_eq!(snap.variables[0].value, "42");
        assert!(snap.console.iter().any(|l| l.text.contains("Hola DAP")));

        let eval = client.evaluate("x * 2").await.unwrap();
        assert_eq!(eval, "84");

        let cont = client.continue_exec().await.unwrap();
        assert_eq!(cont.state, DapSessionState::Running);

        let disc = client.disconnect().await;
        assert_eq!(disc.state, DapSessionState::Terminated);
    }
}
