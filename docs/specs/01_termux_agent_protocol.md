# Especificación Bloque A: Protocolo y Seguridad de `valcode-agent` (Termux Nativo)

Esta especificación define la arquitectura, seguridad, protocolo binario multiplexado y ciclo de vida del puente entre **ValCode** (app Android `dev.valcode.ide`) y **`valcode-agent`** (daemon nativo ARM64 ejecutado dentro de **Termux**, con 0% PRoot).

---

## 1. Perfil del Binario `valcode-agent`

- **Crate:** `rust/crates/termux-agent`
- **Target principal:** `aarch64-linux-android` (compilación estática/bionic con `NDK 28.2.13676358`, `opt-level = 3`, `lto = "thin"`, `strip = "symbols"`).
- **Tamaño objetivo:** ~2.5–4.0 MB en disco (`~/.local/bin/valcode-agent` dentro de Termux).
- **Runtime:** `tokio` multi-thread reducido (`worker_threads = 2`, suficiente para I/O por `epoll`), `rmp-serde` (MessagePack), `hmac`/`sha2` (autenticación), `nix`/`libc` (`openpty`, `setsid`, `waitpid`), `notify` (watcher de archivos).
- **Dependencias en runtime dentro de Termux:** **Ninguna** (cero Python, cero Node.js, cero librerías compartidas no estándar).
- **Consumo de RAM en reposo:** **~4–8 MB RSS**.

---

## 2. Permisos Android, Asistente Inicial y Arranque Automático

### 2.1 Configuración en `AndroidManifest.xml`
ValCode declara:
```xml
<uses-permission android:name="com.termux.permission.RUN_COMMAND" />

<queries>
    <package android:name="com.termux" />
</queries>
```

### 2.2 Asistente Guiado de 1 Sola Vez (Setup Wizard)
Si el usuario quiere habilitar la terminal nativa, compiladores y LSPs en Termux, ValCode muestra un asistente de 3 pasos verificables:
1. **Detectar Termux:** Comprueba mediante `PackageManager` que `com.termux` esté instalado (preferiblemente versión GitHub / F-Droid >= 0.118).
2. **Instalar `valcode-agent` y habilitar `allow-external-apps`:**
   - ValCode expone el binario `valcode-agent` empaquetado (o descarga por HTTPS / copia desde assets) y copia al portapapeles un comando único idempotente para pegar una sola vez en Termux:
     - Añade `allow-external-apps=true` en `~/.termux/termux.properties` y ejecuta `termux-reload-settings`.
     - Instala el binario ejecutable en `~/.local/bin/valcode-agent` (`chmod 700`).
3. **Permiso y Batería HyperOS:**
   - Solicita en runtime el permiso `com.termux.permission.RUN_COMMAND`.
   - Muestra acceso directo a Ajustes de batería de HyperOS recomendando **"Sin restricciones"** para Termux y ValCode.

### 2.3 Arranque Normal sin Intervención del Usuario
En usos posteriores, al abrir un proyecto en Termux o presionar `Ctrl+\``:
- ValCode elige un puerto libre de `127.0.0.1` (`ServerSocket(0)`) y construye un `Intent` explícito hacia `com.termux/com.termux.app.RunCommandService` con acción `com.termux.RUN_COMMAND`:
  - `com.termux.RUN_COMMAND_PATH`: `/data/data/com.termux/files/usr/bin/bash`, con `-lc <script>`
  - `com.termux.RUN_COMMAND_WORKDIR`: `/data/data/com.termux/files/home`
  - `com.termux.RUN_COMMAND_BACKGROUND`: `true`
  - `com.termux.RUN_COMMAND_PENDING_INTENT`: `PendingIntent` explícito hacia `TermuxResultReceiver` (`FLAG_MUTABLE` en Android 12+). Su `requestCode` parte de un valor aleatorio por proceso: Termux lo guarda hasta que el agente termina, y reusarlo tras reiniciar ValCode mezclaría resultados.
- El script:
  1. Si el binario instalado no coincide (SHA-256) con el que trae el APK, lo actualiza desde el servidor HTTP efímero de loopback de ValCode (o la copia en almacenamiento compartido), verifica el hash y lo reemplaza con `mv` atómico.
  2. Ejecuta `exec valcode-agent --stdin-auth --port <P> --idle-timeout 300 <<< '<token_hex>'`. Con `exec`, bash se convierte en el agente (mismo PID que vigila Termux), y el token, que venía en los argumentos de bash, deja de estar en `/proc/<pid>/cmdline`. La here-string llega por una tubería, no por un archivo temporal.
- **El agente NO usa `--daemon`.** Queda como tarea en segundo plano de Termux mientras vive. Eso mantiene activo el servicio en primer plano de Termux (la notificación «1 task»), y con él el proceso: un daemon desprendido dejaba a Termux sin tareas, Android/HyperOS lo marcaba como «en caché» y lo congelaba o mataba con el agente dentro (causa de las desconexiones).
- ValCode no espera al `PendingIntent` (que llega cuando el agente **termina**): intenta conectar y autenticar en `127.0.0.1:P` cada 100–250 ms durante 15 s. Si el resultado llega antes, el agente salió pronto (falta el binario, permiso, puerto ocupado → se reintenta una vez con otro puerto).
- `--daemon` se conserva en el binario para lanzamientos manuales.

---

## 3. Seguridad y Handshake de Sesión

```mermaid
sequenceDiagram
    participant App as ValCode App
    participant TermuxSvc as Termux RunCommandService
    participant Agent as valcode-agent ARM64

    App->>App: Generar session_token 256-bit OsRng
    App->>TermuxSvc: RUN_COMMAND + STDIN session_token + PendingIntent explícito
    TermuxSvc->>Agent: Iniciar proceso con token en STDIN
    Agent->>Agent: Leer token de STDIN, bind TCP 127.0.0.1:0, detach daemon
    Agent-->>TermuxSvc: stdout JSON port/pid/proto y exit 0 del launcher
    TermuxSvc-->>App: PendingIntent result bundle con port y pid
    App->>Agent: TCP connect 127.0.0.1:port
    Agent->>App: Control Frame ServerChallenge con server_nonce 256-bit
    App->>Agent: Control Frame ClientAuth con client_nonce y HMAC-SHA256
    Agent->>Agent: Verificar HMAC en tiempo constante, timeout 2s
    Agent-->>App: Control Frame ServerAuthOk con agent_version, uid, home_dir, capabilities
    Note over App,Agent: Canal autenticado listo; multiplexación PTY / FS / LSP activa
```

### Garantías de Seguridad
1. **Exclusivo Loopback:** `valcode-agent` solo hace `bind()` a `127.0.0.1:0` (nunca `0.0.0.0` ni interfaces Wi-Fi).
2. **Cero secretos en `/proc/cmdline` o archivos legibles:** El `session_token` viaja únicamente por `RUN_COMMAND_STDIN` y vive en memoria del proceso. Nunca se pasa como argumento CLI ni se escribe en disco.
3. **Reto-Respuesta Mutuo (HMAC-SHA256):**
   - Previene que el token viaje en texto plano por loopback y evita que otra app local que escanee puertos de `127.0.0.1` pueda usurpar la sesión.
   - Si una conexión entrante no completa `ClientAuth` válido en **2,000 ms**, el socket se cierra inmediatamente (`fail-closed`).
   - **Rate-limiting:** Tras **5** intentos fallidos consecutivos de autenticación en 30 segundos, `valcode-agent` aplica cooldown de 10 segundos y registra alerta de seguridad en memoria.
4. **Aislamiento de sesión único:** En cada conexión autenticada válida, cualquier conexión anterior huérfana de sesión anterior se reemplaza limpiamente tras validar el mismo `session_token` (permitiendo reconexiones rápidas tras suspensión de HyperOS).

---

## 4. Protocolo Binario Multiplexado (`core-protocol`)

Todas las operaciones (varios PTYs, múltiples LSPs, lectura de archivos y watchers) comparten **una sola conexión TCP loopback persistente** para minimizar syscalls y wakeups de batería.

### 4.1 Encabezado de Frame (12 bytes fijos, Big-Endian)

```text
 0                   1                   2                   3
 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|     Magic = 0x5643 ("VC")     |  Version (1)  | FrameType (1B)|
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                        ChannelId (u32)                        |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                       PayloadLen (u32)                        |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                  Payload (0 .. 16 MiB max) ...                |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
```

| Campo | Tamaño | Descripción |
| :--- | :--- | :--- |
| `magic` | 2 bytes | `0x56, 0x43` (`"VC"`). Desconexión inmediata ante valor inválido. |
| `version` | 1 byte | `1` (versión del protocolo). |
| `frame_type` | 1 byte | `0x01` `Control`, `0x02` `RpcReq`, `0x03` `RpcRes`, `0x04` `RpcEvent`, `0x05` `StreamData`, `0x06` `StreamClose`. |
| `channel_id` | 4 bytes (`u32`) | `0` para control/RPC global; `>= 1` para flujos multiplexados (PTY, LSP `stdio`, transferencias grandes de archivos). |
| `payload_len` | 4 bytes (`u32`) | Longitud del payload en bytes. Límite duro: **`16 * 1024 * 1024` (16 MiB)** por frame para prevenir OOM. |

### 4.2 Serialización Híbrida (Cero Base64 en Streams)
- **Frames `Control`, `RpcReq`, `RpcRes`, `RpcEvent`:** Serializados con **MessagePack (`rmp-serde`)**, mucho más compacto y rápido de parsear que JSON. Cada `RpcReq` / `RpcRes` incluye `req_id: u64`, `method: String` y `params`/`result` o `error { code, message }`.
- **Frames `StreamData`:** **Bytes crudos sin codificación adicional** (cero sobrecarga de Base64 o JSON escaping). Los datos de salida ANSI del PTY, contenido de archivos grandes y mensajes JSON-RPC de servidores LSP fluyen directamente al canal `channel_id` correspondiente.
- **Control de Flujo (Backpressure):** Los canales `StreamData` emplean canales `tokio::sync::mpsc` acotados (ej. 64 frames en vuelo) para que un `cat` masivo en la terminal no sature la RAM de ValCode.

### 4.3 Catálogo Completo de Métodos RPC

| Namespace | Método / Evento | Parámetros / Respuesta Clave | Propósito |
| :--- | :--- | :--- | :--- |
| `sys` | `sys.ping` / `sys.pong` | `{ ts_ms }` | Heartbeat y medición de latencia RTT |
| `sys` | `sys.env_info` | `{ home, prefix, path, shell, arch, ram_mb }` | Descubrir entorno Termux disponible |
| `sys` | `sys.shutdown` | `{ reason }` | Cierre limpio inmediato del agente |
| `fs` | `fs.list_dir` | `{ path, show_hidden }` → `Vec<DirEntryMeta>` | Listado rápido para el Explorer |
| `fs` | `fs.stat` | `{ path }` → `{ size, mtime_ns, is_dir, is_symlink, readonly }` | Metadatos POSIX sin leer contenido |
| `fs` | `fs.read_chunk` | `{ path, offset, max_bytes }` → `{ bytes, eof, total_size, mtime_ns }` | Lectura directa/por bloques |
| `fs` | `fs.write_atomic` | `{ path, expected_mtime_ns?, bytes }` → `{ new_mtime_ns }` | Escritura atómica vía archivo temporal + `fsync` + `rename` |
| `fs` | `fs.mkdir` / `fs.delete` / `fs.rename` | `{ path, ... }` | Operaciones estándar del árbol de archivos |
| `fs` | `fs.watch_start` / `fs.watch_stop` | `{ root_path, watch_id }` → emite `fs.watch_event` | Notificación de cambios externos (ej. `git checkout`) |
| `fs` | `fs.search_grep` | `{ root, query, regex, case_sensitive, max_results }` | Búsqueda `grep-searcher` ejecutada **localmente dentro de Termux** (envía solo coincidencias) |
| `pty` | `pty.spawn` | `{ cmd?, cwd, env, cols, rows }` → `{ channel_id, pid }` | Crea PTY real (`openpty`); I/O vía `StreamData(channel_id)` |
| `pty` | `pty.resize` | `{ channel_id, cols, rows }` | Envía `TIOCSWINSZ` al cambiar tamaño del panel |
| `pty` | `pty.signal` | `{ channel_id, sig }` → evento `pty.exit { channel_id, code }` | Enviar `SIGINT`/`SIGTERM`/`SIGKILL` |
| `pty` | `pty.list` | `()` → `Vec<{ channel_id, pid, exit_code?, end_seq }>` | Terminales que siguen en el agente (vivas o con salida sin entregar) |
| `pty` | `pty.attach` | `{ channel_id, from_seq }` → `{ resumed_from_seq, gap }` | Reengancha una terminal tras reconectar y reenvía la salida desde `from_seq`; `gap = true` si parte se descartó del anillo |
| `lsp` | `lsp.spawn` | `{ cmd, args, cwd, env }` → `{ channel_id, pid }` | Inicia servidor LSP; `stdin`/`stdout` viajan crudos en `StreamData(channel_id)` |
| `lsp` | `lsp.kill` | `{ channel_id }` → evento `lsp.stderr` / `lsp.exit` | Terminación limpia de servidores LSP |
| `proc` | `proc.exec_oneshot` | `{ cmd, args, cwd, timeout_ms }` → `{ exit_code, stdout, stderr }` | Ejecutar comandos cortos (`git status`, `git diff`, formateadores) |
| `proc` | `proc.which_check` | `{ binaries: Vec<String> }` → `Map<String, Option<String>>` | Auto-detectar compiladores y LSPs instalados en `$PATH` de Termux |

---

## 5. Resiliencia HyperOS, Reconexión y Ciclo de Vida Energético

```mermaid
stateDiagram-v2
    [*] --> Disconnected
    Disconnected --> Launching: Usuario abre proyecto Termux o Terminal
    Launching --> Authenticating: PendingIntent devuelve port
    Launching --> DegradedLocal: Termux no instalado o sin permiso
    Authenticating --> Connected: ServerAuthOk recibido
    Authenticating --> Disconnected: Timeout o fallo HMAC
    Connected --> Reconnecting: Socket EOF o fallo heartbeat
    Reconnecting --> Connected: Mismo agente; pty.attach reenvía lo perdido
    Reconnecting --> Launching: Agente muerto, re-lanzar vía RUN_COMMAND
    Connected --> Disconnected: App cerrada o idle-timeout expirado
```

### Reglas de Energía y Resiliencia
1. **Sin sondeo:** la app no consulta cada X ms si hay salida. El núcleo Rust despierta al hilo lector de terminales cuando llega un frame (`pty_wait_output`). Las actualizaciones de UI se agrupan a ≤60 por segundo.
2. **Heartbeat:** con ValCode en primer plano, si pasan **15 s** sin tráfico se envía `sys.ping` con plazo de 3 s: un agente congelado acepta TCP pero no contesta, y eso también cuenta como caída. En `onStop()` el lector se detiene; en `onResume()` se hace un ping de 2,5 s.
3. **Terminales que sobreviven a la desconexión:** cada PTY guarda sus últimos **512 KiB** de salida en un anillo con secuencia absoluta. Al caer la conexión el PTY **no** se mata: queda huérfano. La salida sigue acumulándose y se reengancha con `pty.attach` (como `tmux attach`). Los LSP y los `fs.watch` sí mueren con su conexión: el núcleo los vuelve a abrir.
4. **Reconexión automática:** ante EOF, fallo de heartbeat o fallo al escribir, ValCode reconecta al mismo puerto con el token en RAM (backoff `0, 250 ms, 750 ms, 1,5 s`) y reengancha cada pestaña desde el último byte recibido. Si el agente ya no existe, relanza vía `RUN_COMMAND` y abre una shell nueva; las pestañas anteriores quedan cerradas pero conservan su historial.
5. **Auto-apagado:** sin cliente conectado, el agente termina tras `--idle-timeout` (300 s) si no le quedan PTYs vivas, o tras `--orphan-timeout` (por defecto 30 min, nunca menos que el idle) si las tiene. Al terminar envía `SIGHUP` a sus shells.
6. **Cierre de pestaña:** `SIGHUP` (bash interactivo ignora `SIGTERM`) y `SIGKILL` a los 3 s si sigue vivo.
7. **Escrituras sin bloqueo de cabeza de línea:** la entrada a un PTY/LSP pasa por una cola con su propio escritor; un programa que no lee su stdin ya no congela las RPC de la conexión.

---

## 6. Abstracción `RuntimeBackend` en Rust

Todo el núcleo del IDE (`core-lsp`, `core-search`, `core-git`, terminal y explorador remoto) se comunica a través de este trait en `core-protocol`, permitiendo múltiples backends sin cambiar la lógica superior ni la UI:

```rust
#[async_trait::async_trait]
pub trait RuntimeBackend: Send + Sync {
    fn backend_id(&self) -> &'static str;
    fn capabilities(&self) -> BackendCapabilities;

    async fn list_dir(&self, path: &str, show_hidden: bool) -> Result<Vec<DirEntryMeta>, BackendError>;
    async fn read_file(&self, path: &str) -> Result<FileSnapshot, BackendError>;
    async fn write_file_atomic(&self, path: &str, expected_mtime_ns: Option<u64>, data: &[u8]) -> Result<u64, BackendError>;

    async fn spawn_pty(&self, spec: PtySpawnSpec) -> Result<Box<dyn PtyChannel>, BackendError>;
    async fn spawn_lsp(&self, spec: ProcessSpawnSpec) -> Result<Box<dyn ByteDuplexChannel>, BackendError>;
    async fn exec_oneshot(&self, spec: OneshotSpec) -> Result<OneshotOutput, BackendError>;
    async fn grep_search(&self, req: GrepSearchReq) -> Result<Vec<GrepFileMatch>, BackendError>;
}
```

Implementaciones previstas:
- **`TermuxAgentBackend` (Principal — Fase 2):** Usa `valcode-agent` sobre loopback TCP.
- **`LocalAndroidBackend` (Siempre activo — Fase 1):** Acceso POSIX local para `/sdcard` y almacenamiento interno de la app (sin PTY/LSP externo).
- **`SshRemoteBackend` (Extensión futura):** Reutiliza exactamente el mismo `RuntimeBackend` sobre sesión SSH para programar en servidores remotos o PC.
