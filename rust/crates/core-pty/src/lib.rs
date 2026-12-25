//! Gestión POSIX pura de PTYs para Linux y Android Bionic (cero `openpty`/`libutil`).
//!
//! La usan `valcode-agent` dentro de Termux y la propia app para su terminal integrada.
//!
//! Usa exclusivamente syscalls POSIX estándar (`posix_openpt`, `grantpt`, `unlockpt`,
//! `ptsname`, `setsid`, `TIOCSCTTY`, `TIOCSWINSZ`, `dup2`, `fork`, `execve`) de modo
//! que enlace estáticamente/bionic en `aarch64-linux-android` sin dependencias GNU.

use core_l10n::t;
use std::collections::BTreeMap;
use std::ffi::{CStr, CString, OsString};
use std::io::Read;
use std::os::fd::{AsFd, AsRawFd, BorrowedFd, FromRawFd, OwnedFd, RawFd};
use std::os::unix::ffi::OsStringExt;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex as StdMutex};

use tokio::io::unix::AsyncFd;

/// Lo que el núcleo mira de la primera línea de un guion.
const MAX_SHEBANG_BYTES: u64 = 256;

static PTSNAME_LOCK: StdMutex<()> = StdMutex::new(());

#[derive(Debug)]
pub struct PtyMasterFd(OwnedFd);

impl AsFd for PtyMasterFd {
    fn as_fd(&self) -> BorrowedFd<'_> {
        self.0.as_fd()
    }
}

impl AsRawFd for PtyMasterFd {
    fn as_raw_fd(&self) -> RawFd {
        self.0.as_raw_fd()
    }
}

pub struct SpawnedPty {
    pub pid: u32,
    pub master: Arc<AsyncFd<PtyMasterFd>>,
}

pub fn resolve_executable(cmd: &str, path_env: Option<&str>) -> std::io::Result<PathBuf> {
    let as_path = Path::new(cmd);
    if cmd.contains('/') {
        if as_path.is_file() {
            return Ok(as_path.to_path_buf());
        }
        return Err(std::io::Error::new(
            std::io::ErrorKind::NotFound,
            t!("Ejecutable no encontrado: {0}", cmd),
        ));
    }

    let path_str = path_env
        .map(str::to_string)
        .or_else(|| std::env::var("PATH").ok())
        .unwrap_or_else(|| {
            "/data/data/com.termux/files/usr/bin:/usr/local/bin:/usr/bin:/bin".into()
        });

    for dir in std::env::split_paths(&path_str) {
        let candidate = dir.join(cmd);
        if is_executable_file(&candidate) {
            return Ok(candidate);
        }
    }

    Err(std::io::Error::new(
        std::io::ErrorKind::NotFound,
        t!("No se encontró '{0}' en PATH", cmd),
    ))
}

/// Con qué lanzar un guion cuya primera línea nombra un intérprete que aquí no existe, y lo que va antes
/// de sus argumentos. Android no tiene `/usr/bin/env`, que es el que usan los programas de npm: se busca
/// en `PATH` otro con el mismo nombre, como hace Termux.
pub fn missing_interpreter(cmd: &str, path_env: Option<&str>) -> Option<(PathBuf, Vec<String>)> {
    let script = resolve_executable(cmd, path_env).ok()?;
    let mut start = Vec::new();
    std::fs::File::open(&script).ok()?.take(MAX_SHEBANG_BYTES).read_to_end(&mut start).ok()?;
    let line = start.strip_prefix(b"#!")?.split(|byte| *byte == b'\n').next()?;
    let line = std::str::from_utf8(line).ok()?.trim();
    let (interpreter, argument) = line.split_once(char::is_whitespace).unwrap_or((line, ""));
    if Path::new(interpreter).exists() {
        return None;
    }
    let name = Path::new(interpreter).file_name()?.to_str()?;
    let found = resolve_executable(name, path_env).ok()?;
    let argument = Some(argument.trim()).filter(|argument| !argument.is_empty()).map(str::to_owned);
    Some((found, argument.into_iter().chain([script.to_string_lossy().into_owned()]).collect()))
}

fn is_executable_file(path: &Path) -> bool {
    if !path.is_file() {
        return false;
    }
    let Ok(c_path) = CString::new(path.to_string_lossy().as_bytes()) else {
        return false;
    };
    unsafe { libc::access(c_path.as_ptr(), libc::X_OK) == 0 }
}

pub fn resolve_default_shell() -> String {
    if let Ok(sh) = std::env::var("SHELL") {
        if !sh.is_empty() && is_executable_file(Path::new(&sh)) {
            return sh;
        }
    }
    for candidate in [
        "/data/data/com.termux/files/usr/bin/bash",
        "/data/data/com.termux/files/usr/bin/sh",
        "/bin/bash",
        "/bin/sh",
        "/system/bin/sh",
    ] {
        if is_executable_file(Path::new(candidate)) {
            return candidate.to_string();
        }
    }
    "/bin/sh".into()
}

pub fn resolve_effective_cwd(cwd: &str) -> String {
    if !cwd.is_empty() && Path::new(cwd).is_dir() {
        return cwd.to_string();
    }
    if let Ok(home) = std::env::var("HOME") {
        if !home.is_empty() && Path::new(&home).is_dir() {
            return home;
        }
    }
    if let Ok(tmpdir) = std::env::var("TMPDIR") {
        if !tmpdir.is_empty() && Path::new(&tmpdir).is_dir() {
            return tmpdir;
        }
    }
    for fallback in ["/data/data/com.termux/files/home", "/tmp", "/"] {
        if Path::new(fallback).is_dir() {
            return fallback.to_string();
        }
    }
    "/".into()
}

fn build_envp(overrides: &BTreeMap<String, String>) -> Vec<CString> {
    // `vars()` entra en pánico si alguna variable no es UTF-8, y aquí cerraría la app.
    let mut merged: BTreeMap<OsString, OsString> = std::env::vars_os().collect();
    merged
        .entry("TERM".into())
        .or_insert_with(|| "xterm-256color".into());
    merged
        .entry("COLORTERM".into())
        .or_insert_with(|| "truecolor".into());
    merged
        .entry("LANG".into())
        .or_insert_with(|| "en_US.UTF-8".into());
    if !merged.contains_key(&OsString::from("TMPDIR")) {
        let termux_tmp = "/data/data/com.termux/files/usr/tmp";
        if Path::new(termux_tmp).is_dir() {
            merged.insert("TMPDIR".into(), termux_tmp.into());
        }
    }
    for (k, v) in overrides {
        merged.insert(k.into(), v.into());
    }

    merged
        .into_iter()
        .filter_map(|(k, v)| {
            let mut entry = k.into_vec();
            entry.push(b'=');
            entry.extend(v.into_vec());
            CString::new(entry).ok()
        })
        .collect()
}

/// Descriptor abierto más alto. Se calcula antes de `fork`: el hijo no puede reservar memoria.
fn highest_open_fd() -> RawFd {
    std::fs::read_dir("/proc/self/fd")
        .ok()
        .and_then(|dir| dir.flatten().filter_map(|e| e.file_name().to_str()?.parse().ok()).max())
        .unwrap_or(1023)
}

fn set_fd_cloexec(fd: RawFd) -> std::io::Result<()> {
    let flags = unsafe { libc::fcntl(fd, libc::F_GETFD) };
    if flags < 0 {
        return Err(std::io::Error::last_os_error());
    }
    if unsafe { libc::fcntl(fd, libc::F_SETFD, flags | libc::FD_CLOEXEC) } < 0 {
        return Err(std::io::Error::last_os_error());
    }
    Ok(())
}

fn set_fd_nonblock(fd: RawFd) -> std::io::Result<()> {
    let flags = unsafe { libc::fcntl(fd, libc::F_GETFL) };
    if flags < 0 {
        return Err(std::io::Error::last_os_error());
    }
    if unsafe { libc::fcntl(fd, libc::F_SETFL, flags | libc::O_NONBLOCK) } < 0 {
        return Err(std::io::Error::last_os_error());
    }
    Ok(())
}

fn set_winsize_raw(fd: RawFd, cols: u16, rows: u16) -> std::io::Result<()> {
    let ws = libc::winsize {
        ws_row: rows.max(1),
        ws_col: cols.max(1),
        ws_xpixel: 0,
        ws_ypixel: 0,
    };
    if unsafe { libc::ioctl(fd, libc::TIOCSWINSZ as _, &ws) } < 0 {
        return Err(std::io::Error::last_os_error());
    }
    Ok(())
}

pub fn spawn_pty(
    cmd: Option<&str>,
    args: &[String],
    cwd: &str,
    env: &BTreeMap<String, String>,
    cols: u16,
    rows: u16,
) -> std::io::Result<SpawnedPty> {
    let default_shell = resolve_default_shell();

    let requested_cmd = cmd.unwrap_or(&default_shell);
    let path_override = env.get("PATH").map(String::as_str);
    let (resolved_prog, leading_args) = match missing_interpreter(requested_cmd, path_override) {
        Some(launch) => launch,
        None => (resolve_executable(requested_cmd, path_override)?, Vec::new()),
    };

    let c_prog = CString::new(resolved_prog.to_string_lossy().as_bytes()).map_err(|_| {
        std::io::Error::new(std::io::ErrorKind::InvalidInput, t!("Ruta de ejecutable inválida"))
    })?;

    let mut c_args = Vec::with_capacity(leading_args.len() + args.len() + 1);
    c_args.push(c_prog.clone());
    for arg in leading_args.iter().chain(args) {
        c_args.push(CString::new(arg.as_str()).map_err(|_| {
            std::io::Error::new(std::io::ErrorKind::InvalidInput, t!("Argumento nulo inválido"))
        })?);
    }
    let mut c_argv_ptrs: Vec<*const libc::c_char> = c_args.iter().map(|s| s.as_ptr()).collect();
    c_argv_ptrs.push(std::ptr::null());

    let c_env = build_envp(env);
    let mut c_env_ptrs: Vec<*const libc::c_char> = c_env.iter().map(|s| s.as_ptr()).collect();
    c_env_ptrs.push(std::ptr::null());

    let cwd_effective = resolve_effective_cwd(cwd);
    let c_cwd = CString::new(cwd_effective).unwrap_or_else(|_| CString::new("/").unwrap());

    let master_raw = unsafe { libc::posix_openpt(libc::O_RDWR | libc::O_NOCTTY) };
    if master_raw < 0 {
        return Err(std::io::Error::last_os_error());
    }
    let master_owned = unsafe { OwnedFd::from_raw_fd(master_raw) };
    set_fd_cloexec(master_owned.as_raw_fd())?;

    if unsafe { libc::grantpt(master_owned.as_raw_fd()) } < 0 {
        return Err(std::io::Error::last_os_error());
    }
    if unsafe { libc::unlockpt(master_owned.as_raw_fd()) } < 0 {
        return Err(std::io::Error::last_os_error());
    }

    let slave_name = {
        let _guard = PTSNAME_LOCK
            .lock()
            .map_err(|_| std::io::Error::other("PTSNAME_LOCK envenenado"))?;
        let ptr = unsafe { libc::ptsname(master_owned.as_raw_fd()) };
        if ptr.is_null() {
            return Err(std::io::Error::last_os_error());
        }
        unsafe { CStr::from_ptr(ptr) }.to_owned()
    };

    let slave_raw = unsafe { libc::open(slave_name.as_ptr(), libc::O_RDWR | libc::O_NOCTTY) };
    if slave_raw < 0 {
        return Err(std::io::Error::last_os_error());
    }
    let slave_owned = unsafe { OwnedFd::from_raw_fd(slave_raw) };
    set_winsize_raw(master_owned.as_raw_fd(), cols, rows)?;

    // Con margen: otro hilo puede abrir algún archivo justo antes de `fork`.
    let last_fd = highest_open_fd().saturating_add(64);

    // Toda la memoria está preparada arriba; entre `fork` y `execve` solo se llaman funciones async-signal-safe.
    let pid = unsafe { libc::fork() };
    if pid < 0 {
        return Err(std::io::Error::last_os_error());
    }

    if pid == 0 {
        let slave_fd = slave_owned.as_raw_fd();
        let master_fd = master_owned.as_raw_fd();
        unsafe {
            libc::close(master_fd);
            libc::setsid();
            libc::ioctl(slave_fd, libc::TIOCSCTTY as _, 0);

            libc::signal(libc::SIGINT, libc::SIG_DFL);
            libc::signal(libc::SIGQUIT, libc::SIG_DFL);
            libc::signal(libc::SIGTERM, libc::SIG_DFL);
            libc::signal(libc::SIGCHLD, libc::SIG_DFL);
            libc::signal(libc::SIGPIPE, libc::SIG_DFL);
            // Los hilos de Android bloquean señales y `execve` hereda ese bloqueo.
            let mut no_signals: libc::sigset_t = std::mem::zeroed();
            libc::sigemptyset(&mut no_signals);
            libc::sigprocmask(libc::SIG_SETMASK, &no_signals, std::ptr::null_mut());

            libc::dup2(slave_fd, libc::STDIN_FILENO);
            libc::dup2(slave_fd, libc::STDOUT_FILENO);
            libc::dup2(slave_fd, libc::STDERR_FILENO);
            // Lo que la app tenga abierto (bases de datos, sockets) no es asunto de la shell.
            for fd in libc::STDERR_FILENO + 1..=last_fd {
                libc::close(fd);
            }
            libc::chdir(c_cwd.as_ptr());
            libc::execve(c_prog.as_ptr(), c_argv_ptrs.as_ptr(), c_env_ptrs.as_ptr());
            libc::_exit(127);
        }
    }

    drop(slave_owned);
    set_fd_nonblock(master_owned.as_raw_fd())?;
    // SAFETY: `PtyMasterFd` posee un `OwnedFd` válido que no se cierra mientras exista `AsyncFd`.
    let async_master = unsafe { AsyncFd::register(PtyMasterFd(master_owned)) }?;

    Ok(SpawnedPty {
        pid: pid as u32,
        master: Arc::new(async_master),
    })
}

pub fn resize_pty(master: &AsyncFd<PtyMasterFd>, cols: u16, rows: u16) -> std::io::Result<()> {
    set_winsize_raw(master.get_ref().as_raw_fd(), cols, rows)
}

pub fn signal_pty(pid: u32, sig: i32) -> std::io::Result<()> {
    let pgid = -(pid as libc::pid_t);
    let rc = unsafe { libc::kill(pgid, sig) };
    if rc == 0 {
        return Ok(());
    }
    let rc_pid = unsafe { libc::kill(pid as libc::pid_t, sig) };
    if rc_pid == 0 {
        Ok(())
    } else {
        Err(std::io::Error::last_os_error())
    }
}

pub async fn read_pty_chunk(
    master: &AsyncFd<PtyMasterFd>,
    buf: &mut [u8],
) -> std::io::Result<usize> {
    loop {
        let mut guard = master.readable().await?;
        match guard.try_io(|inner| {
            let fd = inner.get_ref().as_raw_fd();
            let n = unsafe { libc::read(fd, buf.as_mut_ptr() as *mut libc::c_void, buf.len()) };
            if n < 0 {
                let err = std::io::Error::last_os_error();
                if err.raw_os_error() == Some(libc::EIO) {
                    // Linux/Bionic devuelve EIO en el master cuando todos los FDs slave cierran (EOF).
                    return Ok(0);
                }
                Err(err)
            } else {
                Ok(n as usize)
            }
        }) {
            Ok(result) => return result,
            Err(_would_block) => continue,
        }
    }
}

pub async fn write_pty_all(master: &AsyncFd<PtyMasterFd>, mut data: &[u8]) -> std::io::Result<()> {
    while !data.is_empty() {
        let mut guard = master.writable().await?;
        match guard.try_io(|inner| {
            let fd = inner.get_ref().as_raw_fd();
            let n = unsafe { libc::write(fd, data.as_ptr() as *const libc::c_void, data.len()) };
            if n < 0 {
                Err(std::io::Error::last_os_error())
            } else {
                Ok(n as usize)
            }
        }) {
            Ok(Ok(0)) => {
                return Err(std::io::Error::new(
                    std::io::ErrorKind::WriteZero,
                    t!("write devolvió 0 bytes hacia PTY"),
                ));
            }
            Ok(Ok(written)) => data = &data[written..],
            Ok(Err(e)) => return Err(e),
            Err(_would_block) => continue,
        }
    }
    Ok(())
}

pub async fn wait_pty_exit(pid: u32) -> i32 {
    tokio::task::spawn_blocking(move || {
        let target = pid as libc::pid_t;
        let mut status: libc::c_int = 0;
        loop {
            let waited = unsafe { libc::waitpid(target, &mut status, 0) };
            if waited < 0 {
                let err = std::io::Error::last_os_error();
                if err.kind() == std::io::ErrorKind::Interrupted {
                    continue;
                }
                return -1;
            }
            if libc::WIFEXITED(status) {
                return libc::WEXITSTATUS(status);
            }
            if libc::WIFSIGNALED(status) {
                return 128 + libc::WTERMSIG(status);
            }
            return -1;
        }
    })
    .await
    .unwrap_or(-1)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use std::os::unix::fs::PermissionsExt;

    #[test]
    fn scripts_whose_interpreter_is_elsewhere_still_run() {
        let dir = tempfile::tempdir().unwrap();
        let script = |name: &str, text: &str| {
            let path = dir.path().join(name);
            fs::write(&path, text).unwrap();
            fs::set_permissions(&path, fs::Permissions::from_mode(0o755)).unwrap();
            path.to_string_lossy().into_owned()
        };
        let path_env = format!("{}:/usr/bin:/bin", dir.path().display());
        let missing = |cmd: &str| missing_interpreter(cmd, Some(&path_env));

        let env = script("env", "#!/bin/sh\n");
        let server = script("servidor", "#! /no/existe/env node --quiet\r\nhola");
        assert_eq!(missing("servidor"), Some((env.into(), vec!["node --quiet".into(), server])));
        let plain = script("sin-argumento", "#!/no/existe/sh\n");
        assert_eq!(missing(&plain).unwrap().1, [plain.clone()]);

        script("normal", "#!/bin/sh\n");
        script("binario", "\u{7f}ELF");
        script("sin-remedio", "#!/no/existe/tampoco-aqui\n");
        for cmd in ["normal", "binario", "sin-remedio", "no-instalado"] {
            assert_eq!(missing(cmd), None, "{cmd}");
        }
    }
}
