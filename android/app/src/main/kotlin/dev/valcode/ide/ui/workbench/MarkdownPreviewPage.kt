package dev.valcode.ide.ui.workbench

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import dev.valcode.ide.bridge.ValCodeCoreClient
import dev.valcode.ide.l10n.t
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.editor.EditorScrollMemory
import dev.valcode.ide.ui.icons.LocalFileReader
import dev.valcode.ide.ui.icons.RemoteImages
import dev.valcode.ide.ui.markdown.MarkdownBlock
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.Executor

/** Lo que se espera a que se deje de escribir antes de leer el documento otra vez. */
private const val WRITING_PAUSE_MS = 150L
private const val MAX_IMAGE_BYTES = 8L * 1024 * 1024
private val WEB = Regex("^(https?|mailto):", RegexOption.IGNORE_CASE)

class MarkdownPreviewActions(
    /** Vuelve al texto del que sale la vista previa, en esa línea. */
    val showSource: (page: EditorPage.MarkdownPreview, line: Int) -> Unit,
    /** Abre otro archivo del proyecto desde un enlace de [page]; [anchor] es lo que iba tras `#`. */
    val openFile: (page: EditorPage.MarkdownPreview, path: String, anchor: String?) -> Unit,
)

/** [isBeside]: el texto se ve en el otro panel, y la vista previa se mueve con él. */
@Composable
internal fun MarkdownPreviewPage(
    page: EditorPage.MarkdownPreview,
    state: WorkbenchUiState,
    core: ValCodeCoreClient,
    worker: Executor,
    scrollMemory: EditorScrollMemory,
    isBeside: Boolean,
    onTopLine: (Int) -> Unit,
    actions: MarkdownPreviewActions,
) {
    val colors = ValCodeTheme.colors
    val context = LocalContext.current
    val blocks = remember(page.tabId) {
        // Las imágenes del proyecto pudieron cambiar desde la última vez.
        RemoteImages.forgetFiles()
        MarkdownPreviewBlocks(core, worker, ContextCompat.getMainExecutor(context))
    }
    DisposableEffect(blocks) { onDispose { blocks.close() } }
    val source = page.sourceIn(state)
    val theme = state.theme.name
    var paintedWith by remember(blocks) { mutableStateOf(theme) }
    // Cada versión nueva cancela la espera de la anterior.
    LaunchedEffect(blocks, source?.docId, source?.version, theme, state.gitRevision) {
        if (blocks.preview != null) delay(WRITING_PAUSE_MS)
        blocks.load(source?.docId, page.path, isRepainted = paintedWith != theme)
        paintedWith = theme
    }

    val preview = blocks.preview
    val lines by rememberUpdatedState(preview?.lines.orEmpty())
    val list = rememberLazyListState()
    LaunchedEffect(blocks, preview?.id) {
        snapshotFlow { list.firstVisibleItemIndex..(list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) }.collect {
            blocks.showBlocks(it.first..maxOf(it.first, it.last))
            lines.getOrNull(it.first)?.let(onTopLine)
        }
    }

    // Se abre por donde iba el texto, o por el título del enlace que trajo aquí.
    var placedAt by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(preview != null, page.anchor) {
        if (preview == null || placedAt == page.anchor.orEmpty()) return@LaunchedEffect
        val target = page.anchor?.let(preview::blockOf)
        when {
            target != null -> list.scrollToItem(target)
            placedAt == null -> source?.let { scrollMemory.topLine(it.docId) }?.let { list.showLine(lines, it) }
        }
        placedAt = page.anchor.orEmpty()
    }
    LaunchedEffect(isBeside, source?.docId) {
        if (!isBeside || source == null) return@LaunchedEffect
        snapshotFlow { scrollMemory.shown }.collect { shown ->
            if (shown?.first == source.docId) list.showLine(lines, shown.second)
        }
    }

    val scope = rememberCoroutineScope()
    val browser = LocalUriHandler.current
    val dir = page.path?.substringBeforeLast('/') ?: state.workspaceRoot
    val links = remember(browser, page, dir, state.workspaceRoot, blocks) {
        object : UriHandler {
            override fun openUri(uri: String) {
                if (WEB.containsMatchIn(uri)) {
                    runCatching { browser.openUri(uri) }
                    return
                }
                val link = Uri.decode(uri)
                if (link.startsWith('#')) {
                    val block = blocks.preview?.blockOf(link.drop(1)) ?: return
                    scope.launch { list.animateScrollToItem(block) }
                } else {
                    val (path, anchor) = resolveLink(link, dir, state.workspaceRoot)
                    actions.openFile(page, path, anchor)
                }
            }
        }
    }
    val readImage = remember(core) { { path: String -> core.readProjectFile(path, MAX_IMAGE_BYTES) } }

    BoxWithConstraints(Modifier.fillMaxSize().background(colors.editorBg)) {
        val side = if (maxWidth < 420.dp) 16.dp else 26.dp
        val error = blocks.error
        when {
            preview != null -> CompositionLocalProvider(LocalUriHandler provides links, LocalFileReader provides readImage) {
                SelectionContainer {
                    LazyColumn(
                        state = list,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = side, end = side, top = 10.dp, bottom = 48.dp),
                    ) {
                        items(preview.lines.size) { index ->
                            val block = blocks.block(index)
                            if (block == null) {
                                Spacer(Modifier.height(24.dp))
                            } else {
                                MarkdownBlock(block) { imageSource(it, dir, state.workspaceRoot) }
                            }
                        }
                    }
                }
            }
            error != null -> Text(
                t("No se pudo mostrar la vista previa: {0}", error),
                color = colors.tabInactiveFg,
                fontSize = 13.sp,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

private suspend fun LazyListState.showLine(lines: List<Int>, line: Int) {
    if (lines.isEmpty()) return
    val (index, above) = blockAt(lines, line)
    scrollToItem(index)
    val height = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.size ?: return
    if (above > 0f) scrollToItem(index, (height * above).toInt())
}

private fun imageSource(source: String, dir: String, root: String): String? = when {
    source.startsWith("https://") -> source
    source.startsWith("http://") -> "https://" + source.removePrefix("http://")
    source.startsWith("//") -> "https:$source"
    source.startsWith("data:") -> null
    else -> resolveLink(Uri.decode(source), dir, root).first
}
