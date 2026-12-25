//! Los colores de lo que un servidor de lenguaje sabe de cada nombre: si es un parámetro, una constante, un
//! tipo… El tema puede darles los suyos (`semanticTokenColors`); lo que no dice sale del ámbito de TextMate
//! que más se le parece, como en VS Code.

use std::collections::HashMap;
use std::sync::LazyLock;

use serde_json::{json, Map, Value};

use crate::theme::{parse_font_style, parse_vscode_hex_to_argb, WorkbenchThemeColors};
use crate::{STYLE_BOLD, STYLE_ITALIC, STYLE_STRIKETHROUGH, STYLE_UNDERLINE};

const ANY: &str = "*";
/// Unas clases están dentro de otras; más allá de esto es un ciclo.
const MAX_PARENTS: usize = 8;

/// Lo que cambia de un trozo de texto. Lo que no dice se queda como estaba.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct SemanticStyle {
    pub fg_argb: Option<u32>,
    /// De qué estilos habla, y cuáles de esos pone.
    pub style_mask: u8,
    pub style_flags: u8,
}

impl SemanticStyle {
    pub fn is_empty(&self) -> bool {
        self.fg_argb.is_none() && self.style_mask == 0
    }

    fn with_font_style(fg_argb: Option<u32>, flags: Option<u8>) -> Self {
        const ALL: u8 = STYLE_BOLD | STYLE_ITALIC | STYLE_UNDERLINE | STYLE_STRIKETHROUGH;
        Self { fg_argb, style_mask: flags.map_or(0, |_| ALL), style_flags: flags.unwrap_or(0) }
    }
}

/// `clase.modificador:lenguaje`, con `*` para cualquier clase.
#[derive(Clone, Debug, Eq, PartialEq)]
struct Selector {
    kind: String,
    modifiers: Vec<String>,
    language: Option<String>,
}

impl Selector {
    fn parse(text: &str, language: Option<&str>) -> Option<Self> {
        let (rest, own_language) = text.split_once(':').map_or((text, None), |(rest, language)| (rest, Some(language)));
        let mut parts = rest.split('.').map(str::to_owned);
        let kind = parts.next().filter(|kind| !kind.is_empty())?;
        Some(Self { kind, modifiers: parts.collect(), language: own_language.or(language).map(str::to_owned) })
    }

    /// Lo bien que le va, cuanto más concreto más. `lineage`: su clase y las que la contienen.
    fn score(&self, lineage: &[&str], modifiers: &[String], language: &str) -> Option<usize> {
        if self.language.as_ref().is_some_and(|own| own != language) || !self.modifiers.iter().all(|modifier| modifiers.contains(modifier)) {
            return None;
        }
        let of_kind = if self.kind == ANY { 0 } else { 100 - lineage.iter().position(|kind| *kind == self.kind)? };
        Some(if self.language.is_some() { 10 } else { 0 } + of_kind + self.modifiers.len() * 100)
    }
}

/// Lo que dice el tema.
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct SemanticColors {
    /// El tema está pensado para esto.
    pub is_on: bool,
    rules: Vec<(Selector, SemanticStyle)>,
}

impl SemanticColors {
    pub(crate) fn new(is_on: bool, colors: &Map<String, Value>) -> Self {
        let rules = colors.iter().filter_map(|(selector, value)| Some((Selector::parse(selector, None)?, written_style(value)?)));
        Self { is_on, rules: rules.collect() }
    }
}

fn written_style(value: &Value) -> Option<SemanticStyle> {
    let color = |value: &Value| parse_vscode_hex_to_argb(value.as_str()?).ok();
    let Value::Object(style) = value else {
        return Some(SemanticStyle { fg_argb: Some(color(value)?), ..SemanticStyle::default() });
    };
    let fg_argb = style.get("foreground").and_then(color);
    if let Some(font_style) = style.get("fontStyle").and_then(Value::as_str) {
        return Some(SemanticStyle::with_font_style(fg_argb, Some(parse_font_style(font_style))));
    }
    let mut found = SemanticStyle { fg_argb, ..SemanticStyle::default() };
    for (name, flag) in [("bold", STYLE_BOLD), ("italic", STYLE_ITALIC), ("underline", STYLE_UNDERLINE), ("strikethrough", STYLE_STRIKETHROUGH)] {
        if let Some(is_on) = style.get(name).and_then(Value::as_bool) {
            found.style_mask |= flag;
            found.style_flags |= if is_on { flag } else { 0 };
        }
    }
    (!found.is_empty()).then_some(found)
}

/// Las clases que se conocen: cuál está dentro de cuál y a qué ámbitos de TextMate se parecen.
#[derive(Clone, Debug)]
pub struct SemanticKinds {
    parents: HashMap<String, String>,
    scopes: Vec<(Selector, Vec<String>)>,
}

/// Las de VS Code (`tokenClassificationRegistry.ts`).
const STANDARD: [(&str, &[&str]); 33] = [
    ("comment", &["comment"]),
    ("string", &["string"]),
    ("keyword", &["keyword.control"]),
    ("number", &["constant.numeric"]),
    ("regexp", &["constant.regexp"]),
    ("operator", &["keyword.operator"]),
    ("namespace", &["entity.name.namespace"]),
    ("type", &["entity.name.type", "support.type"]),
    ("struct", &["entity.name.type.struct"]),
    ("class", &["entity.name.type.class", "support.class"]),
    ("interface", &["entity.name.type.interface"]),
    ("enum", &["entity.name.type.enum"]),
    ("typeParameter", &["entity.name.type.parameter"]),
    ("function", &["entity.name.function", "support.function"]),
    ("method", &["entity.name.function.member", "support.function"]),
    ("macro", &["entity.name.function.preprocessor"]),
    ("variable", &["variable.other.readwrite", "entity.name.variable"]),
    ("parameter", &["variable.parameter"]),
    ("property", &["variable.other.property"]),
    ("enumMember", &["variable.other.enummember"]),
    ("event", &["variable.other.event"]),
    ("decorator", &["entity.name.decorator", "entity.name.function"]),
    ("variable.readonly", &["variable.other.constant"]),
    ("property.readonly", &["variable.other.constant.property"]),
    ("type.defaultLibrary", &["support.type"]),
    ("class.defaultLibrary", &["support.class"]),
    ("interface.defaultLibrary", &["support.class"]),
    ("variable.defaultLibrary", &["support.variable", "support.other.variable"]),
    ("variable.defaultLibrary.readonly", &["support.constant"]),
    ("property.defaultLibrary", &["support.variable.property"]),
    ("property.defaultLibrary.readonly", &["support.constant.property"]),
    ("function.defaultLibrary", &["support.function"]),
    ("member.defaultLibrary", &["support.function"]),
];

/// Lo que aporta la extensión rust-analyzer: en ValCode su servidor funciona sin ella.
static RUST: LazyLock<Value> = LazyLock::new(|| {
    let kinds = |parent: &str, names: &[&str]| names.iter().map(|name| json!({ "id": name, "superType": parent })).collect::<Vec<_>>();
    let groups = [
        kinds("punctuation", &["angle", "attributeBracket", "brace", "bracket", "colon", "comma", "dot", "macroBang", "operator", "parenthesis", "semicolon"]),
        kinds("operator", &["arithmetic", "bitwise", "comparison", "logical"]),
        kinds("keyword", &["boolean", "selfKeyword", "selfTypeKeyword"]),
        kinds("attribute", &["builtinAttribute", "derive", "deriveHelper"]),
        kinds("type", &["builtinType", "typeAlias", "union"]),
        kinds("variable", &["const", "static"]),
        kinds("string", &["character"]),
        kinds("macro", &["procMacro"]),
        kinds("decorator", &["toolModule"]),
    ];
    json!({
        "semanticTokenTypes": groups.concat(),
        "semanticTokenScopes": [{ "language": "rust", "scopes": {
            "attribute": ["meta.attribute.rust"],
            "boolean": ["constant.language.boolean.rust"],
            "builtinType": ["support.type.primitive.rust"],
            "constParameter": ["constant.other.caps.rust"],
            "enum": ["entity.name.type.enum.rust"],
            "formatSpecifier": ["punctuation.section.embedded.rust"],
            "function": ["entity.name.function.rust"],
            "interface": ["entity.name.type.trait.rust"],
            "keyword": ["keyword.other.rust"],
            "keyword.controlFlow": ["keyword.control.rust"],
            "lifetime": ["storage.modifier.lifetime.rust"],
            "macroBang": ["entity.name.function.macro.rust"],
            "method": ["entity.name.function.rust"],
            "struct": ["entity.name.type.struct.rust"],
            "typeAlias": ["entity.name.type.declaration.rust"],
            "union": ["entity.name.type.union.rust"],
            "variable": ["variable.other.rust"],
            "variable.constant": ["variable.other.constant.rust"],
            "*.mutable": ["markup.underline"],
        } }]
    })
});

impl Default for SemanticKinds {
    fn default() -> Self {
        let selector = |text: &str| Selector::parse(text, None);
        let scopes = STANDARD.iter().filter_map(|(kind, scopes)| Some((selector(kind)?, scopes.iter().map(|&scope| scope.to_owned()).collect())));
        let mut kinds = Self { parents: HashMap::from([("member".to_owned(), "method".to_owned())]), scopes: scopes.collect() };
        kinds.add(&RUST);
        kinds
    }
}

impl SemanticKinds {
    /// Las que añade una extensión en `contributes`.
    pub fn add(&mut self, contributes: &Value) {
        let list = |point: &str| contributes.get(point).and_then(Value::as_array).into_iter().flatten();
        for kind in list("semanticTokenTypes") {
            if let (Some(id), Some(parent)) = (kind["id"].as_str(), kind["superType"].as_str()) {
                self.parents.insert(id.to_owned(), parent.to_owned());
            }
        }
        for group in list("semanticTokenScopes") {
            for (selector, scopes) in group["scopes"].as_object().into_iter().flatten() {
                let Some(selector) = Selector::parse(selector, group["language"].as_str()) else { continue };
                // Solo cuenta el ámbito de dentro.
                let innermost = |scopes: &Value| scopes.as_str()?.split_whitespace().next_back().map(str::to_owned);
                self.scopes.push((selector, scopes.as_array().into_iter().flatten().filter_map(innermost).collect()));
            }
        }
    }

    /// Cómo se pinta `kind` con esos `modifiers`.
    pub fn style_of(&self, theme: &WorkbenchThemeColors, kind: &str, modifiers: &[String], language: &str) -> SemanticStyle {
        let lineage: Vec<&str> = std::iter::successors(Some(kind), |kind| self.parents.get(*kind).map(String::as_str)).take(MAX_PARENTS).collect();
        let mut found = Best::default();
        for (selector, style) in &theme.semantic.rules {
            if let Some(score) = selector.score(&lineage, modifiers, language) {
                found.take(score, style);
            }
        }
        // Lo del tema va por delante de cualquier ámbito.
        found.settle();
        for (selector, scopes) in &self.scopes {
            let Some(score) = selector.score(&lineage, modifiers, language) else { continue };
            let of_scope = |scope: &String| match theme.style_of_scope(scope, std::iter::empty()) {
                (None, None) => None,
                (fg_argb, flags) => Some(SemanticStyle::with_font_style(fg_argb, flags)),
            };
            if let Some(style) = scopes.iter().find_map(of_scope) {
                found.take(score, &style);
            }
        }
        found.style
    }
}

/// Lo mejor hasta ahora, para el color y para cada estilo por separado.
#[derive(Default)]
struct Best {
    style: SemanticStyle,
    of_color: usize,
    of_flag: [usize; 8],
}

impl Best {
    fn take(&mut self, score: usize, style: &SemanticStyle) {
        if style.fg_argb.is_some() && score >= self.of_color {
            (self.style.fg_argb, self.of_color) = (style.fg_argb, score);
        }
        for (bit, best) in self.of_flag.iter_mut().enumerate().filter(|(bit, _)| style.style_mask >> bit & 1 != 0) {
            if score >= *best {
                *best = score;
                self.style.style_mask |= 1 << bit;
                self.style.style_flags = self.style.style_flags & !(1 << bit) | style.style_flags & 1 << bit;
            }
        }
    }

    /// Lo que ya se sabe no lo cambia nadie más.
    fn settle(&mut self) {
        if self.style.fg_argb.is_some() {
            self.of_color = usize::MAX;
        }
        for (_, best) in self.of_flag.iter_mut().enumerate().filter(|(bit, _)| self.style.style_mask >> bit & 1 != 0) {
            *best = usize::MAX;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ThemeRegistry;

    fn style(theme: &WorkbenchThemeColors, kind: &str, modifiers: &[&str], language: &str) -> SemanticStyle {
        let modifiers: Vec<String> = modifiers.iter().map(|&modifier| modifier.to_owned()).collect();
        SemanticKinds::default().style_of(theme, kind, &modifiers, language)
    }

    #[test]
    fn names_get_the_colors_of_dark_modern() {
        let theme = ThemeRegistry::load_builtin("Dark Modern").unwrap();
        assert!(theme.semantic.is_on);
        let color = |kind: &str, modifiers: &[&str], language: &str| style(&theme, kind, modifiers, language).fg_argb;
        assert_eq!(color("variable", &["declaration"], "typescript"), Some(0xFF9C_DCFE));
        assert_eq!(color("variable", &["declaration", "readonly"], "typescript"), Some(0xFF4F_C1FF));
        assert_eq!(color("function", &[], "typescript"), Some(0xFFDC_DCAA));
        assert_eq!(color("member", &[], "typescript"), Some(0xFFDC_DCAA));
        assert_eq!(color("class", &["defaultLibrary"], "typescript"), Some(0xFF4E_C9B0));
        // Lo dice el tema, no un ámbito.
        assert_eq!(color("numberLiteral", &[], "cpp"), Some(0xFFB5_CEA8));
        // En Rust, `fn` y `let` no son de los que cambian el rumbo.
        assert_eq!((color("keyword", &[], "rust"), color("keyword", &["controlFlow"], "rust")), (Some(0xFF56_9CD6), Some(0xFFC5_86C0)));
        assert_eq!(color("selfKeyword", &[], "rust"), color("keyword", &[], "rust"));
        let mutable = style(&theme, "variable", &["mutable"], "rust");
        assert_eq!((mutable.fg_argb, mutable.style_flags), (Some(0xFF9C_DCFE), STYLE_UNDERLINE));
        assert!(style(&theme, "inventado", &[], "rust").is_empty());
    }

    #[test]
    fn the_theme_says_what_wins() {
        let theme = |colors: Value| {
            let theme = json!({
                "semanticHighlighting": true, "semanticTokenColors": colors,
                "tokenColors": [{ "scope": "variable", "settings": { "foreground": "#010101", "fontStyle": "bold" } }],
            });
            ThemeRegistry::from_json_str(&theme.to_string()).unwrap()
        };
        let colors = theme(json!({
            "variable": "#111111", "variable:rust": "#222222", "*.static": { "italic": true }, "variable.static": { "foreground": "#333333" },
            "type": { "foreground": "#444444", "fontStyle": "underline" }, "malo": 7, "": "#555555",
        }));
        let of = |kind: &str, modifiers: &[&str], language: &str| {
            let found = style(&colors, kind, modifiers, language);
            (found.fg_argb.map(|argb| argb & 0xFF), found.style_flags)
        };
        assert_eq!(of("variable", &[], "go"), (Some(0x11), STYLE_BOLD));
        assert_eq!(of("variable", &[], "rust"), (Some(0x22), STYLE_BOLD));
        assert_eq!(of("variable", &["static"], "rust"), (Some(0x33), STYLE_BOLD | STYLE_ITALIC));
        assert_eq!(of("builtinType", &[], "rust"), (Some(0x44), STYLE_UNDERLINE));
        assert_eq!(of("static", &[], "rust"), (Some(0x22), STYLE_BOLD));
        assert_eq!(of("", &[], "rust"), (None, 0));
        assert!(!ThemeRegistry::from_json_str("{}").unwrap().semantic.is_on);
    }

    #[test]
    fn an_extension_adds_its_own_kinds() {
        let theme = ThemeRegistry::load_builtin("Dark Modern").unwrap();
        let mut kinds = SemanticKinds::default();
        kinds.add(&json!({
            "semanticTokenTypes": [{ "id": "receta", "superType": "class" }, { "id": "vuelta", "superType": "vuelta" }, 3],
            "semanticTokenScopes": [{ "language": "cocina", "scopes": { "sal": ["nada.de.nada", "source.x keyword.control.sal"], "azúcar": 1 } }],
        }));
        let color = |kind: &str, language: &str| kinds.style_of(&theme, kind, &[], language).fg_argb;
        assert_eq!(color("receta", "cocina"), Some(0xFF4E_C9B0));
        assert_eq!((color("sal", "cocina"), color("sal", "otro")), (Some(0xFFC5_86C0), None));
        assert_eq!(color("vuelta", "cocina"), None);
    }
}
