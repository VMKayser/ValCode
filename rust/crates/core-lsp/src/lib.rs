//! Cliente LSP multiplexado y RAM/Battery Governor de ValCode.

pub mod assist;
pub mod client;
mod colors;
mod hints;
mod lens;
pub mod manager;
mod reading;
mod semantic;
pub mod transport;
pub mod types;

pub use assist::{parse_location, parse_workspace_edit, LspCodeAction, LspFileEdits, LspHighlight, LspRange, LspSignature, LspSignatureHelp, RenameTarget};
pub use client::{ChangedFile, Diagnostics, Finder, Guest, LspClient, ServerSettings};
pub use colors::{opacity_of, LspColor, LspColorForm};
pub use hints::{HintKind, LspInlayHint};
pub use lens::{LensOrder, LspCodeLens};
pub use semantic::{LspSemanticToken, LspSemanticTokens, SemanticLegend};
pub use manager::{resolve_project_root, LspManager};
pub use types::{
    file_uri_to_path, path_to_file_uri, LspCompletionItem, LspCompletionList, LspDiagnostic, LspError, LspHoverInfo,
    LspLocation, LspServerStatus, LspSymbol, LspTextEdit,
};

#[cfg(test)]
mod tests {
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::Arc;

    use core_languages::{LanguageDefinition, LanguageTier, LspConfig};
    use core_protocol::{
        BackendCapabilities, BackendError, ByteDuplexChannel, DirEntryMeta, FileSnapshot,
        GrepFileMatch, GrepSearchReq, OneshotOutput, OneshotSpec, ProcessSpawnSpec, PtyChannel,
        PtySpawnSpec, RuntimeBackend,
    };
    use serde_json::{json, Value};
    use tokio::sync::{mpsc, Mutex};

    use crate::transport::{encode_lsp_message, LspFramingBuffer};
    use crate::{path_to_file_uri, ChangedFile, Finder, LspClient, LspDiagnostic, LspManager, RenameTarget, ServerSettings};

    struct MockLspChannel {
        id: u32,
        in_tx: mpsc::Sender<Vec<u8>>,
        out_rx: Mutex<mpsc::Receiver<Vec<u8>>>,
        closed: Arc<AtomicBool>,
    }

    #[async_trait::async_trait]
    impl ByteDuplexChannel for MockLspChannel {
        fn channel_id(&self) -> u32 {
            self.id
        }

        async fn send(&self, data: Vec<u8>) -> Result<(), BackendError> {
            if self.closed.load(Ordering::Acquire) {
                return Err(BackendError::Other("closed".into()));
            }
            self.in_tx
                .send(data)
                .await
                .map_err(|_| BackendError::Other("closed".into()))
        }

        async fn recv(&self) -> Option<Vec<u8>> {
            self.out_rx.lock().await.recv().await
        }

        async fn close(&self) -> Result<(), BackendError> {
            self.closed.store(true, Ordering::Release);
            Ok(())
        }
    }

    struct MockLspBackend {
        next_id: std::sync::atomic::AtomicU32,
    }

    impl MockLspBackend {
        fn new() -> Self {
            Self {
                next_id: std::sync::atomic::AtomicU32::new(1),
            }
        }
    }

    #[async_trait::async_trait]
    impl RuntimeBackend for MockLspBackend {
        fn backend_id(&self) -> &'static str {
            "mock"
        }

        fn capabilities(&self) -> BackendCapabilities {
            BackendCapabilities {
                supports_pty: false,
                supports_lsp: true,
                supports_watch: false,
                supports_remote_grep: false,
            }
        }

        async fn list_dir(&self, _: &str, _: bool) -> Result<Vec<DirEntryMeta>, BackendError> {
            Err(BackendError::Unsupported("mock"))
        }

        async fn read_file(&self, _: &str) -> Result<FileSnapshot, BackendError> {
            Err(BackendError::Unsupported("mock"))
        }

        async fn write_file_atomic(
            &self,
            _: &str,
            _: Option<u64>,
            _: &[u8],
        ) -> Result<u64, BackendError> {
            Err(BackendError::Unsupported("mock"))
        }

        async fn spawn_pty(&self, _: PtySpawnSpec) -> Result<Box<dyn PtyChannel>, BackendError> {
            Err(BackendError::Unsupported("mock"))
        }

        async fn spawn_lsp(
            &self,
            _spec: ProcessSpawnSpec,
        ) -> Result<Box<dyn ByteDuplexChannel>, BackendError> {
            let id = self.next_id.fetch_add(1, Ordering::Relaxed);
            let (in_tx, mut in_rx) = mpsc::channel::<Vec<u8>>(32);
            let (out_tx, out_rx) = mpsc::channel::<Vec<u8>>(32);
            let closed = Arc::new(AtomicBool::new(false));
            let closed_srv = Arc::clone(&closed);

            tokio::spawn(async move {
                let mut framer = LspFramingBuffer::default();
                let (mut pushed, mut asking) = (Value::Null, Value::Null);
                let mut interruptions = 2;
                while let Some(chunk) = in_rx.recv().await {
                    framer.push_bytes(&chunk);
                    while let Ok(Some(msg)) = framer.next_message() {
                        let method = msg.get("method").and_then(Value::as_str).unwrap_or("");
                        let id_val = msg.get("id").cloned();
                        match method {
                            "initialize" => {
                                let res = json!({"jsonrpc":"2.0","id":id_val,"result":{"capabilities":{"documentSymbolProvider":{},"completionProvider":{"resolveProvider":true,"triggerCharacters":["."]},"hoverProvider":true,"definitionProvider":true,"documentFormattingProvider":true,"referencesProvider":true,"documentHighlightProvider":true,"renameProvider":{"prepareProvider":true},"codeActionProvider":{"resolveProvider":true},"signatureHelpProvider":{"triggerCharacters":["(",","]}}}});
                                let _ = out_tx.send(encode_lsp_message(&res).unwrap()).await;
                            }
                            "textDocument/didOpen" => {
                                let uri = msg.pointer("/params/textDocument/uri").and_then(Value::as_str).unwrap_or("");
                                let diag = json!({
                                    "jsonrpc":"2.0",
                                    "method":"textDocument/publishDiagnostics",
                                    "params":{
                                        "uri": uri,
                                        "diagnostics":[{
                                            "range":{"start":{"line":0,"character":3},"end":{"line":0,"character":7}},
                                            "severity": 1,
                                            "source": "mock-lsp",
                                            "message": "error sintáctico de prueba"
                                        }]
                                    }
                                });
                                let _ = out_tx.send(encode_lsp_message(&diag).unwrap()).await;
                            }
                            "textDocument/completion" => {
                                let res = json!({"jsonrpc":"2.0","id":id_val,"result":{"isIncomplete":true,"items":[{
                                    "label":"println!","kind":3,"insertTextFormat":2,"sortText":"a","labelDetails":{"description":"std"},"tags":[1],
                                    "textEdit":{"range":{"start":{"line":0,"character":0},"end":{"line":0,"character":2}},"newText":"println!(\"$1\")"},
                                    "additionalTextEdits":[{"range":{"start":{"line":0,"character":0},"end":{"line":0,"character":0}},"newText":"use x;\n"}]
                                }]}});
                                let _ = out_tx.send(encode_lsp_message(&res).unwrap()).await;
                            }
                            "completionItem/resolve" => {
                                let mut item = msg["params"].clone();
                                item["documentation"] = json!("Escribe una línea");
                                item["additionalTextEdits"] = json!([{"range":{"start":{"line":0,"character":0},"end":{"line":0,"character":0}},"newText":"use y;\n"}]);
                                let res = json!({"jsonrpc":"2.0","id":id_val,"result":item});
                                let _ = out_tx.send(encode_lsp_message(&res).unwrap()).await;
                            }
                            "textDocument/documentSymbol" => {
                                let range = |line: u32| json!({"start":{"line":line,"character":0},"end":{"line":line + 2,"character":1}});
                                let res = json!({"jsonrpc":"2.0","id":id_val,"result":[
                                    {"name":"viejo","kind":12,"location":{"uri":"file:///ws/main.rs","range":range(9)}},
                                    {"name":"A","kind":23,"detail":"struct","range":range(1),"selectionRange":range(2),"children":[
                                        {"name":"x","kind":8,"tags":[1],"range":range(2),"selectionRange":range(2)}
                                    ]}
                                ]});
                                let _ = out_tx.send(encode_lsp_message(&res).unwrap()).await;
                            }
                            "workspace/didChangeConfiguration" => pushed = msg["params"]["settings"]["mock"].clone(),
                            "" if id_val == Some(json!("ajustes")) => {
                                let told = format!("{pushed} {}", msg["result"]);
                                let res = json!({"jsonrpc":"2.0","id":asking,"result":{"contents":{"kind":"markdown","value":told}}});
                                let _ = out_tx.send(encode_lsp_message(&res).unwrap()).await;
                            }
                            "textDocument/hover" if msg["params"]["textDocument"]["uri"] == "file:///ws/ajustes" => {
                                asking = msg["id"].clone();
                                let items = json!([{"section":"mock"},{"section":"editor.tabSize"},{"section":"nada.de.nada"}]);
                                let ask = json!({"jsonrpc":"2.0","id":"ajustes","method":"workspace/configuration","params":{"items":items}});
                                let _ = out_tx.send(encode_lsp_message(&ask).unwrap()).await;
                            }
                            "textDocument/hover" => {
                                let res = json!({"jsonrpc":"2.0","id":id_val,"result":{"contents":{"kind":"markdown","value":"`fn main()` — punto de entrada"}}});
                                let _ = out_tx.send(encode_lsp_message(&res).unwrap()).await;
                            }
                            "textDocument/definition" if interruptions > 0 => {
                                interruptions -= 1;
                                let res = json!({"jsonrpc":"2.0","id":id_val,"error":{"code":-32801,"message":"content modified"}});
                                let _ = out_tx.send(encode_lsp_message(&res).unwrap()).await;
                            }
                            "textDocument/definition" => {
                                let res = json!({"jsonrpc":"2.0","id":id_val,"result":[{"uri": path_to_file_uri("/ws/lib.rs"), "range":{"start":{"line":4,"character":2},"end":{"line":4,"character":6}}}]});
                                let _ = out_tx.send(encode_lsp_message(&res).unwrap()).await;
                            }
                            "textDocument/references" => {
                                let at = |path: &str, line: u32| json!({"uri": path_to_file_uri(path), "range":{"start":{"line":line,"character":0},"end":{"line":line,"character":2}}});
                                let res = json!({"jsonrpc":"2.0","id":id_val,"result":[at("/ws/z.rs", 1), at("/ws/a.rs", 9), at("/ws/a.rs", 2), at("/ws/a.rs", 9)]});
                                let _ = out_tx.send(encode_lsp_message(&res).unwrap()).await;
                            }
                            "textDocument/documentHighlight" => {
                                let at = |line: u32, kind: Value| json!({"kind": kind, "range":{"start":{"line":line,"character":0},"end":{"line":line,"character":2}}});
                                let is_known = msg.pointer("/params/position/line") == Some(&json!(1));
                                let found = if is_known { json!([at(1, json!(3)), at(4, Value::Null)]) } else { Value::Null };
                                let res = json!({"jsonrpc":"2.0","id":id_val,"result":found});
                                let _ = out_tx.send(encode_lsp_message(&res).unwrap()).await;
                            }
                            "textDocument/prepareRename" => {
                                let res = json!({"jsonrpc":"2.0","id":id_val,"error":{"code":-32602,"message":"No references found at position"}});
                                let _ = out_tx.send(encode_lsp_message(&res).unwrap()).await;
                            }
                            "textDocument/codeAction" => {
                                let code = msg.pointer("/params/context/diagnostics/0/message").cloned();
                                let res = json!({"jsonrpc":"2.0","id":id_val,"result":[
                                    {"title":code,"kind":"quickfix","isPreferred":true,"data":7},
                                    {"title":"Ordenar","command":"mock.sort","arguments":[1]},
                                    {"title":"Extraer","kind":"refactor.extract","disabled":{"reason":"nada elegido"}}
                                ]});
                                let _ = out_tx.send(encode_lsp_message(&res).unwrap()).await;
                            }
                            "codeAction/resolve" => {
                                let mut action = msg["params"].clone();
                                action["edit"] = json!({"changes":{"file:///ws/a.rs":[{"range":{"start":{"line":0,"character":0},"end":{"line":0,"character":0}},"newText":"use z;\n"}]}});
                                let res = json!({"jsonrpc":"2.0","id":id_val,"result":action});
                                let _ = out_tx.send(encode_lsp_message(&res).unwrap()).await;
                            }
                            "workspace/executeCommand" => {
                                asking = msg["id"].clone();
                                let edit = json!({"changes":{"file:///ws/b.rs":[{"range":{"start":{"line":3,"character":0},"end":{"line":4,"character":0}},"newText":""}]}});
                                let ask = json!({"jsonrpc":"2.0","id":"cambio","method":"workspace/applyEdit","params":{"edit":edit}});
                                let _ = out_tx.send(encode_lsp_message(&ask).unwrap()).await;
                            }
                            "" if id_val == Some(json!("cambio")) => {
                                assert_eq!(msg["result"], json!({"applied": true}));
                                let res = json!({"jsonrpc":"2.0","id":asking,"result":null});
                                let _ = out_tx.send(encode_lsp_message(&res).unwrap()).await;
                            }
                            "textDocument/formatting" => {
                                let res = json!({"jsonrpc":"2.0","id":id_val,"result":[{"range":{"start":{"line":0,"character":0},"end":{"line":0,"character":2}},"newText":"FN"}]});
                                let _ = out_tx.send(encode_lsp_message(&res).unwrap()).await;
                            }
                            "shutdown" => {
                                let res = json!({"jsonrpc":"2.0","id":id_val,"result":null});
                                let _ = out_tx.send(encode_lsp_message(&res).unwrap()).await;
                            }
                            "exit" => {
                                closed_srv.store(true, Ordering::Release);
                                return;
                            }
                            _ => {}
                        }
                    }
                }
            });

            Ok(Box::new(MockLspChannel {
                id,
                in_tx,
                out_rx: Mutex::new(out_rx),
                closed,
            }))
        }

        async fn exec_oneshot(&self, _: OneshotSpec) -> Result<OneshotOutput, BackendError> {
            Err(BackendError::Unsupported("mock"))
        }

        async fn grep_search(&self, _: GrepSearchReq) -> Result<Vec<GrepFileMatch>, BackendError> {
            Err(BackendError::Unsupported("mock"))
        }
    }

    fn dummy_lang(id: &str, cmd: &str) -> LanguageDefinition {
        LanguageDefinition {
            id: id.into(),
            name: id.into(),
            tier: LanguageTier::TreeSitter,
            extensions: vec![],
            filenames: vec![],
            shebangs: vec![],
            comment_line: "//".into(),
            tab_size: 4,
            insert_spaces: true,
            lsp: Some(LspConfig {
                command: cmd.into(),
                args: vec![],
                root_markers: vec![],
                termux_install: None,
            }),
            dap: None,
            configuration: None,
        }
    }

    #[tokio::test]
    async fn mock_lsp_end_to_end_and_governor_lru() {
        let backend = MockLspBackend::new();
        let manager = LspManager::new(2);
        let settings = |level: &str| ServerSettings { all: json!({ "mock": { "level": level }, "editor": { "tabSize": 4 } }), is_custom: true };
        assert!(manager.set_settings(settings("uno")) && !manager.set_settings(settings("uno")));

        let rust_lang = dummy_lang("rust", "rust-analyzer");
        let client = manager
            .ensure_server(&backend, &rust_lang, Some("/ws/main.rs"), "/ws")
            .await
            .expect("start rust lsp");

        let text = || "fn bad() {}\n".to_owned();
        assert!(client.sync_document("/ws/main.rs", "rust", 1, text).await.unwrap());
        assert!(!client.sync_document("/ws/main.rs", "rust", 1, || unreachable!("ya lo sabe")).await.unwrap());
        let changes = manager.diagnostics();
        tokio::task::spawn_blocking(move || changes.changed.wait(0, std::time::Duration::from_secs(5))).await.unwrap();

        let diags = manager.diagnostics_for_path("/ws/main.rs");
        assert_eq!(diags.len(), 1);
        assert_eq!(diags[0].message, "error sintáctico de prueba");

        let completions = client.completion("/ws/main.rs", 0, 2, Some(".")).await.unwrap();
        let item = &completions.items[0];
        assert_eq!((item.label.as_str(), item.insert_text.as_str()), ("println!", "println!(\"$1\")"));
        assert_eq!((item.edit_cols_utf16, item.origin.as_deref(), item.additional_edits.len()), (Some((0, 2)), Some("std"), 1));
        assert!(completions.is_incomplete && item.is_snippet && item.is_deprecated);

        assert_eq!(client.completion_triggers(), ["."]);
        let resolved = client.resolve_completion(item.unresolved.clone().unwrap()).await.unwrap();
        assert_eq!((resolved.documentation.as_deref(), resolved.additional_edits[0].new_text.as_str()), (Some("Escribe una línea"), "use y;\n"));

        let symbols = client.document_symbols("/ws/main.rs").await.unwrap().unwrap();
        let shown: Vec<_> = symbols.iter().map(|s| (s.name.as_str(), s.kind, s.depth, s.start_line, s.name_line, s.is_deprecated)).collect();
        assert_eq!(shown, [("A", 23, 0, 1, 2, false), ("x", 8, 1, 2, 2, true), ("viejo", 12, 0, 9, 9, false)]);

        // Lo que cambió en el disco se abre para que lo lea, y se cierra; lo que se está editando no se toca.
        let changed = |path: &str| ChangedFile { path: path.to_owned(), language_id: "rust".into(), text: "fn a() {}".into() };
        assert_eq!(client.read_again(vec![changed("/ws/main.rs"), changed("/ws/otro.rs")]).await, 1);
        assert!(client.has_open("/ws/main.rs") && !client.has_open("/ws/otro.rs"));
        assert!(manager.diagnostics_for_path("/ws/otro.rs").is_empty());

        let hover = client.hover("/ws/main.rs", 0, 1).await.unwrap().unwrap();
        assert!(hover.markdown.contains("fn main()"));

        // El servidor recibe los ajustes al arrancar y cuando cambian, y puede pedir los que quiera.
        let asked = |client: Arc<LspClient>| async move { client.hover("/ws/ajustes", 0, 0).await.unwrap().unwrap().markdown };
        assert_eq!(asked(Arc::clone(&client)).await, r#"{"level":"uno"} [{"level":"uno"},4,null]"#);
        assert!(manager.set_settings(settings("dos")));
        manager.announce_settings().await;
        assert_eq!(asked(Arc::clone(&client)).await, r#"{"level":"dos"} [{"level":"dos"},4,null]"#);

        // Lo que ValCode ve por su cuenta se suma a lo del servidor, y no lo pisa.
        let own = LspDiagnostic { message: "propio".into(), ..diags[0].clone() };
        assert!(manager.diagnostics().set(Finder::ValCode, "/ws/main.rs", vec![own.clone()]) && !manager.diagnostics().set(Finder::ValCode, "/ws/main.rs", vec![own]));
        assert_eq!(manager.diagnostics_for_path("/ws/main.rs").len(), 2);
        assert!(manager.diagnostics().set(Finder::ValCode, "/ws/main.rs", Vec::new()) && manager.all_diagnostics().len() == 1);

        // Lo interrumpen dos veces, y se le vuelve a preguntar.
        let def = client
            .goto_definition("/ws/main.rs", 0, 3)
            .await
            .unwrap()
            .unwrap();
        assert_eq!(def.path, "/ws/lib.rs");
        assert_eq!(def.line, 4);

        let edits = client.format_document("/ws/main.rs", 4, true).await.unwrap();
        assert_eq!(edits[0].new_text, "FN");

        let place = |line, kind| crate::LspHighlight { start_line: line, start_col_utf16: 0, end_line: line, end_col_utf16: 2, kind };
        assert_eq!(client.document_highlights("/ws/main.rs", 1, 0).await.unwrap(), Some(vec![place(1, 3), place(4, 1)]));
        assert_eq!(client.document_highlights("/ws/main.rs", 0, 0).await.unwrap(), None);
        let used = client.references("/ws/main.rs", 0, 3).await.unwrap().unwrap();
        assert_eq!(used.iter().map(|at| (at.path.as_str(), at.start_line)).collect::<Vec<_>>(), [("/ws/a.rs", 2), ("/ws/a.rs", 9), ("/ws/z.rs", 1)]);
        assert_eq!(client.prepare_rename("/ws/main.rs", 0, 0).await.unwrap(), Some(RenameTarget::Nothing));

        // La que no se puede aplicar no sale. Una corrección se completa al elegirla; una orden pide sus cambios mientras se cumple.
        let actions = client.code_actions(&used[0], &diags).await.unwrap();
        assert_eq!(actions.iter().map(|action| action.title.as_str()).collect::<Vec<_>>(), ["error sintáctico de prueba", "Ordenar"]);
        assert!(actions[0].is_preferred);
        let fixed = client.code_action_edits(&actions[0]).await.unwrap();
        assert_eq!((fixed[0].path.as_str(), fixed[0].edits[0].new_text.as_str()), ("/ws/a.rs", "use z;\n"));
        assert_eq!(client.code_action_edits(&actions[1]).await.unwrap()[0].path, "/ws/b.rs");
        assert_eq!(client.signature_triggers(), ["(", ","]);

        // Abrir py y ts debe respetar el límite LRU max_active_servers=2.
        let py_lang = dummy_lang("python", "pyright-langserver");
        let ts_lang = dummy_lang("typescript", "typescript-language-server");
        manager
            .ensure_server(&backend, &py_lang, Some("/ws/a.py"), "/ws")
            .await
            .unwrap();
        manager
            .ensure_server(&backend, &ts_lang, Some("/ws/a.ts"), "/ws")
            .await
            .unwrap();

        let active = manager.active_servers().await;
        assert_eq!(active.len(), 2);

        // Uno nuevo no sabe nada de lo que tenía abierto el anterior.
        manager.close_document("/ws/main.rs").await;
        let again = manager.ensure_server(&backend, &rust_lang, None, "/ws").await.unwrap();
        assert!(!Arc::ptr_eq(&again, &client) && !again.has_open("/ws/main.rs"));
        // Dos lenguajes del mismo servidor lo comparten.
        let toml = dummy_lang("toml", "rust-analyzer");
        assert!(Arc::ptr_eq(&again, &manager.ensure_server(&backend, &toml, None, "/ws").await.unwrap()));

        manager.shutdown_all().await;
        assert!(manager.active_servers().await.is_empty());
    }
}
