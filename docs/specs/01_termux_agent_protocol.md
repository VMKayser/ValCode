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
- ValCode construye un `Intent` explícito hacia `com.termux/com.termux.app.RunCommandService` con acción `com.termux.RUN_COMMAND`:
  - `com.termux.RUN_COMMAND_PATH`: `/data/data/com.termux/files/usr/bin/bash` (o directo `~/.local/bin/valcode-agent`)
  - `com.termux.RUN_COMMAND_ARGUMENTS`: `["--daemon", "--stdin-auth", "--idle-timeout", "300"]`
  - `com.termux.RUN_COMMAND_WORKDIR`: `/data/data/com.termux/files/home`
  - `com.termux.RUN_COMMAND_BACKGROUND`: `true`
  - `com.termux.RUN_COMMAND_STDIN`: `<session_token_hex>\n`
  - `com.termux.RUN_COMMAND_PENDING_INTENT`: `PendingIntent` explícito (`Intent` dirigido a la clase receptora dentro de `dev.valcode.ide`, con `FLAG_MUTABLE` requerido en Android 14+ para que `RunCommandService` adjunte `EXTRA_PLUGIN_RESULT_BUNDLE`).
- El proceso lanzador de `valcode-agent` lee el token por `stdin`, limpia el buffer de memoria, enlaza el socket `127.0.0.1:0`, realiza `setsid()` / doble detach para quedar como daemon en segundo plano, imprime en `stdout` una sola línea JSON `{"port":49152,"pid":18420,"proto":1}` y sale con código `0`. Termux entrega ese resultado únicamente al `PendingIntent` privado de ValCode en ~50–120 ms.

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
    Reconnecting --> Authenticating: Reconexión directa al port en RAM exitosa
    Reconnecting --> Launching: Port caído, re-lanzar vía RUN_COMMAND
    Connected --> Disconnected: App cerrada o idle-timeout expirado
```

### Reglas de Energía y Resiliencia
1. **Heartbeat inteligente:** Cuando ValCode está en primer plano y conectado, envía `sys.ping` cada **15 segundos** (si no hubo tráfico en ese intervalo). Si pasa a segundo plano (`onStop()`), suspende el heartbeat activo y detiene el `fs.watch` para ahorrar batería.
2. **Reconexión transparente ante suspensión de HyperOS:** Si al volver a primer plano el socket cayó pero el proceso `valcode-agent` sigue vivo en `127.0.0.1:P`, ValCode reconecta directamente usando el `session_token` retenido en memoria (con backoff `200ms, 500ms, 1s, 2s`). Si el proceso fue reclamado por HyperOS, re-lanza vía `RUN_COMMAND` automáticamente y reanuda los LSPs activos según el estado de las pestañas abiertas.
3. **Auto-apagado por inactividad (`--idle-timeout 300`):** Si no hay conexión activa ni clientes conectados durante **5 minutos** (configurable), `valcode-agent` cierra limpiamente sus LSPs/PTYs huérfanos y finaliza (`0 MB` RAM, `0%` batería).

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
