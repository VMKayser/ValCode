package dev.valcode.ide.termux

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class TermuxCommandResult(
    val stdout: String,
    val stderr: String,
    val exitCode: Int,
    val errorMessage: String?,
)

/**
 * Recibe los resultados asíncronos de `com.termux.app.RunCommandService` vía `PendingIntent` explícito.
 */
class TermuxResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val executionId = intent.getIntExtra(EXTRA_EXECUTION_ID, -1)
        val resultBundle: Bundle? = intent.getBundleExtra("result")
        val stdout = resultBundle?.getString("stdout").orEmpty()
        val stderr = resultBundle?.getString("stderr").orEmpty()
        val exitCode = resultBundle?.getInt("exitCode", -1) ?: -1
        val errMsg = resultBundle?.getString("errmsg")?.takeIf { it.isNotBlank() }

        pendingResults.remove(executionId)?.complete(
            TermuxCommandResult(
                stdout = stdout,
                stderr = stderr,
                exitCode = exitCode,
                errorMessage = errMsg,
            ),
        )
    }

    companion object {
        const val EXTRA_EXECUTION_ID = "dev.valcode.ide.termux.EXECUTION_ID"
        private val nextId = AtomicInteger(1)
        private val pendingResults = ConcurrentHashMap<Int, CompletableFuture<TermuxCommandResult>>()

        fun allocatePending(): Pair<Int, CompletableFuture<TermuxCommandResult>> {
            val id = nextId.getAndIncrement()
            val future = CompletableFuture<TermuxCommandResult>()
            pendingResults[id] = future
            return id to future
        }

        fun cancelPending(id: Int) {
            pendingResults.remove(id)?.cancel(true)
        }
    }
}
