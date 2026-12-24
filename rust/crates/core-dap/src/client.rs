//! Cliente DAP asíncrono sobre `ByteDuplexChannel`.

use core_l10n::t;
use std::collections::{HashMap, VecDeque};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex as StdMutex};
use std::time::Duration;

use core_protocol::ByteDuplexChannel;
use serde_json::{json, Value};
use tokio::sync::{mpsc, oneshot};
use tokio::time::timeout;

use crate::transport::{encode_dap_message, DapFramingBuffer};
use crate::types::{
    DapConsoleLine, DapError, DapScope, DapSessionState, DapSnapshot, DapStackFrame, DapVariable,
};

const REQUEST_TIMEOUT: Duration = Duration::from_secs(12);
const INITIALIZE_TIMEOUT: Duration = Duration::from_secs(15);
const INITIALIZED_EVENT_TIMEOUT: Duration = Duration::from_secs(4);
const MAX_CONSOLE_LINES: usize = 400;

type PendingMap = StdMutex<HashMap<u64, oneshot::Sender<Result<Value, DapError>>>>;

struct SessionInner {
    state: DapSessionState,
    language_id: String,
    program: String,
    active_thread_id: i64,
    active_path: Option<String>,
    active_line_1based: Option<u32>,
    stop_reason: Option<String>,
    frames: Vec<DapStackFrame>,
    selected_frame_id: Option<i64>,
    variables: Vec<DapVariable>,
    console: VecDeque<DapConsoleLine>,
}

struct DapTransport {
    outbound_tx: mpsc::Sender<Vec<u8>>,
    next_seq: AtomicU64,
    alive: Arc<AtomicBool>,
    pending: PendingMap,
    inner: StdMutex<SessionInner>,
}

impl DapTransport {
    fn enqueue_request(
        &self,
        command: &str,
        arguments: Value,
    ) -> Result<oneshot::Receiver<Result<Value, DapError>>, DapError> {
        if !self.alive.load(Ordering::Acquire) {
            return Err(DapError::ChannelClosed);
        }
        let seq = self.next_seq.fetch_add(1, Ordering::Relaxed);
        let payload = json!({
            "seq": seq,
            "type": "request",
            "command": command,
            "arguments": arguments,
        });
        let encoded = encode_dap_message(&payload)?;
        let (tx, rx) = oneshot::channel();
        {
            let mut map = self.pending.lock().unwrap_or_else(|p| p.into_inner());
            map.insert(seq, tx);
        }
        if self.outbound_tx.try_send(encoded).is_err() {
            let mut map = self.pending.lock().unwrap_or_else(|p| p.into_inner());
            map.remove(&seq);
            return Err(DapError::ChannelClosed);
        }
        Ok(rx)
    }

    async fn send_request(&self, command: &str, arguments: Value) -> Result<Value, DapError> {
        self.send_request_with_timeout(command, arguments, REQUEST_TIMEOUT)
            .await
    }

    async fn send_request_with_timeout(
        &self,
        command: &str,
        arguments: Value,
        dur: Duration,
    ) -> Result<Value, DapError> {
        let rx = self.enqueue_request(command, arguments)?;
        match timeout(dur, rx).await {
            Ok(Ok(res)) => res,
            Ok(Err(_)) => Err(DapError::ChannelClosed),
            Err(_) => Err(DapError::Timeout(t!("sin respuesta del adaptador DAP"))),
        }
    }

    fn push_console(&self, category: String, text: String) {
        let trimmed = text.trim_end_matches('\r');
        if trimmed.is_empty() {
            return;
        }
        let mut inner = self.inner.lock().unwrap_or_else(|p| p.into_inner());
        for line in trimmed.split('\n') {
            if line.is_empty() && !trimmed.is_empty() {
                continue;
            }
            if inner.console.len() >= MAX_CONSOLE_LINES {
                inner.console.pop_front();
            }
            inner.console.push_back(DapConsoleLine {
                category: category.clone(),
                text: line.to_owned(),
            });
        }
    }

    async fn refresh_stopped_context(&self, thread_id: i64) {
        let stack_res = self
            .send_request(
                "stackTrace",
                json!({
                    "threadId": thread_id,
                    "startFrame": 0,
                    "levels": 20,
                }),
            )
            .await;

        let frames = match stack_res {
            Ok(body) => parse_stack_frames(&body),
            Err(_) => Vec::new(),
        };

        let first_frame = frames.first().cloned();
        {
            let mut inner = self.inner.lock().unwrap_or_else(|p| p.into_inner());
            inner.frames = frames;
            inner.selected_frame_id = first_frame.as_ref().map(|f| f.id);
            inner.active_path = first_frame.as_ref().and_then(|f| f.source_path.clone());
            inner.active_line_1based = first_frame.as_ref().map(|f| f.line_1based);
            if first_frame.is_none() {
                inner.variables.clear();
            }
        }

        if let Some(frame) = first_frame {
            self.load_variables_for_frame(frame.id).await;
        }
    }

    async fn load_variables_for_frame(&self, frame_id: i64) {
        let Ok(scopes_body) = self
            .send_request("scopes", json!({ "frameId": frame_id }))
            .await
        else {
            return;
        };
        let scopes = parse_scopes(&scopes_body);
        let Some(primary_scope) = scopes
            .iter()
            .find(|s| s.variables_reference > 0)
            .cloned()
        else {
            let mut inner = self.inner.lock().unwrap_or_else(|p| p.into_inner());
            inner.variables.clear();
            return;
        };

        let vars_res = self
            .send_request(
                "variables",
                json!({
                    "variablesReference": primary_scope.variables_reference,
                    "start": 0,
                    "count": 80,
                }),
            )
            .await;
        if let Ok(vars_body) = vars_res {
            let parsed = parse_variables(&vars_body);
            let mut inner = self.inner.lock().unwrap_or_else(|p| p.into_inner());
            inner.variables = parsed;
        }
    }

    fn snapshot(&self) -> DapSnapshot {
        let inner = self.inner.lock().unwrap_or_else(|p| p.into_inner());
        DapSnapshot {
            state: inner.state,
            language_id: inner.language_id.clone(),
            program: inner.program.clone(),
            active_path: inner.active_path.clone(),
            active_line_1based: inner.active_line_1based,
            stop_reason: inner.stop_reason.clone(),
            frames: inner.frames.clone(),
            selected_frame_id: inner.selected_frame_id,
            variables: inner.variables.clone(),
            console: inner.console.iter().cloned().collect(),
        }
    }
}

pub struct DapClient {
    channel: Arc<Box<dyn ByteDuplexChannel>>,
    transport: Arc<DapTransport>,
    reader_task: tokio::task::JoinHandle<()>,
    writer_task: tokio::task::JoinHandle<()>,
}

impl Drop for DapClient {
    fn drop(&mut self) {
        self.transport.alive.store(false, Ordering::Release);
        self.reader_task.abort();
        self.writer_task.abort();
    }
}

impl DapClient {
    pub async fn start_launch(
        channel: Box<dyn ByteDuplexChannel>,
        language_id: &str,
        adapter_id: &str,
        program: &str,
        cwd: &str,
        args: Vec<String>,
        initial_breakpoints: Vec<(String, Vec<u32>)>,
    ) -> Result<Arc<Self>, DapError> {
        let channel = Arc::new(channel);
        let (outbound_tx, mut outbound_rx) = mpsc::channel::<Vec<u8>>(64);
        let alive = Arc::new(AtomicBool::new(true));

        let transport = Arc::new(DapTransport {
            outbound_tx,
            next_seq: AtomicU64::new(1),
            alive: Arc::clone(&alive),
            pending: StdMutex::new(HashMap::new()),
            inner: StdMutex::new(SessionInner {
                state: DapSessionState::Initializing,
                language_id: language_id.to_owned(),
                program: program.to_owned(),
                active_thread_id: 1,
                active_path: None,
                active_line_1based: None,
                stop_reason: None,
                frames: Vec::new(),
                selected_frame_id: None,
                variables: Vec::new(),
                console: VecDeque::new(),
            }),
        });

        let writer_ch = Arc::clone(&channel);
        let writer_alive = Arc::clone(&alive);
        let writer_task = tokio::spawn(async move {
            while let Some(bytes) = outbound_rx.recv().await {
                if writer_ch.send(bytes).await.is_err() {
                    break;
                }
            }
            writer_alive.store(false, Ordering::Release);
        });

        let (init_tx, init_rx) = oneshot::channel::<()>();
        let init_signal = Arc::new(StdMutex::new(Some(init_tx)));

        let reader_ch = Arc::clone(&channel);
        let reader_transport = Arc::clone(&transport);
        let reader_init = Arc::clone(&init_signal);
        let reader_task = tokio::spawn(async move {
            let mut framer = DapFramingBuffer::default();
            while let Some(chunk) = reader_ch.recv().await {
                framer.push_bytes(&chunk);
                while let Ok(Some(msg)) = framer.next_message() {
                    handle_inbound_dap_msg(&msg, &reader_transport, &reader_init);
                }
            }
            reader_transport.alive.store(false, Ordering::Release);
            {
                let mut inner = reader_transport.inner.lock().unwrap_or_else(|p| p.into_inner());
                if inner.state != DapSessionState::Idle {
                    inner.state = DapSessionState::Terminated;
                    inner.active_line_1based = None;
                }
            }
            let mut map = reader_transport.pending.lock().unwrap_or_else(|p| p.into_inner());
            for (_, tx) in map.drain() {
                let _ = tx.send(Err(DapError::ChannelClosed));
            }
        });

        let client = Arc::new(Self {
            channel,
            transport,
            reader_task,
            writer_task,
        });

        client
            .transport
            .send_request_with_timeout(
                "initialize",
                json!({
                    "clientID": "valcode",
                    "clientName": "ValCode",
                    "adapterID": adapter_id,
                    "linesStartAt1": true,
                    "columnsStartAt1": true,
                    "pathFormat": "path",
                    "supportsVariableType": true,
                    "supportsRunInTerminalRequest": false,
                }),
                INITIALIZE_TIMEOUT,
            )
            .await?;

        // DAP spec: send launch before waiting for `initialized`, then apply breakpoints + configurationDone.
        let launch_rx = client.transport.enqueue_request(
            "launch",
            json!({
                "program": program,
                "cwd": cwd,
                "args": args,
                "stopOnEntry": false,
                "console": "internalConsole",
            }),
        )?;

        let _ = timeout(INITIALIZED_EVENT_TIMEOUT, init_rx).await;

        for (bp_path, lines_1based) in initial_breakpoints {
            let _ = client.set_breakpoints(&bp_path, &lines_1based).await;
        }

        let _ = client
            .transport
            .send_request("configurationDone", json!({}))
            .await;

        match timeout(INITIALIZE_TIMEOUT, launch_rx).await {
            Ok(Ok(Ok(_))) => {}
            Ok(Ok(Err(e))) => return Err(e),
            Ok(Err(_)) => return Err(DapError::ChannelClosed),
            Err(_) => return Err(DapError::Timeout(t!("timeout iniciando launch DAP"))),
        }

        {
            let mut inner = client.transport.inner.lock().unwrap_or_else(|p| p.into_inner());
            if inner.state == DapSessionState::Initializing {
                inner.state = DapSessionState::Running;
            }
        }

        Ok(client)
    }

    pub fn is_alive(&self) -> bool {
        self.transport.alive.load(Ordering::Acquire)
    }

    pub fn snapshot(&self) -> DapSnapshot {
        self.transport.snapshot()
    }

    pub async fn set_breakpoints(
        &self,
        path: &str,
        lines_1based: &[u32],
    ) -> Result<(), DapError> {
        let bps: Vec<Value> = lines_1based
            .iter()
            .map(|&line| json!({ "line": line.max(1) }))
            .collect();
        self.transport
            .send_request(
                "setBreakpoints",
                json!({
                    "source": { "path": path },
                    "breakpoints": bps,
                    "sourceModified": false,
                }),
            )
            .await?;
        Ok(())
    }

    pub async fn continue_exec(&self) -> Result<DapSnapshot, DapError> {
        let thread_id = self.active_thread_id();
        self.transport
            .send_request("continue", json!({ "threadId": thread_id }))
            .await?;
        {
            let mut inner = self.transport.inner.lock().unwrap_or_else(|p| p.into_inner());
            if inner.state == DapSessionState::Stopped {
                inner.state = DapSessionState::Running;
                inner.active_line_1based = None;
                inner.stop_reason = None;
                inner.frames.clear();
                inner.selected_frame_id = None;
                inner.variables.clear();
            }
        }
        Ok(self.snapshot())
    }

    pub async fn pause(&self) -> Result<DapSnapshot, DapError> {
        let thread_id = self.active_thread_id();
        self.transport
            .send_request("pause", json!({ "threadId": thread_id }))
            .await?;
        Ok(self.snapshot())
    }

    pub async fn step_over(&self) -> Result<DapSnapshot, DapError> {
        let thread_id = self.active_thread_id();
        self.transport
            .send_request("next", json!({ "threadId": thread_id }))
            .await?;
        Ok(self.snapshot())
    }

    pub async fn step_in(&self) -> Result<DapSnapshot, DapError> {
        let thread_id = self.active_thread_id();
        self.transport
            .send_request("stepIn", json!({ "threadId": thread_id }))
            .await?;
        Ok(self.snapshot())
    }

    pub async fn step_out(&self) -> Result<DapSnapshot, DapError> {
        let thread_id = self.active_thread_id();
        self.transport
            .send_request("stepOut", json!({ "threadId": thread_id }))
            .await?;
        Ok(self.snapshot())
    }

    pub async fn select_frame(&self, frame_id: i64) -> Result<DapSnapshot, DapError> {
        {
            let mut inner = self.transport.inner.lock().unwrap_or_else(|p| p.into_inner());
            if let Some(frame) = inner.frames.iter().find(|f| f.id == frame_id).cloned() {
                inner.selected_frame_id = Some(frame_id);
                inner.active_path = frame.source_path;
                inner.active_line_1based = Some(frame.line_1based);
            }
        }
        self.transport.load_variables_for_frame(frame_id).await;
        Ok(self.snapshot())
    }

    pub async fn evaluate(&self, expression: &str) -> Result<String, DapError> {
        let frame_id = {
            let inner = self.transport.inner.lock().unwrap_or_else(|p| p.into_inner());
            inner.selected_frame_id
        };
        let mut args = json!({
            "expression": expression,
            "context": "repl",
        });
        if let Some(fid) = frame_id {
            args["frameId"] = json!(fid);
        }
        let body = self.transport.send_request("evaluate", args).await?;
        let result = body["result"].as_str().unwrap_or("").to_owned();
        self.transport
            .push_console("repl".to_owned(), format!("> {expression}\n{result}"));
        Ok(result)
    }

    pub async fn disconnect(&self) -> DapSnapshot {
        let _ = timeout(
            Duration::from_secs(2),
            self.transport.send_request(
                "disconnect",
                json!({ "restart": false, "terminateDebuggee": true }),
            ),
        )
        .await;
        self.transport.alive.store(false, Ordering::Release);
        {
            let mut inner = self.transport.inner.lock().unwrap_or_else(|p| p.into_inner());
            inner.state = DapSessionState::Terminated;
            inner.active_line_1based = None;
            inner.stop_reason = Some("disconnected".to_owned());
        }
        let _ = self.channel.close().await;
        self.snapshot()
    }

    fn active_thread_id(&self) -> i64 {
        let inner = self.transport.inner.lock().unwrap_or_else(|p| p.into_inner());
        inner.active_thread_id
    }
}

fn handle_inbound_dap_msg(
    msg: &Value,
    transport: &Arc<DapTransport>,
    init_signal: &Arc<StdMutex<Option<oneshot::Sender<()>>>>,
) {
    match msg["type"].as_str().unwrap_or("") {
        "response" => {
            if let Some(req_seq) = msg["request_seq"].as_u64() {
                let tx = {
                    let mut map = transport.pending.lock().unwrap_or_else(|p| p.into_inner());
                    map.remove(&req_seq)
                };
                if let Some(tx) = tx {
                    let success = msg["success"].as_bool().unwrap_or(false);
                    if success {
                        let _ = tx.send(Ok(msg.get("body").cloned().unwrap_or(Value::Null)));
                    } else {
                        let err_msg = msg["message"]
                            .as_str()
                            .unwrap_or(t!("El adaptador DAP rechazó la petición"))
                            .to_owned();
                        let _ = tx.send(Err(DapError::Adapter(err_msg)));
                    }
                }
            }
        }
        "event" => {
            let event_name = msg["event"].as_str().unwrap_or("");
            let body = msg.get("body").cloned().unwrap_or(Value::Null);
            match event_name {
                "initialized" => {
                    if let Some(tx) = init_signal.lock().unwrap_or_else(|p| p.into_inner()).take() {
                        let _ = tx.send(());
                    }
                }
                "output" => {
                    let category = body["category"].as_str().unwrap_or("stdout").to_owned();
                    let text = body["output"].as_str().unwrap_or("").to_owned();
                    transport.push_console(category, text);
                }
                "stopped" => {
                    let reason = body["reason"].as_str().unwrap_or("stopped").to_owned();
                    let thread_id = {
                        let mut inner = transport.inner.lock().unwrap_or_else(|p| p.into_inner());
                        let tid = body["threadId"].as_i64().unwrap_or(inner.active_thread_id);
                        inner.state = DapSessionState::Stopped;
                        inner.active_thread_id = tid;
                        inner.stop_reason = Some(reason);
                        tid
                    };
                    let t = Arc::clone(transport);
                    tokio::spawn(async move {
                        t.refresh_stopped_context(thread_id).await;
                    });
                }
                "continued" => {
                    let mut inner = transport.inner.lock().unwrap_or_else(|p| p.into_inner());
                    inner.state = DapSessionState::Running;
                    inner.active_line_1based = None;
                    inner.stop_reason = None;
                    inner.frames.clear();
                    inner.selected_frame_id = None;
                    inner.variables.clear();
                }
                "terminated" | "exited" => {
                    let mut inner = transport.inner.lock().unwrap_or_else(|p| p.into_inner());
                    inner.state = DapSessionState::Terminated;
                    inner.active_line_1based = None;
                    inner.frames.clear();
                    inner.selected_frame_id = None;
                    inner.variables.clear();
                    if event_name == "exited" {
                        let code = body["exitCode"].as_i64().unwrap_or(0);
                        drop(inner);
                        transport.push_console("console".to_owned(), t!("Proceso terminado (código {0})", code));
                    }
                }
                _ => {}
            }
        }
        "request" => {
            // Reverse requests minimal ack so adapters like node/debugpy don't hang
            if let (Some(seq), Some(cmd)) = (msg["seq"].as_u64(), msg["command"].as_str()) {
                let resp = json!({
                    "seq": transport.next_seq.fetch_add(1, Ordering::Relaxed),
                    "type": "response",
                    "request_seq": seq,
                    "success": true,
                    "command": cmd,
                    "body": {}
                });
                if let Ok(encoded) = encode_dap_message(&resp) {
                    let _ = transport.outbound_tx.try_send(encoded);
                }
            }
        }
        _ => {}
    }
}

fn parse_stack_frames(body: &Value) -> Vec<DapStackFrame> {
    body["stackFrames"]
        .as_array()
        .map(|arr| {
            arr.iter()
                .map(|f| DapStackFrame {
                    id: f["id"].as_i64().unwrap_or(0),
                    name: f["name"].as_str().unwrap_or("<frame>").to_owned(),
                    source_path: f["source"]["path"].as_str().map(str::to_owned),
                    line_1based: f["line"].as_u64().unwrap_or(1) as u32,
                    column: f["column"].as_u64().unwrap_or(1) as u32,
                })
                .collect()
        })
        .unwrap_or_default()
}

fn parse_scopes(body: &Value) -> Vec<DapScope> {
    body["scopes"]
        .as_array()
        .map(|arr| {
            arr.iter()
                .map(|s| DapScope {
                    name: s["name"].as_str().unwrap_or("Locals").to_owned(),
                    variables_reference: s["variablesReference"].as_i64().unwrap_or(0),
                })
                .collect()
        })
        .unwrap_or_default()
}

fn parse_variables(body: &Value) -> Vec<DapVariable> {
    body["variables"]
        .as_array()
        .map(|arr| {
            arr.iter()
                .map(|v| DapVariable {
                    name: v["name"].as_str().unwrap_or("").to_owned(),
                    value: v["value"].as_str().unwrap_or("").to_owned(),
                    var_type: v["type"].as_str().map(str::to_owned),
                })
                .collect()
        })
        .unwrap_or_default()
}
