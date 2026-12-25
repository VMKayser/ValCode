//! Syntax highlighting (Tier 1 Tree-sitter + Tier 2 TextMate grammars),
//! VS Code theme loading, safe `.vsix` importer, and `settings.json` support.

pub mod brackets;
mod bundled;
mod contrast;
pub mod extension_settings;
pub mod icons;
pub mod json_check;
pub mod jsonc;
pub mod manifest;
pub mod menus;
pub mod outline;
pub mod semantic;
pub mod language_settings;
pub mod settings;
pub mod settings_check;
pub mod snippets;
pub mod textmate;
pub mod css_color;
pub mod theme;
pub mod treesitter;
pub mod views;
pub mod vsix;
pub mod when;

use core_l10n::t;
use thiserror::Error;

pub use bundled::{bundled_languages, bundled_snippets};
pub use icons::{FileIcon, IconThemeRegistry};
pub use manifest::{describe_extension, ContributedLanguage, Contribution, ContributionItem, ExtensionDetails};
pub use settings::{default_theme, EditorSettings};
pub use textmate::{ContributedFile, GrammarSource, HighlightRequest, Highlighted, TextMateDocCache, TextMateEngine};
pub use theme::{
    parse_vscode_hex_to_argb, ThemeRegistry, WorkbenchThemeColors, STYLE_BOLD, STYLE_ITALIC,
    STYLE_ROUND, STYLE_STRIKETHROUGH, STYLE_SWATCH, STYLE_UNDERLINE,
};
pub use brackets::Bracket;
pub use snippets::{CodeSnippet, SnippetLibrary, SnippetSource};
pub use outline::{outline_of_markdown, OutlineSymbol};
pub use treesitter::{TreeSitterDoc, TreeSitterRegistry};
pub use vsix::{
    import_vsix, import_vsix_file, scan_installed_extensions, trust_extension_dir, uninstall_extension_dir,
    ContributedColor, InstalledExtensionInfo, VsixIconThemeRef,
};

/// Errors produced when loading themes, grammars, or `.vsix` packages.
#[derive(Debug, Error)]
pub enum SyntaxError {
    #[error("{}", t!("no hay ningún tema «{0}»", .0))]
    UnknownTheme(String),
    #[error("{}", t!("el JSON del tema no se entiende: {0}", .0))]
    InvalidJson(#[from] serde_json::Error),
    #[error("{}", t!("«{0}» no es un color hexadecimal de VS Code", .0))]
    InvalidHexColor(String),
    #[error("{}", t!("Error de I/O: {0}", .0))]
    Io(String),
    /// Una extensión que no se instala, y por qué.
    #[error("{0}")]
    VsixSecurity(String),
}

/// Highlight span expressed in UTF-8 byte offsets with pre-resolved Android ARGB color.
#[derive(Copy, Clone, Debug, Eq, PartialEq)]
pub struct ByteStyleSpan {
    pub start_byte: usize,
    pub end_byte: usize,
    pub fg_argb: u32,
    pub style_flags: u8,
}

/// Reparte lo que se pisa en tramos seguidos y en orden. Manda el tramo de más adentro y, entre dos
/// iguales, el último; al acabar, vuelve el color del que lo rodea.
pub fn flatten_byte_spans(mut spans: Vec<ByteStyleSpan>) -> Vec<ByteStyleSpan> {
    spans.retain(|span| span.start_byte < span.end_byte);
    spans.sort_by_key(|span| (span.start_byte, std::cmp::Reverse(span.end_byte)));
    let mut out: Vec<ByteStyleSpan> = Vec::with_capacity(spans.len());
    let mut paint = |range: std::ops::Range<usize>, span: &ByteStyleSpan| {
        if range.start < range.end {
            out.push(ByteStyleSpan { start_byte: range.start, end_byte: range.end, ..*span });
        }
    };
    // Los que rodean al punto por el que se va, del de fuera al de dentro.
    let mut open: Vec<ByteStyleSpan> = Vec::new();
    let mut at = 0;
    for span in spans {
        while let Some(inner) = open.pop_if(|inner| inner.end_byte <= span.start_byte) {
            paint(at..inner.end_byte, &inner);
            at = at.max(inner.end_byte);
        }
        if let Some(inner) = open.last() {
            paint(at..span.start_byte, inner);
        }
        at = span.start_byte;
        open.push(span);
    }
    while let Some(inner) = open.pop() {
        paint(at..inner.end_byte, &inner);
        at = at.max(inner.end_byte);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_innermost_colour_wins_and_the_outer_one_comes_back() {
        let span = |start_byte, end_byte, fg_argb| ByteStyleSpan { start_byte, end_byte, fg_argb, style_flags: 0 };
        let flat = |spans: &[ByteStyleSpan]| -> Vec<(usize, usize, u32)> {
            flatten_byte_spans(spans.to_vec()).iter().map(|s| (s.start_byte, s.end_byte, s.fg_argb)).collect()
        };
        // `f"a {b.c} d"`: una cadena, dentro una expresión y dentro un nombre.
        let nested = [span(0, 20, 1), span(5, 15, 2), span(7, 9, 3), span(9, 10, 4), span(30, 31, 5)];
        let expected = [(0, 5, 1), (5, 7, 2), (7, 9, 3), (9, 10, 4), (10, 15, 2), (15, 20, 1), (30, 31, 5)];
        assert_eq!(flat(&nested), expected);
        assert_eq!(flat(&flatten_byte_spans(nested.to_vec())), expected);
        assert_eq!(flat(&[span(0, 9, 1), span(0, 2, 2)]), [(0, 2, 2), (2, 9, 1)]);
        assert_eq!(flat(&[span(0, 4, 1), span(0, 4, 2), span(6, 6, 3)]), [(0, 4, 2)]);
        assert_eq!(flat(&[span(0, 4, 1), span(2, 6, 2)]), [(0, 2, 1), (2, 6, 2)]);
        assert!(flat(&[]).is_empty());
    }
    use core_languages::configuration::TokenKind;
    use std::io::Write;
    use tempfile::tempdir;
    use zip::write::SimpleFileOptions;
    use zip::ZipWriter;

    #[test]
    fn converts_vscode_hex_formats_to_android_argb() {
        assert_eq!(parse_vscode_hex_to_argb("#1F1F1F").unwrap(), 0xFF1F_1F1F);
        assert_eq!(parse_vscode_hex_to_argb("#264F7880").unwrap(), 0x8026_4F78);
        assert_eq!(parse_vscode_hex_to_argb("#abc").unwrap(), 0xFFAA_BBCC);
        assert!(parse_vscode_hex_to_argb("1F1F1F").is_err());
        assert!(parse_vscode_hex_to_argb("#12345").is_err());
    }

    #[test]
    fn a_theme_paints_the_terminal_and_the_rest_is_what_vs_code_would_use() {
        let light = ThemeRegistry::load_builtin("Light Modern").unwrap();
        assert_eq!((light.terminal_fg, light.terminal_bg), (0xFF3B_3B3B, light.panel_bg));
        assert_eq!((light.terminal_ansi.len(), light.terminal_ansi[2], light.terminal_ansi[15]), (16, 0xFF10_7C10, 0xFFA5_A5A5));

        let own = ThemeRegistry::from_json_str(r##"{"colors":{"terminal.background":"#101010","terminal.ansiRed":"#ff0000","terminalCursor.foreground":"#00ff00"}}"##).unwrap();
        assert_eq!((own.terminal_bg, own.terminal_ansi[1], own.terminal_cursor_bg, own.terminal_cursor_fg), (0xFF10_1010, 0xFFFF_0000, 0xFF00_FF00, 0xFF10_1010));
    }

    #[test]
    fn loads_builtin_dark_and_light_modern_themes_with_token_colors() {
        let dark = ThemeRegistry::load_builtin("Dark Modern").unwrap();
        assert!(dark.is_dark);
        assert_eq!(dark.editor_bg, 0xFF1F_1F1F);
        let (comment_fg, comment_style) = dark.resolve_scope_style("comment.line");
        assert_eq!(comment_fg, 0xFF6A_9955);
        assert_eq!(comment_style & STYLE_ITALIC, 0);

        let light = ThemeRegistry::default().get("Default light_modern").unwrap();
        assert!(!light.is_dark);
        assert_eq!(light.editor_bg, 0xFFFF_FFFF);

        let jsonc = r##"{
            // comment header
            "name": "JSONC Demo",
            "type": "dark",
            "colors": {
                "editor.background": "#282A36",
                "editor.foreground": null,
                "focusBorder": "invalid-ignored",
            },
            "tokenColors": [
                { "scope": ["comment"], "settings": { "foreground": "#6272A4", } },
            ],
        }"##;
        let parsed = ThemeRegistry::from_json_str(jsonc).expect("jsonc parses");
        assert_eq!(parsed.editor_bg, 0xFF28_2A36);
        assert_eq!(parsed.editor_fg, 0xFFBB_BBBB);
    }

    #[test]
    fn a_high_contrast_theme_brings_its_borders_and_the_others_have_none() {
        let dark = ThemeRegistry::load_builtin("Default High Contrast").unwrap();
        assert!(dark.is_dark && dark.is_high_contrast);
        assert_eq!((dark.contrast_border, dark.contrast_active_border, dark.side_bar_border), (0xFF6F_C3DF, 0xFFF3_8518, 0xFF6F_C3DF));
        // Lo seleccionado va sobre blanco: solo se lee en negro.
        assert_eq!((dark.editor_selection_bg, dark.editor_selection_fg, dark.editor_line_highlight_border), (0xFFFF_FFFF, 0xFF00_0000, 0xFFF3_8518));
        let light = ThemeRegistry::load_builtin("Default High Contrast Light").unwrap();
        assert!(!light.is_dark && light.is_high_contrast);
        assert_eq!((light.contrast_border, light.button_bg, light.button_fg), (0xFF0F_4A85, 0xFF0F_4A85, 0xFFFF_FFFF));
        for theme in [&dark, &light] {
            assert!([theme.diff_inserted_line_bg, theme.diff_removed_line_bg, theme.diff_inserted_text_bg, theme.diff_removed_text_bg].iter().all(|color| color >> 24 != 0));
        }

        let modern = ThemeRegistry::load_builtin("Dark Modern").unwrap();
        assert_eq!((modern.is_high_contrast, modern.contrast_border, modern.contrast_active_border, modern.editor_selection_fg), (false, 0, 0, 0));
        assert_eq!(modern.editor_line_highlight_border, 0xFF28_2828);
        let filled = ThemeRegistry::from_json_str(r##"{"colors":{"editor.lineHighlightBackground":"#333333"}}"##).unwrap();
        assert_eq!(filled.editor_line_highlight_border, 0);
    }

    #[test]
    fn every_treesitter_grammar_accepts_its_rules() {
        assert_eq!(TreeSitterRegistry::new().without_colors(), Vec::<&str>::new());
    }

    #[test]
    fn treesitter_highlights_rust_python_ts_and_kotlin() {
        let ts = TreeSitterRegistry::new();
        let dark = ThemeRegistry::load_builtin("Dark Modern").unwrap();

        let rust_src = "pub fn suma(a: i32) -> i32 { /* ok */ a + 1 }\n";
        let doc = ts.parse_document("rust", rust_src).unwrap();
        let spans = ts.highlight_range(&doc, rust_src.as_bytes(), 0, rust_src.len(), &dark);
        assert!(!spans.is_empty());

        let kt_src = "class Main { fun greet(name: String) = println(name) }\n";
        let kt_doc = ts.parse_document("kotlin", kt_src).unwrap();
        let kt_spans = ts.highlight_range(&kt_doc, kt_src.as_bytes(), 0, kt_src.len(), &dark);
        assert!(!kt_spans.is_empty());

        for lang in [
            "rust", "python", "javascript", "jsx", "typescript", "tsx", "c", "cpp", "go", "java",
            "json", "html", "css", "bash", "toml", "kotlin",
        ] {
            assert!(ts.supports(lang), "missing Tier 1 grammar for {lang}");
        }
    }

    #[test]
    fn textmate_grammars_highlight_tier2_languages() {
        let mut tm = TextMateEngine::new();
        let dark = ThemeRegistry::load_builtin("Dark Modern").unwrap();
        let lua_src = vec![
            "local function greet(name)\n".to_owned(),
            "  print(\"Hola \" .. name)\n".to_owned(),
            "end\n".to_owned(),
        ];
        let mut cache = TextMateDocCache::default();
        let request = HighlightRequest { language_id: "lua", lines: 0..3, theme: &dark, brackets: &[], deadline: None };
        let lines = tm.highlight_lines(request, &mut cache, |i| lua_src[i].clone()).spans;
        assert_eq!(lines.len(), 3);
        assert!(!lines[0].is_empty());
    }

    #[test]
    fn vsix_importer_accepts_theme_leaves_scripts_packed_and_blocks_zip_slip() {
        let dir = tempdir().unwrap();

        // 1. Valid theme VSIX mixed with a JS file nobody declares as its program
        let mut buf = Vec::new();
        {
            let mut zw = ZipWriter::new(std::io::Cursor::new(&mut buf));
            let opts = SimpleFileOptions::default();
            zw.start_file("extension/package.json", opts).unwrap();
            zw.write_all(br#"{"name":"cat-demo","displayName":"Cat Demo","icon":"images/logo.png","contributes":{"themes":[{"label":"Cat Demo Dark","path":"./themes/cat.json"}]}}"#).unwrap();
            zw.start_file("extension/themes/cat.json", opts).unwrap();
            zw.write_all(br##"{"name":"Cat Demo Dark","type":"dark","colors":{"editor.background":"#1E1E2E","editor.foreground":"#CDD6F4"}}"##).unwrap();
            zw.start_file("extension/images/logo.png", opts).unwrap();
            zw.start_file("extension/out/extension.js", opts).unwrap();
            zw.write_all(b"console.log('ignored');").unwrap();
            zw.finish().unwrap();
        }
        let extension = import_vsix(std::io::Cursor::new(&buf), dir.path()).unwrap();
        assert_eq!(extension.themes[0].name, "Cat Demo Dark");
        assert_eq!((extension.program, extension.is_trusted), (None, false));
        assert_eq!(extension.icon, Some(dir.path().join("cat-demo/extension/images/logo.png")));
        assert!(!dir.path().join("cat-demo/extension/out/extension.js").exists());

        // 2. ZIP Slip traversal must be rejected
        let mut bad_buf = Vec::new();
        {
            let mut zw = ZipWriter::new(std::io::Cursor::new(&mut bad_buf));
            let opts = SimpleFileOptions::default();
            zw.start_file("../../evil.json", opts).unwrap();
            zw.write_all(b"{}").unwrap();
            zw.finish().unwrap();
        }
        assert!(matches!(
            import_vsix(std::io::Cursor::new(&bad_buf), dir.path()),
            Err(SyntaxError::VsixSecurity(_))
        ));
    }

    fn vsix_of(files: &[(&str, &str)]) -> Vec<u8> {
        let mut buf = Vec::new();
        let mut zw = ZipWriter::new(std::io::Cursor::new(&mut buf));
        for (path, content) in files {
            zw.start_file(format!("extension/{path}"), SimpleFileOptions::default()).unwrap();
            zw.write_all(content.as_bytes()).unwrap();
        }
        zw.finish().unwrap();
        buf
    }

    #[test]
    fn extension_themes_follow_the_manifest_and_their_includes() {
        let dir = tempdir().unwrap();
        let manifest = |version: &str| {
            format!(
                r##"{{"name":"cat","publisher":"Acme","displayName":"%title%","version":"{version}","contributes":{{"themes":[
                    {{"label":"%light%","uiTheme":"vs","path":"./themes/light.json"}},
                    {{"label":"Roto","uiTheme":"vs-dark","path":"./themes/roto.json"}},
                    {{"label":"Escapa","uiTheme":"vs-dark","path":"./themes/escapa.json"}}]}}}}"##
            )
        };
        let files = |manifest: &str| {
            vsix_of(&[
                ("package.json", manifest),
                ("package.nls.json", r#"{"title":"Cat Themes","light":{"message":"Cat Light"}}"#),
                ("themes/base.json", r##"{"colors":{"editor.background":"#FAFAFA","sideBar.background":"#EEEEEE"},"tokenColors":[{"scope":"comment","settings":{"foreground":"#010203"}}],"semanticHighlighting":true,"semanticTokenColors":{"type":"#000001","enum":"#000002"}}"##),
                ("themes/light.json", r##"{"name":"otro","include":"./base.json","colors":{"sideBar.background":"#DDDDDD"},"semanticTokenColors":{"type":"#000003"}}"##),
                ("themes/roto.json", "{"),
                ("themes/escapa.json", r#"{"include":"../../../../fuera.json"}"#),
                ("README.md", "# Cat"),
            ])
        };
        std::fs::write(dir.path().join("fuera.json"), "{}").unwrap();
        // Como quedaba instalada antes: en una carpeta con su título.
        std::fs::create_dir_all(dir.path().join("cat_themes/extension")).unwrap();
        std::fs::write(dir.path().join("cat_themes/extension/package.json"), manifest("0.9.0")).unwrap();

        let extension = import_vsix(std::io::Cursor::new(files(&manifest("1.0.0"))), dir.path()).unwrap();
        let themes: Vec<_> = extension.themes.iter().map(|t| (t.name.as_str(), t.is_dark)).collect();
        assert_eq!(themes, [("Cat Light", false)]);
        let theme = &extension.themes[0];
        assert_eq!((theme.editor_bg, theme.side_bar_bg), (0xFFFA_FAFA, 0xFFDD_DDDD));
        assert_eq!(theme.token_rules.len(), 1);
        let color = |kind: &str| semantic::SemanticKinds::default().style_of(theme, kind, &[], "").fg_argb;
        assert_eq!((theme.semantic.is_on, color("type"), color("enum")), (true, Some(0xFF00_0003), Some(0xFF00_0002)));

        let installed = scan_installed_extensions(dir.path());
        assert_eq!(installed.len(), 1);
        assert_eq!((installed[0].id.as_str(), installed[0].slug.as_str()), ("Acme.cat", "acme.cat"));
        assert_eq!((installed[0].name.as_str(), installed[0].version.as_str()), ("Cat Themes", "1.0.0"));
        assert!(installed[0].files_dir.join("README.md").is_file());
        assert!(uninstall_extension_dir(dir.path(), "..").is_err());
        uninstall_extension_dir(dir.path(), "acme.cat").unwrap();
        assert!(scan_installed_extensions(dir.path()).is_empty());
    }

    #[test]
    fn a_program_is_kept_whole_and_only_runs_once_trusted() {
        let dir = tempdir().unwrap();
        let package = |version: &str| {
            let manifest = format!(
                r#"{{"name":"x","publisher":"Acme","version":"{version}","main":"./main","contributes":{{
                    "commands":[{{"command":"x.run","title":"%run%","category":"X"}},{{"command":"x.hidden","title":"No"}},{{"command":"x.untitled"}}],
                    "menus":{{"commandPalette":[{{"command":"x.hidden","when":"false"}},{{"command":"x.run","when":"editorFocus"}}]}}}}}}"#
            );
            vsix_of(&[("package.json", &manifest), ("package.nls.json", r#"{"run":"Run"}"#), ("main.js", "exports.activate = () => {}")])
        };
        let first = package("1.0.0");
        let extension = import_vsix(std::io::Cursor::new(&first), dir.path()).unwrap();
        assert_eq!(std::fs::read(extension.program.unwrap()).unwrap(), first);
        assert!(!extension.is_trusted && !dir.path().join("acme.x/extension/main.js").exists());
        let palette = crate::menus::menu(&[extension.menus], crate::menus::PALETTE, &|_| Some(true.into()));
        assert_eq!(palette.iter().map(|item| (item.command.as_str(), item.title.as_str())).collect::<Vec<_>>(), [("x.run", "X: Run")]);

        // La confianza es en quien la hace: sigue al actualizarla y se va al quitarla.
        trust_extension_dir(dir.path(), "acme.x", true).unwrap();
        assert!(import_vsix(std::io::Cursor::new(package("2.0.0")), dir.path()).unwrap().is_trusted);
        trust_extension_dir(dir.path(), "acme.x", false).unwrap();
        trust_extension_dir(dir.path(), "acme.x", false).unwrap();
        assert!(!scan_installed_extensions(dir.path())[0].is_trusted);
        trust_extension_dir(dir.path(), "acme.x", true).unwrap();
        uninstall_extension_dir(dir.path(), "acme.x").unwrap();
        assert!(!import_vsix(std::io::Cursor::new(package("2.0.0")), dir.path()).unwrap().is_trusted);
        assert!(trust_extension_dir(dir.path(), "../x", true).is_err());
    }

    #[test]
    fn a_manifest_describes_what_the_extension_contributes() {
        let manifest = r#"{"name":"x","main":"./out","categories":["Themes"],"repository":{"url":"git+https://g.h/x.git"},"bugs":"javascript:x",
            "contributes":{"commands":[{"command":"x.run","title":"%run%","category":"X"}],
            "keybindings":[{"command":"x.run","key":"ctrl+r"}],"configuration":{"properties":{"x.on":{"type":"boolean","default":true,"description":"Lo enciende"}}},
            "themes":[{"label":"X Dark","uiTheme":"vs-dark","path":"a.json"}],"menus":{"a":[]},"languages":[{"id":"x","extensions":[".x"],"filenames":["Xfile"]}]}}"#;
        let details = describe_extension(manifest, &[r#"{"run":"Ejecutar"}"#.to_owned()]).unwrap();
        assert!(details.has_code);
        assert_eq!((details.repository.as_str(), details.bugs.as_str()), ("https://g.h/x.git", ""));
        let points: Vec<_> = details.contributions.iter().map(|c| (c.point.as_str(), c.works)).collect();
        assert_eq!(points.len(), 4);
        assert!(points.contains(&("commands", true)) && points.contains(&("configuration", true)));
        let passive = describe_extension(&manifest.replace(r#""main":"./out","#, ""), &[]).unwrap();
        // Lo que se aprovecha va primero.
        assert_eq!(passive.contributions[0].point, "themes");
        assert!(!passive.has_code && !passive.contributions.iter().any(|c| c.works && c.point == "commands"));
        let of = |point: &str| &details.contributions.iter().find(|c| c.point == point).unwrap().items[0];
        assert_eq!((of("commands").description.as_str(), of("commands").detail.as_str()), ("X: Ejecutar", "ctrl+r"));
        assert_eq!((of("configuration").name.as_str(), of("configuration").detail.as_str()), ("x.on", "true"));
        assert_eq!(of("languages").detail, ".x, Xfile");
    }

    #[test]
    fn incremental_treesitter_sticky_scroll_and_textmate_checkpoint_work() {
        let ts = TreeSitterRegistry::new();
        let src = "pub struct Engine {\n    x: i32,\n}\n\nimpl Engine {\n    pub fn run(&self) {\n        let a = 1;\n        let b = 2;\n    }\n}\n";
        let mut ts_doc = ts.parse_document("rust", src).unwrap();

        let sticky = ts_doc.sticky_header_lines(7, 3);
        assert_eq!(sticky, vec![4, 5]);

        // Incremental edit: replace "1;" with "42;"
        let edited_src = src.replace("1;", "42;");
        let pos = src.find("1;").unwrap();
        let edit = tree_sitter::InputEdit {
            start_byte: pos,
            old_end_byte: pos + 1,
            new_end_byte: pos + 2,
            start_position: tree_sitter::Point { row: 6, column: 16 },
            old_end_position: tree_sitter::Point { row: 6, column: 17 },
            new_end_position: tree_sitter::Point { row: 6, column: 18 },
        };
        assert!(ts.reparse_incremental(&mut ts_doc, &[edit], |b| {
            edited_src.as_bytes().get(b..).unwrap_or(&[])
        }));
        let full_fresh = ts.parse_document("rust", &edited_src).unwrap();
        assert_eq!(ts_doc.tree.root_node().to_sexp(), full_fresh.tree.root_node().to_sexp());

        // Tras editar solo se rehace lo que cambia, y lo largo se reparte en varias veces.
        let dark = ThemeRegistry::load_builtin("Dark Modern").unwrap();
        let mut tm = TextMateEngine::new();
        let mut lines: Vec<String> = (0..300).map(|i| format!("local value_{i} = {i} -- {i}")).collect();
        let mut cache = TextMateDocCache::default();
        let mut read = |cache: &mut TextMateDocCache, lines: &[String], shown: std::ops::Range<usize>, deadline| {
            let mut touched = Vec::new();
            let request = HighlightRequest { language_id: "lua", lines: shown, theme: &dark, brackets: &[], deadline };
            let found = tm.highlight_lines(request, cache, |i| {
                touched.push(i);
                lines[i].clone()
            });
            (found.spans, touched, found.is_pending)
        };
        let now = std::time::Instant::now();
        let (guessed, touched, is_pending) = read(&mut cache, &lines, 130..140, Some(now));
        assert!(is_pending && touched.len() == 11 && guessed[0].len() > 3, "{touched:?}");
        let (shown, touched, is_pending) = read(&mut cache, &lines, 130..140, None);
        assert_eq!((shown == guessed, touched.len(), is_pending), (true, 139, false));
        assert!(read(&mut cache, &lines, 132..138, None).1.is_empty());

        lines[50] = "local uno = 1".to_owned();
        lines.insert(51, "local dos = 2".to_owned());
        cache.edit(50, 0, 1);
        let (after, touched, _) = read(&mut cache, &lines, 131..141, None);
        assert_eq!((after == shown, touched), (true, vec![50, 51]));

        // Abrir un comentario cambia todo lo de abajo, y mientras se llega se ve como estaba.
        lines[52] = "--[[".to_owned();
        cache.edit(52, 0, 0);
        assert!(read(&mut cache, &lines, 131..141, Some(now)).0 == shown);
        let (commented, touched, _) = read(&mut cache, &lines, 131..141, None);
        assert_eq!((commented[0].len(), touched.len()), (1, 88));
        lines.splice(51..53, ["fin".to_owned()]);
        cache.edit(51, 1, 0);
        assert!(read(&mut cache, &lines, 130..140, None).0 == shown);
    }

    #[test]
    fn tree_sitter_brackets_and_token_kinds() {
        let registry = TreeSitterRegistry::new();
        let pairs = [("{", "}"), ("(", ")"), ("<", ">"), ("[", "]")].map(|(a, b)| (a.to_owned(), b.to_owned()));
        let source = "f({\n  a: '(', // (\n  b: g<X>(`${[1]}` < 2),\n}))";
        let doc = registry.parse_document("typescript", source).unwrap();
        let levels = |range: std::ops::Range<usize>| -> Vec<(&str, Option<u32>)> {
            doc.brackets_in(range, &pairs).into_iter().map(|b| (&source[b.range], b.level)).collect()
        };
        let second = source.find("b:").unwrap();
        let last = source.find("}))").unwrap();
        let inside = [("<", 2), (">", 2), ("(", 2), ("{", 3), ("[", 4), ("]", 4), ("}", 3), (")", 2)].map(|(b, level)| (b, Some(level)));
        assert_eq!(levels(second..last), inside);
        assert_eq!(levels(last..source.len()), [("}", Some(1)), (")", Some(0)), (")", None)]);
        assert_eq!(levels(0..source.len()).len(), 13);

        let source = "f(() => a >> b)";
        let doc = registry.parse_document("typescript", source).unwrap();
        assert_eq!(doc.brackets_in(0..source.len(), &pairs).len(), 4);

        // El analizador cierra el objeto donde falta la coma, pero la llave escrita sigue teniendo pareja.
        let source = "{\n  \"a\": \"b\"\n  \"c\": [false],\n}\n";
        let doc = registry.parse_document("json", source).unwrap();
        let found: Vec<_> = doc.brackets_in(0..source.len(), &pairs).into_iter().map(|b| (&source[b.range], b.level)).collect();
        assert_eq!(found, [("{", Some(0)), ("[", Some(1)), ("]", Some(1)), ("}", Some(0))]);

        let source = "let a = \"x{y}\"; // z\nlet b = /* c */ 'd';";
        let doc = registry.parse_document("rust", source).unwrap();
        let kind = |text: &str| {
            let at = source.find(text).unwrap() + text.len();
            doc.token_kind_at(at, source[..at].rsplit('\n').next().unwrap())
        };
        assert_eq!([kind("let a = "), kind("\"x"), kind("y}\"")], [TokenKind::Code, TokenKind::String, TokenKind::Code]);
        assert_eq!([kind("// z"), kind("/* c"), kind("c */")], [TokenKind::Comment, TokenKind::Comment, TokenKind::Code]);
    }
}
