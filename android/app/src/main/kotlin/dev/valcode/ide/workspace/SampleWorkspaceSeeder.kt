package dev.valcode.ide.workspace

import android.content.Context
import dev.valcode.ide.l10n.t
import java.io.File

/**
 * Seeds an offline multi-language starter project under `filesDir/workspace/ValCodeDemo`
 * on first launch so the IDE opens into a working repository without storage prompts.
 */
object SampleWorkspaceSeeder {

    private fun demoDir(context: Context) = File(context.filesDir, "workspace/ValCodeDemo")

    fun removeOldSettings(context: Context) = removeUntouchedSettings(File(demoDir(context), ".vscode/settings.json"))

    fun ensureDemoWorkspace(context: Context): String {
        val workspaceDir = demoDir(context)
        if (workspaceDir.exists()) return workspaceDir.absolutePath
        File(workspaceDir, "src").mkdirs()

        val about = t("Un proyecto de ejemplo: puedes cambiarlo o borrarlo.")
        val language = t("Español##ejemplo")
        val hello = t("Hola, ñandú 🦀, desde ValCode")
        File(workspaceDir, "src/main.rs").writeText(
            """
            // $about
            struct Greeting {
                language: &'static str,
                text: &'static str,
            }

            fn main() {
                let greeting = Greeting {
                    language: "$language",
                    text: "$hello",
                };
                println!("[{}] {}", greeting.language, greeting.text);
            }
            """.trimIndent() + "\n",
        )

        val cursors = t("Varios cursores: pon uno en una palabra y pulsa Ctrl+D.")
        val status = t("Listo para programar sin conexión")
        File(workspaceDir, "app.py").writeText(
            """
            # $cursors
            def measure(lines: int) -> dict:
                target_ms = 2.0
                return {
                    "lines": lines,
                    "target_ms": target_ms,
                    "status": "$status",
                }

            if __name__ == "__main__":
                print(measure(100_000))
            """.trimIndent() + "\n",
        )

        File(workspaceDir, "index.ts").writeText(
            """
            export interface TabletProfile {
                device: string;
                refreshRateHz: number;
                inputMode: "desktop" | "touch";
            }

            export function describeDevice(profile: TabletProfile): string {
                return `${'$'}{profile.device} @ ${'$'}{profile.refreshRateHz}Hz (${'$'}{profile.inputMode})`;
            }
            """.trimIndent() + "\n",
        )

        val welcome = t("Bienvenido a ")
        File(workspaceDir, "Main.kt").writeText(
            """
            package dev.valcode.demo

            class Main {
                fun runDemo(name: String): String {
                    return "$welcome" + name
                }
            }
            """.trimIndent() + "\n",
        )

        File(workspaceDir, "Dockerfile").writeText(
            """
            FROM alpine:3.20
            WORKDIR /workspace
            COPY . .
            CMD ["echo", "ValCode Tier 2 TextMate"]
            """.trimIndent() + "\n",
        )

        return workspaceDir.absolutePath
    }

    private fun demoSettings(inputMode: String): String =
        """
        {
          "editor.fontSize": 14,
          "editor.tabSize": 4,
          "editor.minimap.enabled": true,
          "valcode.inputMode": "$inputMode"
        }
        """.trimIndent() + "\n"

    /**
     * Las primeras versiones dejaban aquí una configuración, que mandaba sobre la que eligiera el
     * usuario. Solo se quita si sigue tal como la creó ValCode.
     */
    internal fun removeUntouchedSettings(file: File) {
        runCatching {
            if (file.readText() in listOf(demoSettings(inputMode = "auto"), demoSettings(inputMode = "desktop"))) {
                file.delete()
                // Solo si quedó vacía.
                file.parentFile?.delete()
            }
        }
    }
}
