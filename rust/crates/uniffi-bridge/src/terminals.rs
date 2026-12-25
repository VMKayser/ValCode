//! Terminales abiertas en la app: el emulador de cada pestaña y, en la terminal integrada, el
//! proceso de la shell. Las de Termux reciben su salida por `valcode-agent`.

use core_l10n::t;
use core_protocol::OutputSignal;
use core_pty::{read_pty_chunk, resize_pty, signal_pty, spawn_pty, wait_pty_exit, write_pty_all, PtyMasterFd};
use core_syntax::WorkbenchThemeColors;
use core_terminal::Terminal;
use std::collections::{BTreeMap, HashMap};
use std::fs;
use std::io;
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Duration;
use tokio::io::unix::AsyncFd;
use tokio::runtime::Runtime;
use tokio::sync::mpsc;
use tokio::time::{sleep_until, Instant};

/// Los canales locales empiezan aquí: el agente numera los suyos desde menos de 0x4000_0000.
const FIRST_LOCAL_CHANNEL: u32 = 0x7000_0000;
const HISTORY_LINES: usize = 2000;
const READ_CHUNK_BYTES: usize = 64 * 1024;
/// Escrituras en espera si el programa no lee su entrada.
const INPUT_QUEUE: usize = 256;
/// Tras salir la shell, tiempo para recoger lo último que escribió. Un proceso en segundo plano
/// puede heredar la terminal y no cerrarla nunca.
const DRAIN_AFTER_EXIT: Duration = Duration::from_millis(300);
const KILL_GRACE: Duration = Duration::from_secs(2);
const ANDROID_SHELL: &str = "/system/bin/sh";
const SHELL_RC: &str = include_str!("mkshrc.sh");

pub(crate) struct LocalShellSpec<'a> {
    pub home: &'a str,
    pub tmp_dir: &'a str,
    pub cwd: Option<&'a str>,
    pub cols: u16,
    pub rows: u16,
}

struct LocalShell {
    pid: u32,
    master: Arc<AsyncFd<PtyMasterFd>>,
    input: mpsc::Sender<Vec<u8>>,
    /// Ya se recogió con `waitpid`: su PID puede pertenecer a otro proceso.
    reaped: AtomicBool,
    exit_code: Mutex<Option<i32>>,
}

pub(crate) struct TerminalSession {
    screen: Mutex<Terminal>,
    shell: Option<LocalShell>,
}

impl TerminalSession {
    pub fn screen(&self) -> MutexGuard<'_, Terminal> {
        self.screen.lock().unwrap_or_else(|p| p.into_inner())
    }

    pub fn is_local(&self) -> bool {
        self.shell.is_some()
    }

    pub fn exit_code(&self) -> Option<i32> {
        let shell = self.shell.as_ref()?;
        *shell.exit_code.lock().unwrap_or_else(|p| p.into_inner())
    }

    /// Procesa salida del programa y devuelve lo que la terminal debe contestarle.
    pub fn feed(&self, bytes: &[u8]) -> Vec<u8> {
        let mut screen = self.screen();
        screen.feed(bytes);
        screen.take_responses()
    }

    pub fn resize(&self, cols: u16, rows: u16) -> io::Result<()> {
        self.screen().resize(cols.into(), rows.into());
        match &self.shell {
            Some(shell) => resize_pty(&shell.master, cols, rows),
            None => Ok(()),
        }
    }

    /// Escribe en la shell integrada sin esperar a que lea.
    pub fn write(&self, data: Vec<u8>) -> Result<(), &'static str> {
        let shell = self.shell.as_ref().ok_or(t!("la terminal no es local"))?;
        shell.input.try_send(data).map_err(|e| match e {
            mpsc::error::TrySendError::Full(_) => t!("el programa no está leyendo su entrada"),
            mpsc::error::TrySendError::Closed(_) => t!("la shell ya terminó"),
        })
    }

    fn signal(&self, signal: i32) {
        if let Some(shell) = self.shell.as_ref().filter(|s| !s.reaped.load(Ordering::Acquire)) {
            let _ = signal_pty(shell.pid, signal);
        }
    }
}

pub(crate) struct TerminalHub {
    sessions: Mutex<HashMap<u32, Arc<TerminalSession>>>,
    next_local: AtomicU32,
    signal: Arc<OutputSignal>,
    /// El texto y el fondo del tema en uso.
    theme: Mutex<(u32, u32)>,
}

impl TerminalHub {
    pub fn new(signal: Arc<OutputSignal>) -> Self {
        TerminalHub { sessions: Mutex::default(), next_local: AtomicU32::new(FIRST_LOCAL_CHANNEL), signal, theme: Mutex::default() }
    }

    /// Lo aplica a las terminales abiertas y a las que se abran.
    pub fn set_theme(&self, colors: &WorkbenchThemeColors) {
        let (fg, bg) = (colors.terminal_fg, colors.terminal_bg);
        *self.theme.lock().unwrap_or_else(|p| p.into_inner()) = (fg, bg);
        for session in self.sessions().values() {
            session.screen().set_theme(fg, bg);
        }
    }

    fn new_screen(&self, cols: u16, rows: u16) -> Mutex<Terminal> {
        let mut screen = Terminal::new(cols.into(), rows.into(), HISTORY_LINES);
        let (fg, bg) = *self.theme.lock().unwrap_or_else(|p| p.into_inner());
        screen.set_theme(fg, bg);
        Mutex::new(screen)
    }

    fn sessions(&self) -> MutexGuard<'_, HashMap<u32, Arc<TerminalSession>>> {
        self.sessions.lock().unwrap_or_else(|p| p.into_inner())
    }

    pub fn get(&self, channel_id: u32) -> Option<Arc<TerminalSession>> {
        self.sessions().get(&channel_id).cloned()
    }

    /// Pantalla para un PTY que vive en Termux.
    pub fn add_remote(&self, channel_id: u32, cols: u16, rows: u16) {
        let screen = self.new_screen(cols, rows);
        self.sessions().insert(channel_id, Arc::new(TerminalSession { screen, shell: None }));
    }

    /// Olvida las pantallas de Termux al cortar la conexión con el agente.
    pub fn forget_remote(&self) {
        self.sessions().retain(|_, session| session.is_local());
    }

    /// Abre la shell del sistema como proceso de la propia app. Devuelve `(canal, pid, carpeta)`.
    pub fn open_local(&self, runtime: &Runtime, spec: &LocalShellSpec) -> io::Result<(u32, u32, String)> {
        let rc = prepare_home(spec.home)?;
        let program = [ANDROID_SHELL, "/bin/sh"]
            .into_iter()
            .find(|p| Path::new(p).exists())
            .ok_or_else(|| io::Error::new(io::ErrorKind::NotFound, t!("este equipo no tiene /system/bin/sh")))?;
        let mut env = BTreeMap::from(
            [
                ("HOME", spec.home),
                ("TMPDIR", spec.tmp_dir),
                ("SHELL", program),
                ("TERM", "xterm-256color"),
                ("COLORTERM", "truecolor"),
                ("TERM_PROGRAM", "ValCode"),
            ]
            .map(|(k, v)| (k.to_string(), v.to_string())),
        );
        if program == ANDROID_SHELL {
            env.insert("ENV".into(), rc);
        }
        // Una carpeta sin permiso dejaría la shell en un sitio donde ni siquiera funciona `ls`.
        let cwd = spec.cwd.filter(|dir| fs::read_dir(dir).is_ok()).unwrap_or(spec.home);

        let _context = runtime.enter();
        let pty = spawn_pty(Some(program), &[], cwd, &env, spec.cols, spec.rows)?;
        let (input, input_rx) = mpsc::channel(INPUT_QUEUE);
        let session = Arc::new(TerminalSession {
            screen: self.new_screen(spec.cols, spec.rows),
            shell: Some(LocalShell {
                pid: pty.pid,
                master: Arc::clone(&pty.master),
                input,
                reaped: AtomicBool::new(false),
                exit_code: Mutex::new(None),
            }),
        });
        let channel_id = self.next_local.fetch_add(1, Ordering::Relaxed);
        self.sessions().insert(channel_id, Arc::clone(&session));

        runtime.spawn(write_input(Arc::clone(&pty.master), input_rx));
        runtime.spawn(read_output(pty.pid, pty.master, session, Arc::clone(&self.signal)));
        Ok((channel_id, pty.pid, cwd.to_string()))
    }

    /// Cierra la pestaña como una terminal normal: SIGHUP y, si la shell lo ignora, SIGKILL.
    pub fn close(&self, runtime: &Runtime, channel_id: u32) {
        let Some(session) = self.sessions().remove(&channel_id) else { return };
        if session.is_local() {
            session.signal(libc::SIGHUP);
            runtime.spawn(async move {
                tokio::time::sleep(KILL_GRACE).await;
                session.signal(libc::SIGKILL);
            });
        }
    }
}

impl Drop for TerminalHub {
    fn drop(&mut self) {
        for session in self.sessions().values() {
            session.signal(libc::SIGKILL);
        }
    }
}

async fn write_input(master: Arc<AsyncFd<PtyMasterFd>>, mut input: mpsc::Receiver<Vec<u8>>) {
    while let Some(data) = input.recv().await {
        if write_pty_all(&master, &data).await.is_err() {
            break;
        }
    }
}

async fn read_output(
    pid: u32,
    master: Arc<AsyncFd<PtyMasterFd>>,
    session: Arc<TerminalSession>,
    signal: Arc<OutputSignal>,
) {
    let Some(shell) = session.shell.as_ref() else { return };
    let mut buf = vec![0u8; READ_CHUNK_BYTES];
    let mut waiting = std::pin::pin!(wait_pty_exit(pid));
    let mut exited: Option<(i32, Instant)> = None;
    loop {
        let drain_until = exited.map_or_else(Instant::now, |(_, at)| at + DRAIN_AFTER_EXIT);
        tokio::select! {
            read = read_pty_chunk(&master, &mut buf) => match read {
                Ok(n) if n > 0 => {
                    let reply = session.feed(&buf[..n]);
                    if !reply.is_empty() {
                        let _ = session.write(reply);
                    }
                    signal.notify();
                }
                _ => break,
            },
            code = &mut waiting, if exited.is_none() => {
                shell.reaped.store(true, Ordering::Release);
                exited = Some((code, Instant::now()));
            }
            _ = sleep_until(drain_until), if exited.is_some() => break,
        }
    }
    let code = match exited {
        Some((code, _)) => code,
        None => {
            let code = waiting.await;
            shell.reaped.store(true, Ordering::Release);
            code
        }
    };
    *shell.exit_code.lock().unwrap_or_else(|p| p.into_inner()) = Some(code);
    signal.notify();
}

/// Crea la carpeta personal y su archivo de arranque la primera vez. Devuelve la ruta del archivo.
fn prepare_home(home: &str) -> io::Result<String> {
    fs::create_dir_all(home)?;
    let rc = Path::new(home).join(".mkshrc");
    if !rc.exists() {
        fs::write(&rc, SHELL_RC)?;
    }
    Ok(rc.to_string_lossy().into_owned())
}
