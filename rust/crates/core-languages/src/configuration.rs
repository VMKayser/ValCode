//! Cómo se escribe en cada lenguaje, según el `language-configuration.json` de VS Code: qué se
//! cierra solo, qué rodea a una selección, cómo se sangra y cómo se comenta.

use fancy_regex::Regex;
use serde_json::{json, Map, Value};
use std::sync::OnceLock;

/// En qué clase de texto está el cursor.
#[derive(Copy, Clone, Debug, Default, Eq, PartialEq)]
pub enum TokenKind {
    #[default]
    Code,
    String,
    Comment,
}

pub type Pair = (String, String);

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AutoClosingPair {
    pub open: String,
    pub close: String,
    /// Dónde no se cierra solo.
    pub not_in: Vec<TokenKind>,
}

/// Una expresión de JavaScript, que se compila la primera vez que hace falta.
#[derive(Clone, Debug)]
pub struct Pattern {
    source: String,
    regex: OnceLock<Option<Regex>>,
}

impl Eq for Pattern {}

impl PartialEq for Pattern {
    fn eq(&self, other: &Self) -> bool {
        self.source == other.source
    }
}

impl Pattern {
    /// Un texto o `{ "pattern": …, "flags": "i" }`.
    fn of(value: Option<&Value>) -> Option<Self> {
        let value = value?;
        let source = value.as_str().or_else(|| value.get("pattern")?.as_str())?;
        let ignores_case = value.get("flags").and_then(Value::as_str).is_some_and(|flags| flags.contains('i'));
        Some(Self { source: format!("{}{source}", if ignores_case { "(?i)" } else { "" }), regex: OnceLock::new() })
    }

    pub fn matches(&self, text: &str) -> bool {
        let regex = self.regex.get_or_init(|| Regex::new(&self.source).ok());
        regex.as_ref().is_some_and(|regex| regex.is_match(text).unwrap_or(false))
    }
}

/// Qué le pasa a la línea nueva respecto de la de arriba.
#[derive(Copy, Clone, Debug, Eq, PartialEq)]
pub enum EnterIndent {
    Same,
    Indent,
    /// Una línea sangrada para el cursor y lo que había detrás, en otra sin sangrar.
    IndentOutdent,
    Outdent,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EnterRule {
    before: Pattern,
    after: Option<Pattern>,
    previous_line: Option<Pattern>,
    pub indent: EnterIndent,
    /// Lo que se escribe tras el sangrado, como el ` * ` de un comentario.
    pub append: String,
    /// Cuántas letras del sangrado se quitan.
    pub remove: usize,
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct LanguageConfiguration {
    pub line_comment: Option<String>,
    pub block_comment: Option<Pair>,
    pub brackets: Vec<Pair>,
    /// Los que se colorean por parejas.
    pub colored_brackets: Vec<Pair>,
    pub auto_closing: Vec<AutoClosingPair>,
    pub surrounding: Vec<Pair>,
    /// Letras ante las que se cierra solo, si el lenguaje lo dice.
    pub auto_close_before: Option<String>,
    pub increase_indent: Option<Pattern>,
    pub decrease_indent: Option<Pattern>,
    /// Solo sangra la línea siguiente: un `if` sin llaves.
    pub indent_next: Option<Pattern>,
    pub on_enter: Vec<EnterRule>,
    /// Lo que decía el archivo, sin lo que se dedujo.
    source: Map<String, Value>,
}

impl LanguageConfiguration {
    /// Esta con lo que diga `other` por encima: una extensión puede cambiar solo una parte.
    pub fn extended_with(&self, other: &Self) -> Self {
        let mut source = self.source.clone();
        source.extend(other.source.clone());
        Self::parse(&source)
    }

    /// Lo que decía el archivo.
    pub fn written(&self) -> &Map<String, Value> {
        &self.source
    }

    pub fn parse(json: &Map<String, Value>) -> Self {
        let list = |key: &str| json.get(key).and_then(Value::as_array);
        let pairs = |key: &str| list(key).map(|list| list.iter().filter_map(pair_of).map(|p| (p.open, p.close)).collect::<Vec<_>>());
        let brackets = pairs("brackets").unwrap_or_default();
        let auto_closing: Vec<AutoClosingPair> = match list("autoClosingPairs") {
            Some(list) => list.iter().filter_map(pair_of).collect(),
            None => brackets.iter().map(|(open, close)| AutoClosingPair { open: open.clone(), close: close.clone(), not_in: Vec::new() }).collect(),
        };
        let comments = json.get("comments");
        let line_comment = comments.and_then(|c| c.get("lineComment"));
        let block_comment = comments.and_then(|c| c.get("blockComment")).and_then(pair_of);
        let rules = json.get("indentationRules");
        let rule = |key: &str| Pattern::of(rules.and_then(|rules| rules.get(key)));
        Self {
            // Antes era un texto; ahora también puede ser `{ "comment": "//" }`.
            line_comment: line_comment.and_then(|c| c.as_str().or_else(|| c.get("comment")?.as_str())).filter(|c| !c.is_empty()).map(str::to_owned),
            block_comment: block_comment.map(|p| (p.open, p.close)),
            colored_brackets: pairs("colorizedBracketPairs").unwrap_or_else(|| brackets.clone()),
            surrounding: pairs("surroundingPairs")
                .unwrap_or_else(|| auto_closing.iter().map(|p| (p.open.clone(), p.close.clone())).collect()),
            brackets,
            auto_closing,
            auto_close_before: json.get("autoCloseBefore").and_then(Value::as_str).map(str::to_owned),
            increase_indent: rule("increaseIndentPattern"),
            decrease_indent: rule("decreaseIndentPattern"),
            indent_next: rule("indentNextLinePattern"),
            on_enter: list("onEnterRules").map_or(&[][..], Vec::as_slice).iter().filter_map(enter_rule).collect(),
            source: json.clone(),
        }
    }

    /// El de un lenguaje de programación del que no se sabe más.
    pub fn basic() -> &'static Self {
        static BASIC: OnceLock<LanguageConfiguration> = OnceLock::new();
        BASIC.get_or_init(|| {
            Self::of(&json!({
                "brackets": [["{", "}"], ["[", "]"], ["(", ")"]],
                "autoClosingPairs": [
                    ["{", "}"], ["[", "]"], ["(", ")"],
                    { "open": "\"", "close": "\"", "notIn": ["string", "comment"] },
                    { "open": "'", "close": "'", "notIn": ["string", "comment"] }
                ],
                "surroundingPairs": [["{", "}"], ["[", "]"], ["(", ")"], ["\"", "\""], ["'", "'"]]
            }))
        })
    }

    /// El del texto sin formato: cierra los paréntesis, pero no los colorea.
    pub fn plain_text() -> &'static Self {
        static PLAIN_TEXT: OnceLock<LanguageConfiguration> = OnceLock::new();
        PLAIN_TEXT.get_or_init(|| {
            Self::of(&json!({
                "brackets": [["(", ")"], ["[", "]"], ["{", "}"]],
                "colorizedBracketPairs": [],
                "surroundingPairs": [["{", "}"], ["[", "]"], ["(", ")"], ["<", ">"], ["\"", "\""], ["'", "'"], ["`", "`"]]
            }))
        })
    }

    fn of(json: &Value) -> Self {
        json.as_object().map(Self::parse).unwrap_or_default()
    }

    /// La primera regla para partir una línea en `before` y `after`, con `previous` encima.
    pub fn enter_rule(&self, previous: &str, before: &str, after: &str) -> Option<&EnterRule> {
        self.on_enter.iter().find(|rule| {
            rule.before.matches(before)
                && rule.after.as_ref().is_none_or(|pattern| pattern.matches(after))
                && rule.previous_line.as_ref().is_none_or(|pattern| pattern.matches(previous))
        })
    }
}

/// `["(", ")"]` o `{ "open": "(", "close": ")", "notIn": ["string"] }`.
fn pair_of(value: &Value) -> Option<AutoClosingPair> {
    let text = |value: &Value| value.as_str().filter(|text| !text.is_empty()).map(str::to_owned);
    if let Some(list) = value.as_array() {
        return Some(AutoClosingPair { open: text(list.first()?)?, close: text(list.get(1)?)?, not_in: Vec::new() });
    }
    let not_in = value.get("notIn").and_then(Value::as_array).into_iter().flatten();
    let not_in = not_in.filter_map(|kind| match kind.as_str()? {
        "string" => Some(TokenKind::String),
        "comment" => Some(TokenKind::Comment),
        _ => None,
    });
    Some(AutoClosingPair { open: text(value.get("open")?)?, close: text(value.get("close")?)?, not_in: not_in.collect() })
}

fn enter_rule(value: &Value) -> Option<EnterRule> {
    let action = value.get("action")?;
    Some(EnterRule {
        before: Pattern::of(value.get("beforeText"))?,
        after: Pattern::of(value.get("afterText")),
        previous_line: Pattern::of(value.get("previousLineText")),
        indent: match action.get("indent").and_then(Value::as_str) {
            Some("indent") => EnterIndent::Indent,
            Some("indentOutdent") => EnterIndent::IndentOutdent,
            Some("outdent") => EnterIndent::Outdent,
            _ => EnterIndent::Same,
        },
        append: action.get("appendText").and_then(Value::as_str).unwrap_or_default().to_owned(),
        remove: action.get("removeText").and_then(Value::as_u64).unwrap_or_default() as usize,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_configuration_fills_in_what_it_does_not_say() {
        let config = LanguageConfiguration::of(&json!({
            "comments": { "lineComment": { "comment": "#" }, "blockComment": ["/*", "*/"] },
            "brackets": [["{", "}"], ["(", ")"]],
            "autoClosingPairs": [["{", "}"], { "open": "\"", "close": "\"", "notIn": ["string"] }],
            "indentationRules": { "increaseIndentPattern": { "pattern": "^BEGIN$", "flags": "i" } },
            "onEnterRules": [
                { "beforeText": "^\\s*/\\*\\*(?!/)", "afterText": "^\\s*\\*/$", "action": { "indent": "indentOutdent", "appendText": " * " } },
                { "beforeText": ":$", "previousLineText": "x", "action": { "indent": "indent" } }
            ]
        }));
        assert_eq!((config.line_comment.as_deref(), config.block_comment.as_ref().unwrap().0.as_str()), (Some("#"), "/*"));
        assert_eq!((config.colored_brackets.len(), config.surrounding.len()), (2, 2));
        assert_eq!(config.auto_closing[1].not_in, [TokenKind::String]);
        assert!(config.increase_indent.as_ref().unwrap().matches("begin"));
        // Lo que otra no dice se queda como estaba.
        let other = LanguageConfiguration::of(&json!({ "colorizedBracketPairs": [["{{", "}}"]], "comments": { "lineComment": "//" } }));
        let both = config.extended_with(&other);
        assert_eq!((both.colored_brackets.len(), both.on_enter.len(), both.auto_closing.len()), (1, 2, 2));
        assert_eq!((both.line_comment.as_deref(), both.block_comment), (Some("//"), None));

        let plain = LanguageConfiguration::plain_text();
        assert_eq!((plain.auto_closing.len(), plain.colored_brackets.len()), (3, 0));
    }

    #[test]
    fn enter_rules_look_at_both_sides_and_the_line_above() {
        let config = LanguageConfiguration::of(&json!({ "onEnterRules": [
            { "beforeText": "^\\s*/\\*\\*(?!/)", "afterText": "^\\s*\\*/$", "action": { "indent": "indentOutdent", "appendText": " * " } },
            { "beforeText": ":$", "previousLineText": "x", "action": { "indent": "indent" } }
        ] }));
        let indent = |previous: &str, before: &str, after: &str| config.enter_rule(previous, before, after).map(|rule| rule.indent);
        assert_eq!(indent("", "  /**", " */"), Some(EnterIndent::IndentOutdent));
        assert_eq!(indent("", "/**", "uno"), None);
        assert_eq!((indent("x", "a:", ""), indent("y", "a:", "")), (Some(EnterIndent::Indent), None));
    }
}
