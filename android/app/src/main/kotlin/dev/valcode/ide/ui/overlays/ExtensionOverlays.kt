package dev.valcode.ide.ui.overlays

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.valcode.ide.bridge.CoreInstalledExtension
import dev.valcode.ide.extensions.ExtensionRuntime
import dev.valcode.ide.l10n.t
import dev.valcode.ide.theme.IconText
import dev.valcode.ide.theme.ValCodeTheme
import dev.valcode.ide.ui.workbench.WorkbenchOverlay

/** Las filas que casan con lo escrito. Un separador da nombre al grupo de las que tiene debajo. */
internal fun extensionItems(asked: WorkbenchOverlay.ExtensionPicker, onPick: (Int) -> Unit): List<QuickPickItem> {
    val pick = asked.pick
    var group = ""
    return pick.items.mapIndexedNotNull { index, item ->
        if (item.isSeparator) {
            group = item.label
            return@mapIndexedNotNull null
        }
        val label = IconText.parse(item.label)
        val description = IconText.parse(item.description).text
        val detail = IconText.parse(item.detail).text
        val matches = wordMatches(label.text, asked.input)
        val isFound = matches != null ||
            pick.searchesDescription && wordMatches(description, asked.input) != null ||
            pick.searchesDetail && wordMatches(detail, asked.input) != null
        if (!isFound) return@mapIndexedNotNull null
        QuickPickItem(
            key = "$index",
            label = label.text,
            icons = label,
            matches = matches.orEmpty(),
            detail = item.description,
            below = item.detail,
            group = group,
            isChecked = if (pick.picksMany) index in asked.chosen else null,
            onPick = { onPick(index) },
        )
    }
}

internal fun extensionExtras(asked: WorkbenchOverlay.ExtensionPicker, runtime: ExtensionRuntime): QuickPickExtras {
    val pick = asked.pick
    val takesAll = !pick.isList || pick.picksMany
    return QuickPickExtras(
        title = pick.title,
        message = pick.problem.ifEmpty { pick.prompt },
        isProblem = pick.problem.isNotEmpty(),
        isPassword = pick.isPassword,
        isBusy = pick.isBusy,
        onSubmit = if (takesAll) runtime::accept else null,
        submitLabel = if (pick.picksMany) t("Aceptar ({0})", asked.chosen.size) else null,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExtensionMessageModal(asked: WorkbenchOverlay.ExtensionMessage, runtime: ExtensionRuntime, onDismiss: () -> Unit) {
    val colors = ValCodeTheme.colors
    val message = asked.message
    val border = when (message.severity) {
        1 -> colors.errorFg
        2 -> colors.warningFg
        else -> colors.focusBorder
    }
    TitledModal(message.text, border) {
        if (message.detail.isNotEmpty()) {
            Text(
                message.detail,
                color = colors.editorFg,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
            )
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) {
            DialogButton(if (message.options.isEmpty()) t("Aceptar") else t("Cancelar"), colors.tabInactiveFg, null, onDismiss)
            message.options.forEachIndexed { index, option ->
                val isMain = index == 0
                DialogButton(option, if (isMain) colors.buttonFg else colors.editorFg, if (isMain) colors.buttonBg else colors.inputBg, { runtime.answer(asked, index) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TrustExtensionModal(extension: CoreInstalledExtension, onTrust: () -> Unit, onDismiss: () -> Unit) {
    val colors = ValCodeTheme.colors
    TitledModal(t("¿Confías en «{0}»?", extension.publisher), colors.warningFg) {
        Text(
            t(
                "«{0}» trae un programa en JavaScript. Si confías en quien la publica, ValCode lo ejecutará en Termux con Node.js, y podrá leer y cambiar tus archivos de Termux y usar internet.",
                extension.name,
            ),
            color = colors.editorFg,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
        Text(
            t("Si no, se queda instalada y funciona solo lo que no es programa: temas, gramáticas y fragmentos de código."),
            color = colors.tabInactiveFg,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
        )
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) {
            DialogButton(t("Ahora no"), colors.tabInactiveFg, null, onDismiss)
            DialogButton(t("Confiar y ejecutar"), colors.buttonFg, colors.buttonBg, onTrust)
        }
    }
}
