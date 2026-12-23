//! Resiliencia de la conexión ValCode ↔ valcode-agent: reconexión con reenvío de salida,
//! apagado por inactividad tras perder al cliente y cierre real de shells interactivas.

use std::collections::BTreeMap;
use std::path::Path;
use std::sync::Arc;
use std::time::Duration;

use core_protocol::{generate_session_token, AgentClient, PtySpawnSpec};
use termux_agent::server::{bind_loopback_sync, serve_listener_with_orphan_timeout};
use tokio::sync::watch;
use tokio::time::{sleep, timeout, Instant};

struct TestServer {
    addr: String,
    key: Vec<u8>,
    shutdown_tx: watch::Sender<bool>,
    task: tokio::task::JoinHandle<std::io::Result<()>>,
}

fn start_server(idle: Duration, orphan: Duration) -> TestServer {
    let (key, _hex) = generate_session_token().expect("session token");
    let listener = bind_loopback_sync(0).expect("bind loopback");
    let addr = format!("127.0.0.1:{}", listener.local_addr().unwrap().port());
    let (shutdown_tx, shutdown_rx) = watch::channel(false);
    let srv_key = key.clone();
    let task = tokio::spawn(async move {
        serve_listener_with_orphan_timeout(listener, srv_key, Some(idle), orphan, Some(shutdown_rx))
            .await
    });
    TestServer {
        addr,
        key,
        shutdown_tx,
        task,
    }
}

fn shell_spec(cmd: &str, args: &[&str]) -> PtySpawnSpec {
    PtySpawnSpec {
        cmd: Some(cmd.into()),
        args: args.iter().map(|a| a.to_string()).collect(),
        cwd: std::env::temp_dir().to_string_lossy().into_owned(),
        env: BTreeMap::new(),
        cols: 80,
        rows: 24,
    }
}

/// Drena la salida acumulada del PTY hasta ver `needle` o agotar el plazo.
async fn read_until(
    client: &Arc<AgentClient>,
    channel_id: u32,
    needle: &str,
    max: Duration,
) -> String {
    let deadline = Instant::now() + max;
    let mut acc = Vec::new();
    while Instant::now() < deadline {
        let poll = client.poll_pty_output(channel_id);
        acc.extend_from_slice(&poll.bytes);
        if String::from_utf8_lossy(&acc).contains(needle) || poll.closed {
            break;
        }
        sleep(Duration::from_millis(20)).await;
    }
    String::from_utf8_lossy(&acc).into_owned()
}

#[tokio::test]
async fn reconnect_resumes_pty_output_produced_while_detached() {
    let srv = start_server(Duration::from_secs(30), Duration::from_secs(30));

    let first = AgentClient::connect(&srv.addr, &srv.key)
        .await
        .expect("connect 1");
    let pty = first
        .spawn_buffered_pty(shell_spec("/bin/sh", &[]))
        .await
        .expect("spawn pty");
    let cid = pty.channel_id;

    first
        .write_stream(cid, b"echo MARK_$((1+1))\n".to_vec())
        .await
        .unwrap();
    let before = read_until(&first, cid, "MARK_2", Duration::from_secs(5)).await;
    assert!(before.contains("MARK_2"), "salida inicial: {before:?}");

    // La segunda orden termina cuando ya no hay cliente: su salida debe quedar en el agente.
    first
        .write_stream(cid, b"sleep 0.4; echo RESULT_$((40+2))\n".to_vec())
        .await
        .unwrap();
    sleep(Duration::from_millis(50)).await;
    let _ = first.poll_pty_output(cid);
    let seqs = first.pty_read_seqs();
    let (_, from_seq) = *seqs.iter().find(|(c, _)| *c == cid).expect("seq del PTY");
    drop(first);
    sleep(Duration::from_millis(700)).await;

    let second = AgentClient::connect(&srv.addr, &srv.key)
        .await
        .expect("connect 2");
    let listed = second.list_ptys().await.expect("pty list");
    assert!(listed
        .iter()
        .any(|p| p.channel_id == cid && p.exit_code.is_none()));

    let (resumed, gap) = second.attach_pty(cid, from_seq).await.expect("attach");
    assert_eq!(resumed, from_seq);
    assert!(!gap);
    let replay = read_until(&second, cid, "RESULT_42", Duration::from_secs(5)).await;
    assert!(
        replay.contains("RESULT_42"),
        "reenvío tras reconectar: {replay:?}"
    );
    assert!(
        !replay.contains("MARK_2"),
        "no debe repetirse salida ya entregada: {replay:?}"
    );

    second
        .write_stream(cid, b"exit 7\n".to_vec())
        .await
        .unwrap();
    let deadline = Instant::now() + Duration::from_secs(5);
    let mut exit = None;
    while Instant::now() < deadline {
        let poll = second.poll_pty_output(cid);
        if poll.closed {
            exit = poll.exit_code;
            break;
        }
        sleep(Duration::from_millis(20)).await;
    }
    assert_eq!(exit, Some(7));

    let _ = srv.shutdown_tx.send(true);
    srv.task.await.unwrap().expect("server exit");
}

/// Al descongelarse Termux, la salida puede llegar a la conexión que se está por reemplazar.
#[tokio::test]
async fn reconnect_replays_output_received_but_never_read() {
    let srv = start_server(Duration::from_secs(30), Duration::from_secs(30));
    let first = AgentClient::connect(&srv.addr, &srv.key).await.expect("connect 1");
    let pty = first.spawn_buffered_pty(shell_spec("/bin/sh", &[])).await.expect("spawn pty");
    let cid = pty.channel_id;
    first.write_stream(cid, b"echo READ_$((1+1))\n".to_vec()).await.unwrap();
    let read = read_until(&first, cid, "READ_2", Duration::from_secs(5)).await;
    assert!(read.contains("READ_2"), "salida inicial: {read:?}");

    let generation = first.output_signal().generation();
    first.write_stream(cid, b"echo UNREAD_$((40+2))\n".to_vec()).await.unwrap();
    let deadline = Instant::now() + Duration::from_secs(5);
    while first.output_signal().generation() == generation && Instant::now() < deadline {
        sleep(Duration::from_millis(10)).await;
    }
    sleep(Duration::from_millis(200)).await;
    let (_, from_seq) = *first.pty_read_seqs().iter().find(|(c, _)| *c == cid).expect("seq del PTY");
    drop(first);

    let second = AgentClient::connect(&srv.addr, &srv.key).await.expect("connect 2");
    let (_, gap) = second.attach_pty(cid, from_seq).await.expect("attach");
    assert!(!gap);
    let replay = read_until(&second, cid, "UNREAD_42", Duration::from_secs(5)).await;
    assert!(replay.contains("UNREAD_42"), "se perdió la salida sin leer: {replay:?}");
    assert!(!replay.contains("READ_2"), "no debe repetirse lo ya leído: {replay:?}");

    let _ = srv.shutdown_tx.send(true);
    srv.task.await.unwrap().expect("server exit");
}

#[tokio::test]
async fn agent_exits_after_orphan_timeout_when_client_vanishes() {
    // Antes, un PTY huérfano y el escritor colgado mantenían vivo al agente para siempre:
    // cada reconexión dejaba un agente y su shell más en Termux.
    let srv = start_server(Duration::from_millis(300), Duration::from_secs(1));
    let client = AgentClient::connect(&srv.addr, &srv.key)
        .await
        .expect("connect");
    let pty = client
        .spawn_buffered_pty(shell_spec("/bin/sh", &["-c", "echo LISTO; exec sleep 60"]))
        .await
        .expect("spawn pty");
    let pid = pty.pid;
    // Igual que una shell en reposo: ya entregó su salida y no volverá a escribir.
    let ready = read_until(&client, pty.channel_id, "LISTO", Duration::from_secs(5)).await;
    assert!(ready.contains("LISTO"), "salida: {ready:?}");
    sleep(Duration::from_millis(100)).await;
    drop(client);

    let finished = timeout(Duration::from_secs(10), srv.task).await;
    assert!(
        finished.is_ok(),
        "el agente debía apagarse tras perder al cliente"
    );

    let deadline = Instant::now() + Duration::from_secs(5);
    while Instant::now() < deadline && process_alive(pid) {
        sleep(Duration::from_millis(50)).await;
    }
    assert!(
        !process_alive(pid),
        "la shell huérfana debía cerrarse con el agente"
    );
    drop(srv.shutdown_tx);
}

#[tokio::test]
async fn closing_a_tab_ends_an_interactive_bash() {
    if !Path::new("/bin/bash").exists() {
        eprintln!("bash no disponible: se omite");
        return;
    }
    let srv = start_server(Duration::from_secs(30), Duration::from_secs(30));
    let client = AgentClient::connect(&srv.addr, &srv.key)
        .await
        .expect("connect");
    let pty = client
        .spawn_buffered_pty(shell_spec("/bin/bash", &["--norc", "--noprofile", "-i"]))
        .await
        .expect("spawn bash");
    sleep(Duration::from_millis(200)).await;

    client.close_stream(pty.channel_id).await.unwrap();
    let deadline = Instant::now() + Duration::from_secs(6);
    while Instant::now() < deadline && process_alive(pty.pid) {
        sleep(Duration::from_millis(50)).await;
    }
    assert!(
        !process_alive(pty.pid),
        "bash interactiva ignora SIGTERM: cerrar la pestaña debe usar SIGHUP"
    );

    let _ = srv.shutdown_tx.send(true);
    srv.task.await.unwrap().expect("server exit");
}

#[tokio::test]
async fn a_process_that_ignores_stdin_does_not_freeze_rpcs() {
    let srv = start_server(Duration::from_secs(30), Duration::from_secs(30));
    let client = AgentClient::connect(&srv.addr, &srv.key)
        .await
        .expect("connect");
    let pty = client
        .spawn_buffered_pty(shell_spec(
            "/bin/sh",
            &["-c", "stty raw -echo; echo LISTO; sleep 30"],
        ))
        .await
        .expect("spawn sleep");
    // En modo raw el búfer de entrada del PTY se llena y `write()` del maestro se bloquea.
    let ready = read_until(&client, pty.channel_id, "LISTO", Duration::from_secs(5)).await;
    assert!(ready.contains("LISTO"), "salida: {ready:?}");

    // 2 MiB hacia un proceso que no lee: el búfer del PTY se llena enseguida.
    client
        .write_stream(pty.channel_id, vec![b'x'; 2 * 1024 * 1024])
        .await
        .unwrap();
    sleep(Duration::from_millis(100)).await;

    let rtt = timeout(
        Duration::from_secs(2),
        client.ping_with_timeout(Duration::from_secs(2)),
    )
    .await
    .expect("el ping no debe quedar detrás de la escritura bloqueada")
    .expect("ping");
    assert!(rtt < 2_000);

    client.close_stream(pty.channel_id).await.unwrap();
    let _ = srv.shutdown_tx.send(true);
    srv.task.await.unwrap().expect("server exit");
}

fn process_alive(pid: u32) -> bool {
    // Una shell zombi (terminada, aún sin recoger) cuenta como muerta.
    let status = std::fs::read_to_string(format!("/proc/{pid}/status")).unwrap_or_default();
    if status.is_empty() {
        return false;
    }
    !status
        .lines()
        .any(|l| l.starts_with("State:") && l.contains('Z'))
}
