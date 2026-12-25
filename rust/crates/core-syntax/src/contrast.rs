//! Lo que un tema de alto contraste no dice: los valores del registro de colores de VS Code 1.151.

use std::collections::HashMap;
use Shade::{Is, Like};

enum Shade {
    /// Un color, o 0 si allí no se pinta nada.
    Is(u32),
    /// El mismo que otro, que el tema puede haber cambiado.
    Like(&'static str),
}

/// El nombre, y su valor en un tema oscuro y en uno claro. Por orden.
const COLORS: [(&str, Shade, Shade); 205] = [
    ("activityBar.activeBorder", Like("contrastBorder"), Like("contrastBorder")),
    ("activityBar.background", Is(0xFF00_0000), Is(0xFFFF_FFFF)),
    ("activityBar.border", Like("contrastBorder"), Like("contrastBorder")),
    ("activityBar.foreground", Is(0xFFFF_FFFF), Like("editor.foreground")),
    ("activityBar.inactiveForeground", Is(0xFFFF_FFFF), Like("editor.foreground")),
    ("activityBarBadge.background", Is(0xFF00_0000), Is(0xFF0F_4A85)),
    ("activityBarBadge.foreground", Is(0xFFFF_FFFF), Is(0xFFFF_FFFF)),
    ("badge.background", Is(0xFF00_0000), Is(0xFF0F_4A85)),
    ("badge.foreground", Is(0xFFFF_FFFF), Is(0xFFFF_FFFF)),
    ("breadcrumb.background", Like("editor.background"), Like("editor.background")),
    ("button.background", Is(0xFF00_0000), Is(0xFF0F_4A85)),
    ("button.border", Like("contrastBorder"), Like("contrastBorder")),
    ("button.foreground", Is(0xFFFF_FFFF), Is(0xFFFF_FFFF)),
    ("button.hoverBackground", Like("button.background"), Like("button.background")),
    ("button.secondaryBackground", Is(0), Is(0xFFFF_FFFF)),
    ("button.secondaryBorder", Like("contrastBorder"), Like("contrastBorder")),
    ("button.secondaryForeground", Is(0xFFFF_FFFF), Like("foreground")),
    ("button.secondaryHoverBackground", Is(0), Is(0)),
    ("charts.blue", Like("editorInfo.foreground"), Like("editorInfo.foreground")),
    ("charts.green", Is(0xFF89_D185), Is(0xFF37_4E06)),
    ("charts.orange", Is(0xFFAB_5A00), Is(0xFF0F_4A85)),
    ("charts.purple", Is(0xFFB1_80D7), Is(0xFF65_2D90)),
    ("charts.red", Like("editorError.foreground"), Like("editorError.foreground")),
    ("charts.yellow", Like("editorWarning.foreground"), Like("editorWarning.foreground")),
    ("checkbox.background", Like("dropdown.background"), Like("dropdown.background")),
    ("checkbox.border", Like("dropdown.border"), Like("dropdown.border")),
    ("checkbox.foreground", Like("dropdown.foreground"), Like("dropdown.foreground")),
    ("contrastActiveBorder", Like("focusBorder"), Like("focusBorder")),
    ("contrastBorder", Is(0xFF6F_C3DF), Is(0xFF0F_4A85)),
    ("descriptionForeground", Is(0xB3FF_FFFF), Is(0xB329_2929)),
    ("diffEditor.diagonalFill", Is(0), Is(0)),
    ("diffEditor.insertedLineBackground", Is(0), Is(0)),
    ("diffEditor.insertedTextBackground", Is(0), Is(0)),
    ("diffEditor.insertedTextBorder", Is(0xFF33_FF2E), Is(0xFF37_4E06)),
    ("diffEditor.removedLineBackground", Is(0), Is(0)),
    ("diffEditor.removedTextBackground", Is(0), Is(0)),
    ("diffEditor.removedTextBorder", Is(0xFFFF_008F), Is(0xFFAD_0707)),
    ("disabledForeground", Is(0xFFA5_A5A5), Is(0xFF7F_7F7F)),
    ("dropdown.background", Is(0xFF00_0000), Is(0xFFFF_FFFF)),
    ("dropdown.border", Like("contrastBorder"), Like("contrastBorder")),
    ("dropdown.foreground", Is(0xFFFF_FFFF), Like("foreground")),
    ("editor.background", Is(0xFF00_0000), Is(0xFFFF_FFFF)),
    ("editor.findMatchBackground", Is(0xFF92_500E), Is(0xFF4F_99D1)),
    ("editor.findMatchBorder", Like("contrastActiveBorder"), Like("contrastActiveBorder")),
    ("editor.findMatchHighlightBackground", Is(0x59F3_8518), Is(0x5900_6BBD)),
    ("editor.findMatchHighlightBorder", Like("contrastActiveBorder"), Like("contrastActiveBorder")),
    ("editor.foreground", Is(0xFFFF_FFFF), Like("foreground")),
    ("editor.lineHighlightBorder", Is(0xFFF3_8518), Like("contrastBorder")),
    ("editor.selectionBackground", Is(0xFFF3_F518), Is(0xFF0F_4A85)),
    ("editor.selectionForeground", Is(0xFF00_0000), Is(0xFFFF_FFFF)),
    ("editor.selectionHighlightBackground", Is(0), Is(0)),
    ("editor.selectionHighlightBorder", Like("contrastActiveBorder"), Like("contrastActiveBorder")),
    ("editor.snippetTabstopHighlightBackground", Is(0x4D7C_7C7C), Is(0x330A_3264)),
    ("editor.wordHighlightBackground", Is(0), Is(0)),
    ("editor.wordHighlightBorder", Like("contrastActiveBorder"), Like("contrastActiveBorder")),
    ("editor.wordHighlightStrongBackground", Is(0), Is(0)),
    ("editor.wordHighlightStrongBorder", Like("contrastActiveBorder"), Like("contrastActiveBorder")),
    ("editorBracketHighlight.unexpectedBracket.foreground", Is(0xFFFF_3232), Is(0xFFB5_200D)),
    ("editorCodeLens.foreground", Is(0xFF99_9999), Is(0xFF29_2929)),
    ("editorCursor.foreground", Is(0xFFFF_FFFF), Is(0xFF0F_4A85)),
    ("editorError.foreground", Is(0xFFF4_8771), Is(0xFFB5_200D)),
    ("editorGroup.border", Like("contrastBorder"), Like("contrastBorder")),
    ("editorGroupHeader.tabsBackground", Like("editor.background"), Like("editor.background")),
    ("editorGutter.addedBackground", Is(0xFF48_7E02), Is(0xFF48_985D)),
    ("editorGutter.deletedBackground", Like("editorError.foreground"), Like("editorError.foreground")),
    ("editorGutter.modifiedBackground", Is(0xFF1B_81A8), Is(0xFF20_90D3)),
    ("editorHoverWidget.background", Like("editorWidget.background"), Like("editorWidget.background")),
    ("editorHoverWidget.border", Like("editorWidget.border"), Like("editorWidget.border")),
    ("editorHoverWidget.foreground", Like("editorWidget.foreground"), Like("editorWidget.foreground")),
    ("editorInfo.foreground", Is(0xFF59_A4F9), Is(0xFF00_63D3)),
    ("editorInlayHint.background", Is(0x1AFF_FFFF), Is(0x1A0F_4A85)),
    ("editorInlayHint.foreground", Is(0xFFFF_FFFF), Is(0xFF00_0000)),
    ("editorLineNumber.activeForeground", Is(0xFFF3_8518), Is(0xFF00_6BBD)),
    ("editorLineNumber.foreground", Is(0xFFFF_FFFF), Is(0xFF29_2929)),
    ("editorOverviewRuler.addedForeground", Is(0x9948_7E02), Is(0x9948_985D)),
    ("editorOverviewRuler.border", Is(0x4D7F_7F7F), Is(0xFF66_6666)),
    ("editorOverviewRuler.currentContentForeground", Is(0xFFC3_DF6F), Is(0xFF00_7ACC)),
    ("editorOverviewRuler.deletedForeground", Is(0x99F4_8771), Is(0x99B5_200D)),
    ("editorOverviewRuler.errorForeground", Is(0xFFFF_3232), Is(0xFFB5_200D)),
    ("editorOverviewRuler.findMatchForeground", Is(0xFFAB_5A00), Is(0xFFAB_5A00)),
    ("editorOverviewRuler.incomingContentForeground", Is(0xFFC3_DF6F), Is(0xFF00_7ACC)),
    ("editorOverviewRuler.infoForeground", Is(0xCC59_A4F9), Is(0xFF29_2929)),
    ("editorOverviewRuler.modifiedForeground", Is(0x991B_81A8), Is(0x9920_90D3)),
    ("editorOverviewRuler.warningForeground", Is(0xCCFF_CC00), Is(0xCCFF_CC00)),
    ("editorStickyScroll.border", Like("contrastBorder"), Like("contrastBorder")),
    ("editorWarning.foreground", Is(0xFFFF_D370), Is(0xFF89_5503)),
    ("editorWhitespace.foreground", Is(0x29E3_E4E2), Is(0xFFCC_CCCC)),
    ("editorWidget.background", Is(0xFF0C_141F), Is(0xFFFF_FFFF)),
    ("editorWidget.border", Like("contrastBorder"), Like("contrastBorder")),
    ("editorWidget.foreground", Like("foreground"), Like("foreground")),
    ("errorForeground", Is(0xFFF4_8771), Is(0xFFB5_200D)),
    ("focusBorder", Is(0xFFF3_8518), Is(0xFF00_6BBD)),
    ("foreground", Is(0xFFFF_FFFF), Is(0xFF29_2929)),
    ("gitDecoration.addedResourceForeground", Is(0xFFA1_E3AD), Is(0xFF37_4E06)),
    ("gitDecoration.deletedResourceForeground", Is(0xFFC7_4E39), Is(0xFFAD_0707)),
    ("gitDecoration.ignoredResourceForeground", Is(0xFFA7_A8A9), Is(0xFF8E_8E90)),
    ("gitDecoration.modifiedResourceForeground", Is(0xFFE2_C08D), Is(0xFF89_5503)),
    ("gitDecoration.renamedResourceForeground", Is(0xFF73_C991), Is(0xFF00_7100)),
    ("gitDecoration.untrackedResourceForeground", Is(0xFF73_C991), Is(0xFF00_7100)),
    ("icon.foreground", Is(0xFFFF_FFFF), Is(0xFF29_2929)),
    ("input.background", Is(0xFF00_0000), Is(0xFFFF_FFFF)),
    ("input.border", Like("contrastBorder"), Like("contrastBorder")),
    ("input.foreground", Like("foreground"), Like("foreground")),
    ("input.placeholderForeground", Is(0xB3FF_FFFF), Is(0xB329_2929)),
    ("inputOption.activeBackground", Is(0x0000_0000), Is(0x0000_0000)),
    ("inputOption.activeBorder", Like("contrastBorder"), Like("contrastBorder")),
    ("inputOption.activeForeground", Like("foreground"), Like("foreground")),
    ("inputValidation.errorBackground", Is(0xFF00_0000), Is(0xFFFF_FFFF)),
    ("inputValidation.errorBorder", Like("contrastBorder"), Like("contrastBorder")),
    ("inputValidation.infoBackground", Is(0xFF00_0000), Is(0xFFFF_FFFF)),
    ("inputValidation.infoBorder", Like("contrastBorder"), Like("contrastBorder")),
    ("inputValidation.warningBackground", Is(0xFF00_0000), Is(0xFFFF_FFFF)),
    ("inputValidation.warningBorder", Like("contrastBorder"), Like("contrastBorder")),
    ("keybindingLabel.background", Is(0x0000_0000), Is(0x0000_0000)),
    ("keybindingLabel.border", Is(0xFF6F_C3DF), Like("contrastBorder")),
    ("keybindingLabel.bottomBorder", Is(0xFF6F_C3DF), Like("foreground")),
    ("keybindingLabel.foreground", Is(0xFFFF_FFFF), Like("foreground")),
    ("list.activeSelectionBackground", Is(0), Is(0x1A0F_4A85)),
    ("list.activeSelectionForeground", Like("foreground"), Like("foreground")),
    ("list.errorForeground", Like("foreground"), Like("foreground")),
    ("list.focusHighlightForeground", Like("list.highlightForeground"), Like("list.highlightForeground")),
    ("list.focusOutline", Like("contrastActiveBorder"), Like("contrastActiveBorder")),
    ("list.highlightForeground", Like("focusBorder"), Like("focusBorder")),
    ("list.hoverBackground", Is(0x1AFF_FFFF), Is(0x1A0F_4A85)),
    ("list.inactiveSelectionBackground", Is(0), Is(0x1A0F_4A85)),
    ("list.warningForeground", Like("foreground"), Like("foreground")),
    ("menu.background", Like("dropdown.background"), Like("dropdown.background")),
    ("menu.border", Like("contrastBorder"), Like("contrastBorder")),
    ("menu.foreground", Like("dropdown.foreground"), Like("dropdown.foreground")),
    ("menu.selectionBackground", Like("list.hoverBackground"), Like("list.hoverBackground")),
    ("menu.selectionBorder", Like("contrastActiveBorder"), Like("contrastActiveBorder")),
    ("menu.selectionForeground", Is(0xFFFF_FFFF), Is(0xFF29_2929)),
    ("menu.separatorBackground", Like("contrastBorder"), Like("contrastBorder")),
    ("minimapSlider.activeBackground", Is(0x806F_C3DF), Is(0x800F_4A85)),
    ("minimapSlider.background", Is(0x4D6F_C3DF), Is(0x330F_4A85)),
    ("minimapSlider.hoverBackground", Is(0x666F_C3DF), Is(0x660F_4A85)),
    ("notifications.border", Is(0xFF0C_141F), Is(0xFFFF_FFFF)),
    ("panel.background", Like("editor.background"), Like("editor.background")),
    ("panel.border", Like("contrastBorder"), Like("contrastBorder")),
    ("panelTitle.activeBorder", Like("contrastBorder"), Is(0xFFB5_200D)),
    ("panelTitle.activeForeground", Is(0xFFFF_FFFF), Like("editor.foreground")),
    ("panelTitle.inactiveForeground", Is(0xFFFF_FFFF), Like("editor.foreground")),
    ("pickerGroup.border", Is(0xFFFF_FFFF), Is(0xFF0F_4A85)),
    ("pickerGroup.foreground", Is(0xFFFF_FFFF), Is(0xFF0F_4A85)),
    ("problemsErrorIcon.foreground", Like("editorError.foreground"), Like("editorError.foreground")),
    ("problemsWarningIcon.foreground", Like("editorWarning.foreground"), Like("editorWarning.foreground")),
    ("progressBar.background", Like("contrastBorder"), Like("contrastBorder")),
    ("quickInput.background", Like("editorWidget.background"), Like("editorWidget.background")),
    ("quickInput.foreground", Like("editorWidget.foreground"), Like("editorWidget.foreground")),
    ("quickInputList.focusBackground", Is(0), Is(0)),
    ("quickInputList.focusForeground", Like("foreground"), Like("foreground")),
    ("scrollbar.shadow", Is(0), Is(0)),
    ("scrollbarSlider.activeBackground", Like("contrastBorder"), Like("contrastBorder")),
    ("scrollbarSlider.background", Is(0x996F_C3DF), Is(0x660F_4A85)),
    ("scrollbarSlider.hoverBackground", Is(0xCC6F_C3DF), Is(0xCC0F_4A85)),
    ("sideBar.background", Is(0xFF00_0000), Is(0xFFFF_FFFF)),
    ("sideBar.border", Like("contrastBorder"), Like("contrastBorder")),
    ("statusBar.background", Like("editor.background"), Like("editor.background")),
    ("statusBar.border", Like("contrastBorder"), Like("contrastBorder")),
    ("statusBar.foreground", Is(0xFFFF_FFFF), Like("editor.foreground")),
    ("statusBarItem.remoteBackground", Like("activityBarBadge.background"), Like("activityBarBadge.background")),
    ("statusBarItem.remoteForeground", Like("activityBarBadge.foreground"), Like("activityBarBadge.foreground")),
    ("strongForeground", Is(0xFFFF_FFFF), Is(0xFF00_0000)),
    ("symbolIcon.classForeground", Is(0xFFEE_9D28), Is(0xFFD6_7E00)),
    ("symbolIcon.functionForeground", Is(0xFFB1_80D7), Is(0xFF65_2D90)),
    ("symbolIcon.interfaceForeground", Is(0xFF75_BEFF), Is(0xFF00_7ACC)),
    ("tab.activeBackground", Like("editor.background"), Like("editor.background")),
    ("tab.activeBorderTop", Like("tab.activeBackground"), Is(0xFFB5_200D)),
    ("tab.activeForeground", Is(0xFFFF_FFFF), Is(0xFF29_2929)),
    ("tab.border", Like("contrastBorder"), Like("contrastBorder")),
    ("tab.inactiveBackground", Like("editor.background"), Like("editor.background")),
    ("tab.inactiveForeground", Is(0xFFFF_FFFF), Is(0xFF29_2929)),
    ("terminal.ansiBlack", Is(0xFF00_0000), Is(0xFF29_2929)),
    ("terminal.ansiBlue", Is(0xFF00_00EE), Is(0xFF04_51A5)),
    ("terminal.ansiBrightBlack", Is(0xFF7F_7F7F), Is(0xFF66_6666)),
    ("terminal.ansiBrightBlue", Is(0xFF5C_5CFF), Is(0xFF04_51A5)),
    ("terminal.ansiBrightCyan", Is(0xFF00_FFFF), Is(0xFF05_98BC)),
    ("terminal.ansiBrightGreen", Is(0xFF00_FF00), Is(0xFF00_BC00)),
    ("terminal.ansiBrightMagenta", Is(0xFFFF_00FF), Is(0xFFBC_05BC)),
    ("terminal.ansiBrightRed", Is(0xFFFF_0000), Is(0xFFCD_3131)),
    ("terminal.ansiBrightWhite", Is(0xFFFF_FFFF), Is(0xFFA5_A5A5)),
    ("terminal.ansiBrightYellow", Is(0xFFFF_FF00), Is(0xFFB5_BA00)),
    ("terminal.ansiCyan", Is(0xFF00_CDCD), Is(0xFF05_98BC)),
    ("terminal.ansiGreen", Is(0xFF00_CD00), Is(0xFF13_6C13)),
    ("terminal.ansiMagenta", Is(0xFFCD_00CD), Is(0xFFBC_05BC)),
    ("terminal.ansiRed", Is(0xFFCD_0000), Is(0xFFCD_3131)),
    ("terminal.ansiWhite", Is(0xFFE5_E5E5), Is(0xFF55_5555)),
    ("terminal.ansiYellow", Is(0xFFCD_CD00), Is(0xFF94_9800)),
    ("terminal.foreground", Is(0xFFFF_FFFF), Is(0xFF29_2929)),
    ("textBlockQuote.background", Is(0), Is(0xFFF2_F2F2)),
    ("textBlockQuote.border", Is(0xFFFF_FFFF), Is(0xFF29_2929)),
    ("textCodeBlock.background", Is(0xFF00_0000), Is(0xFFF2_F2F2)),
    ("textLink.activeForeground", Is(0xFF21_A6FF), Is(0xFF0F_4A85)),
    ("textLink.foreground", Is(0xFF21_A6FF), Is(0xFF0F_4A85)),
    ("textPreformat.background", Is(0), Is(0xFF09_345F)),
    ("textPreformat.foreground", Is(0xFFFF_FFFF), Is(0xFFFF_FFFF)),
    ("textSeparator.foreground", Is(0xFF00_0000), Is(0xFF29_2929)),
    ("titleBar.activeBackground", Is(0xFF00_0000), Is(0xFFFF_FFFF)),
    ("titleBar.activeForeground", Is(0xFFFF_FFFF), Is(0xFF29_2929)),
    ("titleBar.border", Like("contrastBorder"), Like("contrastBorder")),
    ("toolbar.hoverBackground", Is(0), Is(0)),
    ("toolbar.hoverOutline", Like("contrastActiveBorder"), Like("contrastActiveBorder")),
    ("tree.inactiveIndentGuidesStroke", Is(0x66A9_A9A9), Is(0x66A5_A5A5)),
    ("widget.border", Like("contrastBorder"), Like("contrastBorder")),
    ("widget.shadow", Is(0), Is(0)),
];

/// Añade a los colores que escribió el tema los que faltan.
pub(crate) fn fill(colors: &mut HashMap<String, u32>, is_dark: bool) {
    for (name, ..) in &COLORS {
        let color = color_of(name, colors, is_dark);
        colors.insert((*name).to_owned(), color);
    }
}

fn color_of(name: &str, colors: &HashMap<String, u32>, is_dark: bool) -> u32 {
    if let Some(color) = colors.get(name) {
        return *color;
    }
    let Ok(at) = COLORS.binary_search_by_key(&name, |row| row.0) else { return 0 };
    match if is_dark { &COLORS[at].1 } else { &COLORS[at].2 } {
        Is(color) => *color,
        Like(other) => color_of(other, colors, is_dark),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_name_is_in_its_place_and_every_reference_exists() {
        assert!(COLORS.is_sorted_by_key(|row| row.0));
        for (name, dark, light) in &COLORS {
            for shade in [dark, light] {
                if let Like(other) = shade {
                    assert!(COLORS.binary_search_by_key(other, |row| row.0).is_ok(), "{name} -> {other}");
                }
            }
        }
    }

    #[test]
    fn what_the_theme_says_reaches_what_follows_it() {
        let mut colors = HashMap::from([("contrastBorder".to_owned(), 7)]);
        fill(&mut colors, true);
        assert_eq!((colors["sideBar.border"], colors["checkbox.border"], colors["focusBorder"]), (7, 7, 0xFFF3_8518));
    }
}
