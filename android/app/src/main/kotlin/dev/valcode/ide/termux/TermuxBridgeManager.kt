package dev.valcode.ide.termux

import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import dev.valcode.ide.l10n.L10n
import dev.valcode.ide.l10n.t
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.concurrent.thread

data class TermuxEnvironmentCheck(
    val termuxInstalled: Boolean,
    val termuxVersionName: String?,
    val hasRunCommandPermission: Boolean,
    val bundledAgentAvailable: Boolean,
    val setupCommandPreview: String?,
    val isValCodeBatteryUnrestricted: Boolean = true,
)

sealed interface AgentLaunchOutcome {
    data class Ready(val port: Int, val pid: Int, val version: String, val sessionHex: String) : AgentLaunchOutcome
    data class NeedsSetup(val reason: String, val installCommand: String) : AgentLaunchOutcome
    data class Failed(val reason: String) : AgentLaunchOutcome
}

object TermuxBridgeManager {
    private const val TAG = "ValCodeTermux"
    const val TERMUX_PACKAGE = "com.termux"
    const val TERMUX_RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
    const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
    const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"

    /** Un agente por ABI en `assets/bin/<abi>/`; se usa el primero que entienda este equipo. */
    fun agentAssetPath(
        supportedAbis: List<String> = Build.SUPPORTED_ABIS.toList(),
        bundledAbis: List<String>,
    ): String? = supportedAbis.firstOrNull { it in bundledAbis }?.let { "bin/$it/valcode-agent" }

    private fun openBundledAgent(context: Context): InputStream {
        val bundled = context.assets.list("bin").orEmpty().toList()
        val path = agentAssetPath(bundledAbis = bundled)
            ?: throw FileNotFoundException(
                t("Este APK no trae valcode-agent para {0}", Build.SUPPORTED_ABIS.joinToString()),
            )
        return context.assets.open(path)
    }

    private const val TERMUX_BASH = "/data/data/com.termux/files/usr/bin/bash"
    private const val TERMUX_TRUE = "/data/data/com.termux/files/usr/bin/true"
    private const val TERMUX_HOME = "/data/data/com.termux/files/home"
    private const val REMOTE_AGENT_BIN = "\$HOME/.local/bin/valcode-agent"
    private const val HTTP_SERVER_TTL_MS = 300_000L
    private const val LAUNCH_TIMEOUT_MS = 15_000L
    private const val AGENT_IDLE_TIMEOUT_SECS = 300
    private val SESSION_HEX_REGEX = Regex("^[0-9a-fA-F]{32,128}$")

    private val serverLock = Any()
    private val stageLock = Any()

    @Volatile
    private var agentStagedThisProcess = false

    @Volatile
    private var cachedAgentSha256: String? = null

    @Volatile
    private var activeServerSocket: ServerSocket? = null

    @Volatile
    private var activeServerToken: String = ""

    @Volatile
    private var serverDeadlineMs: Long = 0L

    fun inspectEnvironment(context: Context): TermuxEnvironmentCheck {
        val pkgInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    TERMUX_PACKAGE,
                    PackageManager.PackageInfoFlags.of(0L),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
            }
        }.getOrNull()

        val permissionGranted = ContextCompat.checkSelfPermission(
            context,
            PERMISSION_RUN_COMMAND,
        ) == PackageManager.PERMISSION_GRANTED

        val hasAsset = runCatching {
            openBundledAgent(context).use { true }
        }.getOrDefault(false)

        val batteryUnrestricted = runCatching {
            val pm = context.getSystemService(PowerManager::class.java)
            pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
        }.getOrDefault(true)

        Log.d(
            TAG,
            "inspectEnvironment installed=${pkgInfo != null} ver=${pkgInfo?.versionName} perm=$permissionGranted asset=$hasAsset batteryUnrestricted=$batteryUnrestricted",
        )

        return TermuxEnvironmentCheck(
            termuxInstalled = pkgInfo != null,
            termuxVersionName = pkgInfo?.versionName,
            hasRunCommandPermission = permissionGranted,
            bundledAgentAvailable = hasAsset,
            setupCommandPreview = null,
            isValCodeBatteryUnrestricted = batteryUnrestricted,
        )
    }

    /**
     * Inicia (o reutiliza si sigue activo) un microservidor HTTP loopback efímero (127.0.0.1)
     * más copia local en Android/media para que Termux instale `valcode-agent` offline incluso si
     * HyperOS congela ValCode en segundo plano tras unos segundos.
     */
    fun prepareOneShotInstallCommand(
        context: Context,
        forceNewPort: Boolean = false,
    ): String {
        val stagedFile = stageAgentBinary(context)

        @Suppress("DEPRECATION")
        val mediaDir = context.externalMediaDirs.firstOrNull()
        val sdcardFallback = mediaDir?.let { File(it, "valcode-agent").absolutePath }
        if (sdcardFallback != null) {
            runCatching {
                val mediaDest = File(sdcardFallback)
                mediaDest.parentFile?.mkdirs()
                stagedFile.copyTo(mediaDest, overwrite = true)
            }.onFailure { err ->
                Log.w(TAG, "No se pudo copiar valcode-agent a $sdcardFallback: ${err.message}")
            }
        }

        val (port, token) = ensureLocalAgentHttpServer(stagedFile, forceNewPort)
        Log.d(TAG, "prepareOneShotInstallCommand port=$port mediaFallback=${sdcardFallback ?: "none"}")

        return buildString {
            append("mkdir -p ~/.termux ~/.local/bin && ")
            append("{ grep -qE '^[[:space:]]*allow-external-apps[[:space:]]*=[[:space:]]*true' ~/.termux/termux.properties 2>/dev/null || ")
            append("printf '\\nallow-external-apps=true\\n' >> ~/.termux/termux.properties; } && ")
            append("(command -v termux-reload-settings >/dev/null 2>&1 && termux-reload-settings || true) && ")
            if (sdcardFallback != null) {
                append("(cp '$sdcardFallback' ~/.local/bin/valcode-agent 2>/dev/null || ")
                append("curl -fsSL --connect-timeout 2 --max-time 5 'http://127.0.0.1:$port/valcode-agent?t=$token' -o ~/.local/bin/valcode-agent) && ")
            } else {
                append("curl -fsSL --connect-timeout 2 --max-time 5 'http://127.0.0.1:$port/valcode-agent?t=$token' -o ~/.local/bin/valcode-agent && ")
            }
            append("chmod 700 ~/.local/bin/valcode-agent && ")
            append("~/.local/bin/valcode-agent --probe")
        }
    }

    fun copySetupCommandToClipboard(context: Context): String {
        val cmd = prepareOneShotInstallCommand(context)
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("ValCode Termux Setup", cmd))
        return cmd
    }

    fun openTermuxApp(context: Context): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(TERMUX_PACKAGE) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        return true
    }

    fun openTermuxAppInfo(context: Context) {
        val targetPkg = if (inspectEnvironment(context).termuxInstalled) TERMUX_PACKAGE else context.packageName
        val details = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", targetPkg, null),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(details) }.onFailure {
            val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(fallback) }
        }
    }

    fun openBatteryOptimizationSettings(context: Context) {
        openTermuxAppInfo(context)
    }

    /**
     * Lanza `valcode-agent` como tarea en segundo plano de Termux y espera a poder conectarse.
     *
     * A diferencia del antiguo modo `--daemon` (que se desligaba de Termux y salía), el agente
     * queda como tarea viva de `RunCommandService`. Así Termux mantiene su servicio en primer
     * plano mientras el agente existe y Android/HyperOS no congela ni mata su proceso al pasar a
     * segundo plano: esa congelación era la causa de terminales colgadas sin error visible.
     *
     * Como el resultado del `PendingIntent` solo llega cuando la tarea termina, el puerto lo
     * elige ValCode y se detecta que el agente está listo intentando conectar con [tryConnect]
     * (handshake HMAC mutuo: un proceso ajeno en ese puerto no puede hacerse pasar por él).
     * Si el resultado llega antes, el agente falló al arrancar y se explica por qué.
     *
     * Antes de arrancar, el script compara el SHA-256 del agente instalado en Termux con el del
     * APK y, si difieren (p. ej. tras actualizar ValCode), lo reemplaza de forma atómica.
     */
    fun launchAgentViaRunCommand(
        context: Context,
        sessionHex: String,
        tryConnect: (port: Int) -> Boolean,
    ): AgentLaunchOutcome {
        if (!SESSION_HEX_REGEX.matches(sessionHex)) {
            Log.e(TAG, "launchAgentViaRunCommand rechazado: sessionHex inválido")
            return AgentLaunchOutcome.Failed(t("Clave de sesión inválida generada localmente."))
        }

        val env = inspectEnvironment(context)
        if (!env.termuxInstalled) {
            return AgentLaunchOutcome.Failed(t("Termux (com.termux) no está instalado en este dispositivo."))
        }
        if (!env.hasRunCommandPermission) {
            return AgentLaunchOutcome.Failed(t("Falta el permiso com.termux.permission.RUN_COMMAND."))
        }

        var lastFailure: AgentLaunchOutcome = AgentLaunchOutcome.Failed(t("No se pudo iniciar valcode-agent."))
        repeat(2) { attempt ->
            val outcome = launchOnce(context, sessionHex, tryConnect)
            if (outcome !is AgentLaunchOutcome.Failed || !outcome.reason.contains(portInUseHint)) {
                return outcome
            }
            Log.w(TAG, "launchAgentViaRunCommand puerto ocupado (intento ${attempt + 1}); se elige otro")
            lastFailure = outcome
        }
        return lastFailure
    }

    /**
     * Pide a Termux que ejecute algo mínimo. HyperOS y otros congelan sus procesos a los pocos
     * segundos de dejar de verse: el agente sigue vivo, con sus terminales, pero no contesta hasta
     * que algo lo despierta.
     */
    fun wake(context: Context) {
        val intent = Intent().apply {
            component = ComponentName(TERMUX_PACKAGE, TERMUX_RUN_COMMAND_SERVICE)
            action = ACTION_RUN_COMMAND
            putExtra("com.termux.RUN_COMMAND_PATH", TERMUX_TRUE)
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }.onFailure { Log.w(TAG, "No se pudo despertar a Termux: ${it.message}") }
    }

    /** Como empieza el mensaje del agente cuando otro programa tiene el puerto. Habla el idioma de la app. */
    private val portInUseHint get() = t("No se pudo enlazar 127.0.0.1:{0}: {1}").substringBefore('{')

    private fun launchOnce(
        context: Context,
        sessionHex: String,
        tryConnect: (port: Int) -> Boolean,
    ): AgentLaunchOutcome {
        val port = runCatching {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        }.getOrElse { err ->
            return AgentLaunchOutcome.Failed(t("No hay puertos libres en 127.0.0.1: {0}", err.message))
        }
        val updateSource = runCatching { prepareAgentUpdateSource(context) }
            .onFailure { Log.w(TAG, "Sin fuente de actualización del agente: ${it.message}") }
            .getOrNull()

        val (execId, future) = TermuxResultReceiver.allocatePending()
        val resultIntent = Intent(context, TermuxResultReceiver::class.java).apply {
            putExtra(TermuxResultReceiver.EXTRA_EXECUTION_ID, execId)
        }
        val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val piFlags = PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag
        val pendingIntent = PendingIntent.getBroadcast(context, execId, resultIntent, piFlags)

        val script = buildLaunchScript(sessionHex, port, updateSource)
        val intent = Intent().apply {
            component = ComponentName(TERMUX_PACKAGE, TERMUX_RUN_COMMAND_SERVICE)
            action = ACTION_RUN_COMMAND
            putExtra("com.termux.RUN_COMMAND_PATH", TERMUX_BASH)
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", script))
            putExtra("com.termux.RUN_COMMAND_WORKDIR", TERMUX_HOME)
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            putExtra("com.termux.RUN_COMMAND_COMMAND_LABEL", "ValCode Agent")
            putExtra("com.termux.RUN_COMMAND_COMMAND_DESCRIPTION", t("Terminal, archivos y LSP para ValCode"))
            putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pendingIntent)
        }

        Log.i(TAG, "launchAgentViaRunCommand execId=$execId port=$port update=${updateSource != null}")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } catch (se: SecurityException) {
            TermuxResultReceiver.cancelPending(execId)
            Log.e(TAG, "launchAgentViaRunCommand SecurityException: ${se.message}")
            return AgentLaunchOutcome.Failed(
                t("Android rechazó el servicio Termux ({0}). Verifica el permiso RUN_COMMAND.", se.message ?: "SecurityException"),
            )
        } catch (t: Throwable) {
            TermuxResultReceiver.cancelPending(execId)
            Log.e(TAG, "launchAgentViaRunCommand Throwable: ${t.message}")
            return AgentLaunchOutcome.Failed(t("No se pudo iniciar RunCommandService: {0}", t.message))
        }

        val deadline = SystemClock.elapsedRealtime() + LAUNCH_TIMEOUT_MS
        var attempt = 0
        while (SystemClock.elapsedRealtime() < deadline) {
            if (future.isDone) {
                val result = runCatching { future.getNow(null) }.getOrNull()
                return interpretEarlyExit(context, execId, result)
            }
            if (runCatching { tryConnect(port) }.getOrDefault(false)) {
                // El resultado llegará cuando el agente termine; ya nadie lo espera.
                TermuxResultReceiver.cancelPending(execId)
                Log.i(TAG, "launchAgentViaRunCommand execId=$execId Ready port=$port tras ${attempt + 1} intentos")
                return AgentLaunchOutcome.Ready(port = port, pid = 0, version = "", sessionHex = sessionHex)
            }
            attempt++
            Thread.sleep(if (attempt < 20) 100L else 250L)
        }

        TermuxResultReceiver.cancelPending(execId)
        Log.w(TAG, "launchAgentViaRunCommand execId=$execId sin respuesta en ${LAUNCH_TIMEOUT_MS}ms")
        return AgentLaunchOutcome.NeedsSetup(
            reason = t("Termux no respondió a tiempo. Abre Termux, pega el comando de abajo (activa allow-external-apps=true e instala valcode-agent), y luego pulsa Conectar."),
            installCommand = prepareOneShotInstallCommand(context),
        )
    }

    private fun interpretEarlyExit(
        context: Context,
        execId: Int,
        result: TermuxCommandResult?,
    ): AgentLaunchOutcome {
        if (result == null) {
            return AgentLaunchOutcome.Failed(t("Termux canceló el arranque de valcode-agent."))
        }
        Log.w(TAG, "launch execId=$execId terminó antes de conectar exit=${result.exitCode} err=${result.errorMessage} stderr=${result.stderr.take(300)}")
        if (result.exitCode == 127 || result.stderr.contains("VALCODE_MISSING_AGENT")) {
            return AgentLaunchOutcome.NeedsSetup(
                reason = t("valcode-agent aún no está instalado dentro de Termux (~/.local/bin/valcode-agent)."),
                installCommand = prepareOneShotInstallCommand(context),
            )
        }
        if (!result.errorMessage.isNullOrBlank()) {
            return AgentLaunchOutcome.NeedsSetup(
                reason = t("Termux devolvió: {0}", result.errorMessage),
                installCommand = prepareOneShotInstallCommand(context),
            )
        }
        val detail = result.stderr.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("VALCODE_AGENT_UPDATED") }
            .joinToString(" · ")
            .ifBlank { result.stdout.trim() }
        return AgentLaunchOutcome.Failed(t("valcode-agent terminó al arrancar (exit={0}): {1}", result.exitCode, detail))
    }

    private data class AgentUpdateSource(
        val sha256: String,
        val httpPort: Int,
        val httpToken: String,
        val mediaCopyPath: String?,
    )

    /** Deja listo el binario del APK para que Termux lo descargue por loopback si hace falta. */
    private fun prepareAgentUpdateSource(context: Context): AgentUpdateSource? {
        val sha = bundledAgentSha256(context) ?: return null
        val staged = stageAgentBinary(context)
        @Suppress("DEPRECATION")
        val mediaCopy = context.externalMediaDirs.firstOrNull()?.let { dir ->
            runCatching {
                val dest = File(dir, "valcode-agent")
                if (dest.length() != staged.length()) {
                    dest.parentFile?.mkdirs()
                    staged.copyTo(dest, overwrite = true)
                }
                dest.absolutePath
            }.getOrNull()
        }
        val (httpPort, token) = ensureLocalAgentHttpServer(staged, forceNewPort = false)
        return AgentUpdateSource(sha, httpPort, token, mediaCopy)
    }

    /**
     * Script de arranque. Todo valor interpolado es controlado por ValCode (hex, dígitos o rutas
     * propias), y aun así se citan con comillas simples.
     */
    private fun buildLaunchScript(sessionHex: String, port: Int, update: AgentUpdateSource?): String =
        buildString {
            append("A=\"$REMOTE_AGENT_BIN\"; ")
            append("[ -x \"\$A\" ] || { echo VALCODE_MISSING_AGENT >&2; exit 127; }; ")
            if (update != null) {
                val url = "http://127.0.0.1:${update.httpPort}/valcode-agent?t=${update.httpToken}"
                append("W='${update.sha256}'; ")
                append("H=\$(sha256sum \"\$A\" 2>/dev/null | cut -d' ' -f1); ")
                append("if [ \"\$H\" != \"\$W\" ]; then ")
                append("T=\"\$A.new.\$\$\"; ")
                append("if curl -fsS --connect-timeout 2 --max-time 30 '$url' -o \"\$T\" </dev/null 2>/dev/null")
                if (update.mediaCopyPath != null) {
                    append(" || cp '${update.mediaCopyPath}' \"\$T\" 2>/dev/null")
                }
                append("; then ")
                append("if [ \"\$(sha256sum \"\$T\" | cut -d' ' -f1)\" = \"\$W\" ]; then ")
                append("chmod 700 \"\$T\" && mv -f \"\$T\" \"\$A\" && echo VALCODE_AGENT_UPDATED >&2; ")
                append("else rm -f \"\$T\"; echo 'VALCODE_UPDATE_BAD_HASH: se usa el agente instalado' >&2; fi; ")
                append("else rm -f \"\$T\"; echo 'VALCODE_UPDATE_FAILED: se usa el agente instalado' >&2; fi; ")
                append("fi; ")
            }
            // Sin --daemon: el agente queda como tarea viva de Termux (ver KDoc).
            // `exec` reemplaza a bash por el agente (mismo PID que sigue Termux), así el token,
            // que viaja en los argumentos de bash, no queda en /proc/<pid>/cmdline mientras el
            // agente vive. La here-string llega por una tubería (bash ≥ 5.1), no por disco.
            append("VALCODE_LANG=${L10n.language} exec \"\$A\" --stdin-auth --port $port --idle-timeout $AGENT_IDLE_TIMEOUT_SECS <<< '$sessionHex'")
        }

    private fun stageAgentBinary(context: Context): File {
        val outFile = File(context.filesDir, "bin/valcode-agent")
        synchronized(stageLock) {
            // Una vez por proceso basta: al actualizar el APK el proceso se reinicia.
            if (agentStagedThisProcess && outFile.isFile) return outFile
            outFile.parentFile?.mkdirs()
            openBundledAgent(context).use { input ->
                outFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            outFile.setExecutable(true, false)
            agentStagedThisProcess = true
        }
        return outFile
    }

    /** SHA-256 del `valcode-agent` incluido en el APK (se calcula una vez por proceso). */
    fun bundledAgentSha256(context: Context): String? {
        cachedAgentSha256?.let { return it }
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            openBundledAgent(context).use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }.onFailure { Log.w(TAG, "No se pudo calcular SHA-256 del agente: ${it.message}") }
            .getOrNull()
            ?.also { cachedAgentSha256 = it }
    }

    private fun ensureLocalAgentHttpServer(agentFile: File, forceNewPort: Boolean): Pair<Int, String> {
        synchronized(serverLock) {
            val existing = activeServerSocket
            if (!forceNewPort && existing != null && !existing.isClosed && activeServerToken.isNotEmpty()) {
                serverDeadlineMs = System.currentTimeMillis() + HTTP_SERVER_TTL_MS
                return existing.localPort to activeServerToken
            }

            existing?.let { runCatching { it.close() } }
            val token = generateShortToken()
            activeServerToken = token
            val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
            activeServerSocket = server
            val boundPort = server.localPort
            serverDeadlineMs = System.currentTimeMillis() + HTTP_SERVER_TTL_MS

            thread(isDaemon = true, name = "ValCodeAgentInstallerHttp") {
                runCatching { server.soTimeout = 5_000 }
                try {
                    while (System.currentTimeMillis() < serverDeadlineMs && !server.isClosed) {
                        val socket = try {
                            server.accept()
                        } catch (_: java.net.SocketTimeoutException) {
                            continue
                        } catch (_: Throwable) {
                            break
                        }
                        socket.use { sock ->
                            val reader = sock.getInputStream().bufferedReader()
                            val requestLine = reader.readLine().orEmpty()
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                            }
                            val out = sock.getOutputStream()
                            val expectedPath = "/valcode-agent?t=$token"
                            if (requestLine.startsWith("GET $expectedPath ")) {
                                val len = agentFile.length()
                                val header = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: $len\r\nConnection: close\r\n\r\n"
                                out.write(header.toByteArray(Charsets.US_ASCII))
                                BufferedInputStream(agentFile.inputStream()).use { bis ->
                                    bis.copyTo(out)
                                }
                                out.flush()
                                Log.d(TAG, "Installer HTTP served $len bytes on port $boundPort")
                            } else {
                                val body = "Forbidden"
                                val header = "HTTP/1.1 403 Forbidden\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                                out.write(header.toByteArray(Charsets.US_ASCII))
                                out.flush()
                            }
                        }
                    }
                } finally {
                    synchronized(serverLock) {
                        runCatching { server.close() }
                        if (activeServerSocket === server) {
                            activeServerSocket = null
                        }
                    }
                }
            }
            return boundPort to token
        }
    }

    private fun generateShortToken(): String {
        val bytes = ByteArray(12)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
