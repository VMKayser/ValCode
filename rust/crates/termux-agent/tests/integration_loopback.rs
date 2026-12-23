use std::collections::BTreeMap;
use std::time::Duration;

use core_protocol::{
    generate_session_token, AgentClient, ProtocolError, PtySpawnSpec, RuntimeBackend,
};
use tempfile::TempDir;
use termux_agent::server::{bind_loopback_sync, serve_listener};
use tokio::sync::watch;

#[tokio::test]
async fn loopback_end_to_end_auth_fs_and_pty() {
    let (key, _hex) = generate_session_token().expect("session token");
    let (wrong_key, _) = generate_session_token().expect("wrong token");

    let listener = bind_loopback_sync(0).expect("bind loopback");
    let addr = listener.local_addr().unwrap();
    let addr_str = format!("127.0.0.1:{}", addr.port());

    let (shutdown_tx, shutdown_rx) = watch::channel(false);
    let srv_key = key.clone();
    let srv_task = tokio::spawn(async move {
        serve_listener(
            listener,
            srv_key,
            Some(Duration::from_secs(30)),
            Some(shutdown_rx),
        )
        .await
    });

    // 1. Cliente no autenticado debe ser rechazado inmediatamente.
    let unauthorized = AgentClient::connect(&addr_str, &wrong_key).await;
    assert!(matches!(unauthorized, Err(ProtocolError::AuthFailed(_))));

    // 2. Cliente legítimo conecta y mide ping + env_info.
    let client = AgentClient::connect(&addr_str, &key)
        .await
        .expect("authorized client connect");
    let _rtt = client.ping().await.expect("ping");
    let env = client.env_info().await.expect("env_info");
    assert!(!env.arch.is_empty());

    // 3. Operaciones atómicas FS + listado de directorio.
    let tmp = TempDir::new().expect("tempdir");
    let file_path = tmp.path().join("hello.rs");
    let file_str = file_path.to_string_lossy().into_owned();
    let mtime = client
        .write_file_atomic(&file_str, None, b"fn main() {}\n")
        .await
        .expect("write atomic");
    assert!(mtime > 0);

    let snap = client.read_file(&file_str).await.expect("read file");
    assert_eq!(snap.bytes, b"fn main() {}\n");

    // Con mtime esperado 0 ("no debe existir") un archivo que ya está no se toca: así
    // "Nuevo archivo" no vacía uno con el mismo nombre.
    let clash = client.fs_write_atomic(&file_str, Some(0), Vec::new()).await;
    assert!(matches!(clash, Err(ProtocolError::RpcRemote { code: 409, .. })), "{clash:?}");
    let intact = client.read_file(&file_str).await.expect("read after clash");
    assert_eq!(intact.bytes, b"fn main() {}\n");
    let fresh = tmp.path().join("nuevo.rs").to_string_lossy().into_owned();
    client.write_file_atomic(&fresh, Some(0), b"").await.expect("create new file");

    let listing = client
        .list_dir(&tmp.path().to_string_lossy(), false)
        .await
        .expect("list dir");
    assert!(listing.iter().any(|e| e.name == "hello.rs" && !e.is_dir));

    // 4. PTY POSIX real + resize + salida shell.
    let pty = client
        .spawn_pty(PtySpawnSpec {
            cmd: Some("/bin/sh".into()),
            args: Vec::new(),
            cwd: tmp.path().to_string_lossy().into_owned(),
            env: BTreeMap::new(),
            cols: 80,
            rows: 24,
        })
        .await
        .expect("spawn pty");
    assert!(pty.pid() > 0);

    pty.resize(120, 36).await.expect("pty resize");
    pty.send(b"echo VALCODE_PTY_OK; exit 0\n".to_vec())
        .await
        .expect("pty send");

    let mut collected = Vec::new();
    let deadline = tokio::time::Instant::now() + Duration::from_secs(5);
    while tokio::time::Instant::now() < deadline {
        match tokio::time::timeout(Duration::from_millis(500), pty.recv()).await {
            Ok(Some(chunk)) => {
                collected.extend_from_slice(&chunk);
                if String::from_utf8_lossy(&collected).contains("VALCODE_PTY_OK") {
                    break;
                }
            }
            Ok(None) => break,
            Err(_) => continue,
        }
    }
    let output_text = String::from_utf8_lossy(&collected);
    assert!(
        output_text.contains("VALCODE_PTY_OK"),
        "Se esperaba VALCODE_PTY_OK en salida PTY, se obtuvo: {output_text:?}"
    );

    // 5. Apagado limpio del agente.
    client.shutdown("test-done").await.expect("shutdown");
    let _ = shutdown_tx.send(true);
    srv_task.await.unwrap().expect("server exit");
}

#[tokio::test]
async fn pty_nonexistent_cwd_falls_back_cleanly() {
    let spawned = termux_agent::pty::spawn_pty(
        Some("/bin/sh"),
        &[],
        "/nonexistent/valcode/cwd/12345",
        &BTreeMap::new(),
        80,
        24,
    )
    .expect("spawn_pty con cwd inexistente debe hacer fallback sin fallar");

    termux_agent::pty::write_pty_all(&spawned.master, b"echo CWD_OK; exit 0\n")
        .await
        .expect("write pty");

    let mut out = Vec::new();
    let mut buf = [0u8; 1024];
    let deadline = tokio::time::Instant::now() + Duration::from_secs(5);
    while tokio::time::Instant::now() < deadline {
        match tokio::time::timeout(
            Duration::from_millis(400),
            termux_agent::pty::read_pty_chunk(&spawned.master, &mut buf),
        )
        .await
        {
            Ok(Ok(0)) => break,
            Ok(Ok(n)) => {
                out.extend_from_slice(&buf[..n]);
                if String::from_utf8_lossy(&out).contains("CWD_OK") {
                    break;
                }
            }
            _ => continue,
        }
    }
    let text = String::from_utf8_lossy(&out);
    assert!(
        text.contains("CWD_OK"),
        "Se esperaba CWD_OK en PTY con fallback cwd, se obtuvo: {text:?}"
    );
    let _ = termux_agent::pty::signal_pty(spawned.pid, libc::SIGTERM);
    let _ = termux_agent::pty::wait_pty_exit(spawned.pid).await;
}
