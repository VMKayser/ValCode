//! Binario `valcode-agent` ejecutado nativamente dentro de Termux ARM64 (cero PRoot).

use core_l10n::t;
use std::fs::OpenOptions;
use std::io::{BufRead, Read, Write};
use std::os::fd::FromRawFd;
use std::path::Path;
use std::time::{Duration, Instant};

use core_protocol::decode_hex;
use termux_agent::server::{
    bind_loopback_sync, print_ready_banner, serve_listener_with_orphan_timeout, DEFAULT_ORPHAN_TIMEOUT,
};
use tokio::sync::watch;

struct CliArgs {
    version: bool,
    probe: bool,
    stdin_auth: bool,
    daemon: bool,
    port: u16,
    idle_timeout_secs: u64,
    orphan_timeout_secs: u64,
    ready_file: Option<String>,
}

fn parse_args() -> Result<CliArgs, String> {
    let mut cfg = CliArgs {
        version: false,
        probe: false,
        stdin_auth: false,
        daemon: false,
        port: 0,
        idle_timeout_secs: 300,
        orphan_timeout_secs: DEFAULT_ORPHAN_TIMEOUT.as_secs(),
        ready_file: None,
    };

    let mut args = std::env::args().skip(1);
    while let Some(arg) = args.next() {
        match arg.as_str() {
            "--version" | "-V" => cfg.version = true,
            "--probe" => cfg.probe = true,
            "--stdin-auth" => cfg.stdin_auth = true,
            "--daemon" => cfg.daemon = true,
            "--port" => {
                let val = args.next().ok_or("Falta valor para --port")?;
                cfg.port = val.parse().map_err(|_| format!("Puerto inválido: {val}"))?;
            }
            "--idle-timeout" => {
                let val = args.next().ok_or("Falta valor para --idle-timeout")?;
                cfg.idle_timeout_secs = val
                    .parse()
                    .map_err(|_| format!("Timeout inválido: {val}"))?;
            }
            "--orphan-timeout" => {
                let val = args.next().ok_or("Falta valor para --orphan-timeout")?;
                cfg.orphan_timeout_secs = val
                    .parse()
                    .map_err(|_| format!("Timeout inválido: {val}"))?;
            }
            "--ready-file" => {
                let val = args.next().ok_or("Falta valor para --ready-file")?;
                cfg.ready_file = Some(val);
            }
            other => return Err(format!("Argumento desconocido: {other}")),
        }
    }
    Ok(cfg)
}

fn read_stdin_session_key() -> Result<Vec<u8>, String> {
    let stdin = std::io::stdin();
    let mut line = String::new();
    stdin
        .lock()
        .read_line(&mut line)
        .map_err(|e| format!("Error leyendo token desde stdin: {e}"))?;
    let trimmed = line.trim();
    let key = decode_hex(trimmed).map_err(|e| format!("Token inválido: {e}"))?;
    if key.len() < 16 {
        return Err("La clave de sesión debe tener al menos 128 bits".into());
    }
    // Limpiar el buffer ASCII antes de liberarlo.
    unsafe {
        for b in line.as_bytes_mut() {
            std::ptr::write_volatile(b, 0);
        }
    }
    Ok(key)
}

fn write_ready_file_if_requested(path: Option<&str>, banner: &str) {
    let Some(target) = path else {
        return;
    };
    let p = Path::new(target);
    if let Some(parent) = p.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let tmp = format!("{target}.tmp.{}", std::process::id());
    if let Ok(mut f) = OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .open(&tmp)
    {
        let _ = f.write_all(banner.as_bytes());
        let _ = f.write_all(b"\n");
        let _ = f.sync_all();
        let _ = std::fs::rename(&tmp, p);
    }
}

fn redirect_stdio_to_devnull() {
    let c_null = c"/dev/null";
    let fd = unsafe { libc::open(c_null.as_ptr(), libc::O_RDWR) };
    if fd >= 0 {
        unsafe {
            libc::dup2(fd, libc::STDIN_FILENO);
            libc::dup2(fd, libc::STDOUT_FILENO);
            libc::dup2(fd, libc::STDERR_FILENO);
            if fd > libc::STDERR_FILENO {
                libc::close(fd);
            }
        }
    }
}

/// Carga en los programas que se lancen la biblioteca con la que Termux hace que funcionen los guiones que
/// empiezan por `#!/usr/bin/env`. Lo hace su `login`, pero al agente no lo arranca una sesión de Termux.
fn preload_termux_exec() {
    const LIBRARIES: [&str; 2] = ["libtermux-exec-ld-preload.so", "libtermux-exec.so"];
    if std::env::var_os("LD_PRELOAD").is_some() {
        return;
    }
    let Some(prefix) = std::env::var_os("PREFIX").map(std::path::PathBuf::from) else { return };
    let Some(library) = LIBRARIES.iter().map(|name| prefix.join("lib").join(name)).find(|path| path.is_file()) else { return };
    // Como `login`: en algún dispositivo nada arranca con ella puesta.
    let works = std::process::Command::new(prefix.join("bin/sh"))
        .args(["-c", "env true"])
        .env("LD_PRELOAD", &library)
        .stdin(std::process::Stdio::null())
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null())
        .status()
        .is_ok_and(|status| status.success());
    if works {
        std::env::set_var("LD_PRELOAD", &library);
    }
}

fn run_server(
    port: u16,
    idle_secs: u64,
    orphan_secs: u64,
    key: Vec<u8>,
    ready_file: Option<String>,
    pipe_write_fd: Option<i32>,
) -> i32 {
    let started = Instant::now();
    let rt = match tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .enable_all()
        .build()
    {
        Ok(rt) => rt,
        Err(e) => {
            eprintln!("{}", t!("No se pudo inicializar Tokio: {0}", e));
            return 1;
        }
    };

    rt.block_on(async move {
        let listener = match bind_loopback_sync(port) {
            Ok(l) => l,
            Err(e) => {
                eprintln!("{}", t!("No se pudo enlazar 127.0.0.1:{0}: {1}", port, e));
                return 1;
            }
        };
        let actual_port = match listener.local_addr() {
            Ok(addr) => addr.port(),
            Err(e) => {
                eprintln!("{}", t!("Error obteniendo puerto local: {0}", e));
                return 1;
            }
        };
        let banner = print_ready_banner(actual_port, std::process::id(), started);
        write_ready_file_if_requested(ready_file.as_deref(), &banner);

        if let Some(fd) = pipe_write_fd {
            let mut pipe_file = unsafe { std::fs::File::from_raw_fd(fd) };
            let _ = writeln!(pipe_file, "{banner}");
            let _ = pipe_file.flush();
            drop(pipe_file);
        } else {
            println!("{banner}");
            let _ = std::io::stdout().flush();
        }

        let (sig_tx, sig_rx) = watch::channel(false);
        tokio::spawn(async move {
            #[cfg(unix)]
            {
                let mut term = match tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate()) {
                    Ok(s) => s,
                    Err(_) => return,
                };
                tokio::select! {
                    _ = tokio::signal::ctrl_c() => {}
                    _ = term.recv() => {}
                }
                let _ = sig_tx.send(true);
            }
        });

        let idle = if idle_secs == 0 {
            None
        } else {
            Some(Duration::from_secs(idle_secs))
        };

        let orphan = Duration::from_secs(orphan_secs);
        if let Err(e) =
            serve_listener_with_orphan_timeout(listener, key, idle, orphan, Some(sig_rx)).await
        {
            eprintln!("{}", t!("Error en bucle de servidor: {0}", e));
            return 1;
        }
        0
    })
}

fn main() {
    // Los mensajes van en el idioma de la app. Lo que se lance desde aquí no tiene por qué verlo.
    if let Ok(language) = std::env::var("VALCODE_LANG") {
        core_l10n::set_language(&language);
        std::env::remove_var("VALCODE_LANG");
    }
    let args = match parse_args() {
        Ok(a) => a,
        Err(msg) => {
            eprintln!("{msg}");
            std::process::exit(2);
        }
    };

    if args.version {
        println!("valcode-agent {}", env!("CARGO_PKG_VERSION"));
        return;
    }

    if args.probe {
        let info = serde_json::json!({
            "ok": true,
            "version": env!("CARGO_PKG_VERSION"),
            "arch": std::env::consts::ARCH,
            "home": std::env::var("HOME").unwrap_or_default(),
            "prefix": std::env::var("PREFIX").unwrap_or_default(),
        });
        println!("{info}");
        return;
    }

    if !args.stdin_auth {
        eprintln!(
            "Uso requerido: valcode-agent --stdin-auth [--daemon] [--port N] [--idle-timeout S] [--orphan-timeout S]"
        );
        std::process::exit(2);
    }

    let key = match read_stdin_session_key() {
        Ok(k) => k,
        Err(msg) => {
            eprintln!("{msg}");
            std::process::exit(2);
        }
    };

    // Aún no hay más hilos: el entorno se puede cambiar.
    preload_termux_exec();

    if args.daemon {
        let mut pipe_fds = [0 as libc::c_int; 2];
        if unsafe { libc::pipe(pipe_fds.as_mut_ptr()) } != 0 {
            eprintln!("{}", t!("Error creando pipe de sincronización"));
            std::process::exit(1);
        }
        let pid = unsafe { libc::fork() };
        if pid < 0 {
            eprintln!("{}", t!("Error en fork() para modo daemon"));
            std::process::exit(1);
        }
        if pid > 0 {
            // Proceso padre: espera la línea JSON de readiness, la imprime en stdout y sale 0.
            unsafe { libc::close(pipe_fds[1]) };
            let mut pipe_read = unsafe { std::fs::File::from_raw_fd(pipe_fds[0]) };
            let mut buf = String::new();
            let _ = pipe_read.read_to_string(&mut buf);
            let trimmed = buf.trim();
            if trimmed.is_empty() {
                eprintln!("{}", t!("valcode-agent daemon terminó antes de emitir puerto"));
                std::process::exit(1);
            }
            println!("{trimmed}");
            let _ = std::io::stdout().flush();
            return;
        }
        // Proceso hijo detached: setsid antes de crear el runtime Tokio.
        unsafe {
            libc::close(pipe_fds[0]);
            libc::setsid();
        }
        redirect_stdio_to_devnull();
        let code = run_server(
            args.port,
            args.idle_timeout_secs,
            args.orphan_timeout_secs,
            key,
            args.ready_file,
            Some(pipe_fds[1]),
        );
        std::process::exit(code);
    } else {
        let code = run_server(
            args.port,
            args.idle_timeout_secs,
            args.orphan_timeout_secs,
            key,
            args.ready_file,
            None,
        );
        std::process::exit(code);
    }
}
