//! Syntax highlighting (Tier 1 Tree-sitter + Tier 2 syntect regex-fancy),
//! VS Code theme loading, safe `.vsix` importer, and `settings.json` support.

pub mod icons;
pub mod settings;
pub mod textmate;
pub mod theme;
pub mod treesitter;
pub mod vsix;

use thiserror::Error;

pub use icons::{FileIcon, IconThemeRegistry};
pub use settings::EditorSettings;
pub use textmate::{TextMateDocCache, TextMateEngine};
pub use theme::{
    parse_vscode_hex_to_argb, ThemeRegistry, WorkbenchThemeColors, STYLE_BOLD, STYLE_ITALIC,
    STYLE_STRIKETHROUGH, STYLE_UNDERLINE,
};
pub use treesitter::{DocumentSymbol, TreeSitterDoc, TreeSitterRegistry};
pub use vsix::{
    import_vsix_bytes, import_vsix_file, scan_installed_extensions, uninstall_extension_dir,
    InstalledExtensionInfo, VsixIconThemeRef, VsixImportReport,
};

/// Errors produced when loading themes, grammars, or `.vsix` packages.
#[derive(Debug, Error)]
pub enum SyntaxError {
    #[error("unknown built-in theme: {0}")]
    UnknownTheme(String),
    #[error("failed to parse theme JSON: {0}")]
    InvalidJson(#[from] serde_json::Error),
    #[error("invalid VS Code hex color '{0}'")]
    InvalidHexColor(String),
    #[error("I/O error: {0}")]
    Io(String),
    #[error("VSIX security rejection: {0}")]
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

/// Resolves overlapping syntax spans into clean sorted, non-overlapping slices,
/// giving priority to narrower (more specific) AST/scope spans.
pub fn flatten_byte_spans(mut spans: Vec<ByteStyleSpan>) -> Vec<ByteStyleSpan> {
    if spans.is_empty() {
        return spans;
    }
    spans.sort_by_key(|s| (s.start_byte, std::cmp::Reverse(s.end_byte - s.start_byte)));
    let mut out: Vec<ByteStyleSpan> = Vec::with_capacity(spans.len());

    for span in spans {
        if span.start_byte >= span.end_byte {
            continue;
        }
        if let Some(prev) = out.last_mut() {
            if span.start_byte < prev.end_byte {
                // Narrower inner span replaces overlapping tail of previous outer span.
                if span.start_byte == prev.start_byte {
                    *prev = span;
                } else {
                    let prev_end = prev.end_byte;
                    let prev_fg = prev.fg_argb;
                    let prev_flags = prev.style_flags;
                    prev.end_byte = span.start_byte;
                    out.push(span);
                    if prev_end > span.end_byte {
                        out.push(ByteStyleSpan {
                            start_byte: span.end_byte,
                            end_byte: prev_end,
                            fg_argb: prev_fg,
                            style_flags: prev_flags,
                        });
                    }
                }
                continue;
            }
        }
        out.push(span);
    }

    out
}

#[cfg(test)]
mod tests {
    use super::*;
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
    fn loads_builtin_dark_and_light_modern_themes_with_token_colors() {
        let dark = ThemeRegistry::load_builtin("Dark Modern").unwrap();
        assert!(dark.is_dark);
        assert_eq!(dark.editor_bg, 0xFF1F_1F1F);
        let (comment_fg, comment_style) = dark.resolve_scope_style("comment.line");
        assert_eq!(comment_fg, 0xFF6A_9955);
        assert_ne!(comment_style & STYLE_ITALIC, 0);

        let light = ThemeRegistry::load_builtin("light_modern").unwrap();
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
        let parsed = ThemeRegistry::from_json_str(jsonc, None).expect("jsonc parses");
        assert_eq!(parsed.editor_bg, 0xFF28_2A36);
        assert_eq!(parsed.editor_fg, 0xFFCC_CCCC);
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
    fn syntect_pure_rust_highlights_tier2_languages() {
        let tm = TextMateEngine::new();
        let dark = ThemeRegistry::load_builtin("Dark Modern").unwrap();
        let lua_src = vec![
            "local function greet(name)\n".to_owned(),
            "  print(\"Hola \" .. name)\n".to_owned(),
            "end\n".to_owned(),
        ];
        let syn = tm.find_syntax("lua", Some("init.lua"));
        let mut cache = TextMateDocCache::default();
        let lines = tm.highlight_lines(syn, &mut cache, &lua_src, 0, 3, &dark);
        assert_eq!(lines.len(), 3);
        assert!(!lines[0].is_empty());
    }

    #[test]
    fn vsix_importer_accepts_theme_drops_scripts_and_blocks_zip_slip() {
        let dir = tempdir().unwrap();

        // 1. Valid theme VSIX mixed with a JS file that must be ignored
        let mut buf = Vec::new();
        {
            let mut zw = ZipWriter::new(std::io::Cursor::new(&mut buf));
            let opts = SimpleFileOptions::default();
            zw.start_file("extension/package.json", opts).unwrap();
            zw.write_all(br#"{"name":"cat-demo","displayName":"Cat Demo","contributes":{"themes":[{"label":"Cat Demo Dark","path":"./themes/cat.json"}]}}"#).unwrap();
            zw.start_file("extension/themes/cat.json", opts).unwrap();
            zw.write_all(br##"{"name":"Cat Demo Dark","type":"dark","colors":{"editor.background":"#1E1E2E","editor.foreground":"#CDD6F4"}}"##).unwrap();
            zw.start_file("extension/out/extension.js", opts).unwrap();
            zw.write_all(b"console.log('ignored');").unwrap();
            zw.finish().unwrap();
        }
        let report = import_vsix_bytes(&buf, dir.path()).unwrap();
        assert_eq!(report.imported_themes, vec!["Cat Demo Dark"]);
        assert_eq!(report.ignored_scripts_count, 1);
        assert!(!dir.path().join("cat_demo/extension/out/extension.js").exists());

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
            import_vsix_bytes(&bad_buf, dir.path()),
            Err(SyntaxError::VsixSecurity(_))
        ));
    }

    #[test]
    fn incremental_treesitter_symbols_sticky_scroll_and_textmate_checkpoint_work() {
        let ts = TreeSitterRegistry::new();
        let src = "pub struct Engine {\n    x: i32,\n}\n\nimpl Engine {\n    pub fn run(&self) {\n        let a = 1;\n        let b = 2;\n    }\n}\n";
        let mut ts_doc = ts.parse_document("rust", src).unwrap();

        let syms = ts_doc.list_symbols_with(|s, e| std::str::from_utf8(src.as_bytes().get(s..e)?).ok().map(str::to_owned));
        assert!(syms.iter().any(|s| s.kind == "struct" && s.name == "Engine"));
        assert!(syms.iter().any(|s| s.kind == "impl" && s.name == "Engine"));
        assert!(syms.iter().any(|s| s.kind == "fn" && s.name == "run"));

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

        // TextMate checkpoint avoids touching lines before 128 on subsequent viewport read
        let tm = TextMateEngine::new();
        let dark = ThemeRegistry::load_builtin("Dark Modern").unwrap();
        let syn = tm.find_syntax("lua", Some("big.lua"));
        let mut cache = TextMateDocCache::default();
        let lines: Vec<String> = (0..150).map(|i| format!("local x_{i} = {i}\n")).collect();
        let _ = tm.highlight_lines_with(syn, &mut cache, lines.len(), 130, 140, &dark, |i| lines[i].clone());
        let mut min_touched = usize::MAX;
        let second = tm.highlight_lines_with(syn, &mut cache, lines.len(), 132, 138, &dark, |i| {
            min_touched = min_touched.min(i);
            lines[i].clone()
        });
        assert_eq!(second.len(), 6);
        assert!(min_touched >= 128, "expected checkpoint skip < 128, touched {min_touched}");

        // Settings save & load round-trip
        let dir = tempdir().unwrap();
        let settings_path = dir.path().join("settings.json");
        let mut s = EditorSettings::default();
        s.font_size = 18;
        s.sticky_scroll_enabled = false;
        assert!(!s.keyboard_suggestions);
        s.keyboard_suggestions = true;
        s.save_to_file(&settings_path).unwrap();
        let loaded = EditorSettings::load_layered(Some(&settings_path), None);
        assert_eq!(loaded.font_size, 18);
        assert!(!loaded.sticky_scroll_enabled);
        assert!(loaded.keyboard_suggestions);
    }
}
