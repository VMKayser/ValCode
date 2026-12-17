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
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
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
    const val ASSET_AGENT_PATH = "bin/valcode-agent"

    private const val TERMUX_BASH = "/data/data/com.termux/files/usr/bin/bash"
    private const val TERMUX_HOME = "/data/data/com.termux/files/home"
    private const val REMOTE_AGENT_BIN = "\$HOME/.local/bin/valcode-agent"
    private const val HTTP_SERVER_TTL_MS = 300_000L
    private val SESSION_HEX_REGEX = Regex("^[0-9a-fA-F]{32,128}$")

    private val serverLock = Any()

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
            context.assets.open(ASSET_AGENT_PATH).use { true }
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

    fun launchAgentViaRunCommand(
        context: Context,
        sessionHex: String,
    ): AgentLaunchOutcome {
        if (!SESSION_HEX_REGEX.matches(sessionHex)) {
            Log.e(TAG, "launchAgentViaRunCommand rechazado: sessionHex inválido")
            return AgentLaunchOutcome.Failed("Clave de sesión inválida generada localmente.")
        }

        val env = inspectEnvironment(context)
        if (!env.termuxInstalled) {
            return AgentLaunchOutcome.Failed("Termux (com.termux) no está instalado en este dispositivo.")
        }
        if (!env.hasRunCommandPermission) {
            return AgentLaunchOutcome.Failed("Falta el permiso com.termux.permission.RUN_COMMAND.")
        }

        val (execId, future) = TermuxResultReceiver.allocatePending()
        val resultIntent = Intent(context, TermuxResultReceiver::class.java).apply {
            putExtra(TermuxResultReceiver.EXTRA_EXECUTION_ID, execId)
        }
        val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val piFlags = PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_UPDATE_CURRENT or mutableFlag
        val pendingIntent = PendingIntent.getBroadcast(context, execId, resultIntent, piFlags)

        // Pasamos el token por pipe interno hacia stdin del daemon para mantener limpio su argv
        // sin depender de com.termux.RUN_COMMAND_STDIN entre versiones/forks de Termux.
        val script = "if [ -x \"$REMOTE_AGENT_BIN\" ]; then printf '%s\\n' '$sessionHex' | \"$REMOTE_AGENT_BIN\" --daemon --stdin-auth --idle-timeout 300; else echo 'VALCODE_MISSING_AGENT' >&2; exit 127; fi"

        val intent = Intent().apply {
            component = ComponentName(TERMUX_PACKAGE, TERMUX_RUN_COMMAND_SERVICE)
            action = ACTION_RUN_COMMAND
            putExtra("com.termux.RUN_COMMAND_PATH", TERMUX_BASH)
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", script))
            putExtra("com.termux.RUN_COMMAND_WORKDIR", TERMUX_HOME)
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            putExtra("com.termux.RUN_COMMAND_COMMAND_LABEL", "ValCode Agent")
            putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
            putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pendingIntent)
        }

        Log.i(TAG, "launchAgentViaRunCommand execId=$execId starting RunCommandService")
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
                "Android rechazó el servicio Termux (${se.message ?: "SecurityException"}). Verifica el permiso RUN_COMMAND.",
            )
        } catch (t: Throwable) {
            TermuxResultReceiver.cancelPending(execId)
            Log.e(TAG, "launchAgentViaRunCommand Throwable: ${t.message}")
            return AgentLaunchOutcome.Failed("No se pudo iniciar RunCommandService: ${t.message}")
        }

        val result = try {
            future.get(10, TimeUnit.SECONDS)
        } catch (t: Throwable) {
            TermuxResultReceiver.cancelPending(execId)
            Log.w(TAG, "launchAgentViaRunCommand execId=$execId timeout/error: ${t::class.simpleName} ${t.message}")
            val cmd = prepareOneShotInstallCommand(context)
            return AgentLaunchOutcome.NeedsSetup(
                reason = "Termux no respondió a tiempo. Abre Termux, pega el comando de abajo (activa allow-external-apps=true e instala valcode-agent), y luego pulsa Conectar.",
                installCommand = cmd,
            )
        }

        if (result.exitCode == 127 || result.stderr.contains("VALCODE_MISSING_AGENT")) {
            Log.w(TAG, "launchAgentViaRunCommand execId=$execId missing valcode-agent (exit=${result.exitCode})")
            val cmd = prepareOneShotInstallCommand(context)
            return AgentLaunchOutcome.NeedsSetup(
                reason = "valcode-agent aún no está instalado dentro de Termux (~/.local/bin/valcode-agent).",
                installCommand = cmd,
            )
        }

        if (!result.errorMessage.isNullOrBlank()) {
            Log.w(TAG, "launchAgentViaRunCommand execId=$execId termux error=${result.errorMessage}")
            val cmd = prepareOneShotInstallCommand(context)
            return AgentLaunchOutcome.NeedsSetup(
                reason = "Termux devolvió: ${result.errorMessage}",
                installCommand = cmd,
            )
        }

        val jsonLine = result.stdout
            .lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("{") && it.endsWith("}") }
            ?: run {
                Log.e(TAG, "launchAgentViaRunCommand execId=$execId unexpected output exit=${result.exitCode} stderr=${result.stderr.take(200)}")
                return AgentLaunchOutcome.Failed(
                    "Salida inesperada de valcode-agent (exit=${result.exitCode}): ${result.stderr.ifBlank { result.stdout }}",
                )
            }

        return runCatching {
            val obj = JSONObject(jsonLine)
            val port = obj.getInt("port")
            val pid = obj.optInt("pid", 0)
            val version = obj.optString("version", "0.1.0")
            Log.i(TAG, "launchAgentViaRunCommand execId=$execId Ready port=$port pid=$pid version=$version")
            AgentLaunchOutcome.Ready(
                port = port,
                pid = pid,
                version = version,
                sessionHex = sessionHex,
            )
        }.getOrElse { err ->
            Log.e(TAG, "launchAgentViaRunCommand execId=$execId invalid JSON: ${err.message}")
            AgentLaunchOutcome.Failed("JSON inválido desde valcode-agent: ${err.message}")
        }
    }

    private fun stageAgentBinary(context: Context): File {
        val outFile = File(context.filesDir, "bin/valcode-agent")
        outFile.parentFile?.mkdirs()
        context.assets.open(ASSET_AGENT_PATH).use { input ->
            outFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        outFile.setExecutable(true, false)
        return outFile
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
