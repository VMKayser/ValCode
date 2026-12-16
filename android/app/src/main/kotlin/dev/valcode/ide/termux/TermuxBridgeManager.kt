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
import android.provider.Settings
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
)

sealed interface AgentLaunchOutcome {
    data class Ready(val port: Int, val pid: Int, val version: String, val sessionHex: String) : AgentLaunchOutcome
    data class NeedsSetup(val reason: String, val installCommand: String) : AgentLaunchOutcome
    data class Failed(val reason: String) : AgentLaunchOutcome
}

object TermuxBridgeManager {
    const val TERMUX_PACKAGE = "com.termux"
    const val TERMUX_RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
    const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
    const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"
    const val ASSET_AGENT_PATH = "bin/valcode-agent"

    private const val TERMUX_BASH = "/data/data/com.termux/files/usr/bin/bash"
    private const val REMOTE_AGENT_BIN = "\$HOME/.local/bin/valcode-agent"

    @Volatile
    private var activeServerSocket: ServerSocket? = null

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

        return TermuxEnvironmentCheck(
            termuxInstalled = pkgInfo != null,
            termuxVersionName = pkgInfo?.versionName,
            hasRunCommandPermission = permissionGranted,
            bundledAgentAvailable = hasAsset,
            setupCommandPreview = null,
        )
    }

    /**
     * Inicia un microservidor HTTP loopback efímero (127.0.0.1) protegido por token aleatorio para que
     * Termux descargue `valcode-agent` directamente desde la APK en offline sin depender de permisos `/sdcard`.
     */
    fun prepareOneShotInstallCommand(context: Context): String {
        val stagedFile = stageAgentBinary(context)
        val token = generateShortToken()
        activeServerToken = token
        val port = startLocalAgentHttpServer(stagedFile)

        @Suppress("DEPRECATION")
        val mediaDir = context.externalMediaDirs.firstOrNull()
        val sdcardFallback = File(mediaDir, "valcode-agent").absolutePath
        runCatching {
            val mediaDest = File(sdcardFallback)
            mediaDest.parentFile?.mkdirs()
            stagedFile.copyTo(mediaDest, overwrite = true)
        }

        return buildString {
            append("mkdir -p ~/.termux ~/.local/bin && ")
            append("grep -q '^allow-external-apps=true' ~/.termux/termux.properties 2>/dev/null || ")
            append("printf '\\nallow-external-apps=true\\n' >> ~/.termux/termux.properties && ")
            append("(command -v termux-reload-settings >/dev/null 2>&1 && termux-reload-settings || true) && ")
            append("(curl -fsSL 'http://127.0.0.1:$port/valcode-agent?t=$token' -o ~/.local/bin/valcode-agent || ")
            append("cp '$sdcardFallback' ~/.local/bin/valcode-agent) && ")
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

    fun openBatteryOptimizationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }.onFailure {
            val details = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(details)
        }
    }

    fun launchAgentViaRunCommand(
        context: Context,
        sessionHex: String,
    ): AgentLaunchOutcome {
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

        val script = "if [ -x \"$REMOTE_AGENT_BIN\" ]; then exec \"$REMOTE_AGENT_BIN\" --daemon --stdin-auth --idle-timeout 300; else echo 'VALCODE_MISSING_AGENT' >&2; exit 127; fi"

        val intent = Intent().apply {
            component = ComponentName(TERMUX_PACKAGE, TERMUX_RUN_COMMAND_SERVICE)
            action = ACTION_RUN_COMMAND
            putExtra("com.termux.RUN_COMMAND_PATH", TERMUX_BASH)
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", script))
            putExtra("com.termux.RUN_COMMAND_STDIN", "$sessionHex\n")
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pendingIntent)
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } catch (se: SecurityException) {
            TermuxResultReceiver.cancelPending(execId)
            return AgentLaunchOutcome.Failed(
                "Android rechazó el servicio Termux (${se.message ?: "SecurityException"}). Verifica el permiso RUN_COMMAND.",
            )
        } catch (t: Throwable) {
            TermuxResultReceiver.cancelPending(execId)
            return AgentLaunchOutcome.Failed("No se pudo iniciar RunCommandService: ${t.message}")
        }

        val result = try {
            future.get(8, TimeUnit.SECONDS)
        } catch (_: Throwable) {
            TermuxResultReceiver.cancelPending(execId)
            val cmd = prepareOneShotInstallCommand(context)
            return AgentLaunchOutcome.NeedsSetup(
                reason = "Termux no devolvió el puerto de valcode-agent a tiempo. Verifica que allow-external-apps=true esté activo en ~/.termux/termux.properties.",
                installCommand = cmd,
            )
        }

        if (result.exitCode == 127 || result.stderr.contains("VALCODE_MISSING_AGENT")) {
            val cmd = prepareOneShotInstallCommand(context)
            return AgentLaunchOutcome.NeedsSetup(
                reason = "valcode-agent aún no está instalado dentro de Termux (~/.local/bin/valcode-agent).",
                installCommand = cmd,
            )
        }

        if (!result.errorMessage.isNullOrBlank()) {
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
            ?: return AgentLaunchOutcome.Failed(
                "Salida inesperada de valcode-agent (exit=${result.exitCode}): ${result.stderr.ifBlank { result.stdout }}",
            )

        return runCatching {
            val obj = JSONObject(jsonLine)
            AgentLaunchOutcome.Ready(
                port = obj.getInt("port"),
                pid = obj.optInt("pid", 0),
                version = obj.optString("version", "0.1.0"),
                sessionHex = sessionHex,
            )
        }.getOrElse { err ->
            AgentLaunchOutcome.Failed("JSON inválido desde valcode-agent: ${err.message}")
        }
    }

    @Volatile
    private var activeServerToken: String = ""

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

    private fun startLocalAgentHttpServer(agentFile: File): Int {
        activeServerSocket?.let { runCatching { it.close() } }
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        activeServerSocket = server
        val boundPort = server.localPort

        thread(isDaemon = true, name = "ValCodeAgentInstallerHttp") {
            val deadlineMs = System.currentTimeMillis() + 180_000L
            runCatching { server.soTimeout = 5_000 }
            try {
                while (System.currentTimeMillis() < deadlineMs && !server.isClosed) {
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
                        val expectedPath = "/valcode-agent?t=$activeServerToken"
                        if (requestLine.startsWith("GET $expectedPath ")) {
                            val len = agentFile.length()
                            val header = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: $len\r\nConnection: close\r\n\r\n"
                            out.write(header.toByteArray(Charsets.US_ASCII))
                            BufferedInputStream(agentFile.inputStream()).use { bis ->
                                bis.copyTo(out)
                            }
                            out.flush()
                            return@thread
                        } else {
                            val body = "Forbidden"
                            val header = "HTTP/1.1 403 Forbidden\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                            out.write(header.toByteArray(Charsets.US_ASCII))
                            out.flush()
                        }
                    }
                }
            } finally {
                runCatching { server.close() }
                if (activeServerSocket === server) {
                    activeServerSocket = null
                }
            }
        }
        return boundPort
    }

    private fun generateShortToken(): String {
        val bytes = ByteArray(12)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
