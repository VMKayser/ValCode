//! Textos de la interfaz en otros idiomas.
//!
//! El código lleva el texto en español y `l10n/<idioma>.json` dice cómo es en cada otro idioma. Los
//! huecos son `{0}`, `{1}`…, para que cada lengua los ponga donde le toque. Kotlin usa la misma
//! tabla. Lo que vaya detrás de `##` no se enseña: distingue dos usos de una palabra que en otro
//! idioma son dos palabras.

use std::collections::HashMap;
use std::fmt::Display;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::OnceLock;

pub type Texts = HashMap<String, String>;

struct Language {
    id: &'static str,
    source: &'static str,
    texts: OnceLock<Texts>,
}

/// El del código. No tiene tabla.
pub const SOURCE: &str = "es";
/// El que ve quien no tiene su idioma.
pub const FALLBACK: &str = "en";

static LANGUAGES: [Language; 1] =
    [Language { id: "en", source: include_str!("../../../../l10n/en.json"), texts: OnceLock::new() }];

/// Posición del idioma en uso más uno; cero es el del código.
static CURRENT: AtomicUsize = AtomicUsize::new(0);

/// Los idiomas que hay, cada uno con su nombre en su propia lengua.
pub const NAMES: [(&str, &str); 2] = [(SOURCE, "Español"), ("en", "English")];

/// El idioma en uso.
pub fn language() -> &'static str {
    let current = CURRENT.load(Ordering::Relaxed).checked_sub(1).and_then(|at| LANGUAGES.get(at));
    current.map_or(SOURCE, |language| language.id)
}

/// El idioma de la interfaz para un código como `es-BO`, `en` o `pt_BR`.
pub fn supported(tag: &str) -> &'static str {
    let id = tag.split(['-', '_', '.']).next().unwrap_or_default();
    if id.eq_ignore_ascii_case(SOURCE) {
        return SOURCE;
    }
    LANGUAGES.iter().map(|language| language.id).find(|known| known.eq_ignore_ascii_case(id)).unwrap_or(FALLBACK)
}

/// Los textos de `id`; `None` si es el idioma del código o no lo hay.
pub fn texts(id: &str) -> Option<&'static Texts> {
    LANGUAGES.iter().find(|language| language.id == id).map(texts_of)
}

fn texts_of(language: &'static Language) -> &'static Texts {
    language.texts.get_or_init(|| serde_json::from_str(language.source).unwrap_or_default())
}

/// Cambia el idioma de todos los textos que se pidan desde ahora.
pub fn set_language(id: &str) {
    let position = LANGUAGES.iter().position(|language| language.id == id).map_or(0, |at| at + 1);
    CURRENT.store(position, Ordering::Relaxed);
}

/// `text` en el idioma en uso.
pub fn tr(text: &str) -> &str {
    let current = CURRENT.load(Ordering::Relaxed).checked_sub(1).and_then(|at| LANGUAGES.get(at));
    current.and_then(|language| texts_of(language).get(text)).map_or_else(|| visible(text), String::as_str)
}

fn visible(text: &str) -> &str {
    text.split_once("##").map_or(text, |(shown, _)| shown)
}

/// Pone cada valor en su hueco.
pub fn fill(text: &str, args: &[&dyn Display]) -> String {
    let mut out = String::with_capacity(text.len() + 16 * args.len());
    let mut rest = text;
    while let Some(open) = rest.find('{') {
        let after = &rest[open + 1..];
        let digits = after.bytes().take_while(u8::is_ascii_digit).count();
        let arg = after[..digits].parse::<usize>().ok().and_then(|n| args.get(n));
        out.push_str(&rest[..open]);
        match arg {
            Some(arg) if after[digits..].starts_with('}') => {
                out.push_str(&arg.to_string());
                rest = &after[digits + 1..];
            }
            _ => {
                out.push('{');
                rest = after;
            }
        }
    }
    out.push_str(rest);
    out
}

/// El texto en el idioma en uso: `&str` si va solo y `String` si lleva huecos.
#[macro_export]
macro_rules! t {
    ($text:literal) => {
        $crate::tr($text)
    };
    ($text:literal, $($arg:expr),+ $(,)?) => {
        // En su propia sentencia, para que los préstamos no sigan vivos en un `await` de la misma expresión.
        {
            let text = $crate::fill($crate::tr($text), &[$(&$arg as &dyn ::std::fmt::Display),+]);
            text
        }
    };
}

/// Marca un texto fijo que se traducirá al enseñarlo, con [`tr`].
#[macro_export]
macro_rules! t_later {
    ($text:literal) => {
        $text
    };
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn holes_take_their_value_wherever_each_language_puts_them() {
        assert_eq!(fill("{1} de {0}: {1}", &[&"a", &2]), "2 de a: 2");
        assert_eq!(fill("{ \"ajuste\": {0} } {9} {x} {", &[&true]), "{ \"ajuste\": true } {9} {x} {");
        // Un valor con llaves no se vuelve a mirar.
        assert_eq!(fill("{0}{1}", &[&"{1}", &"b"]), "{1}b");
    }

    #[test]
    fn a_language_we_do_not_have_is_shown_in_english() {
        let shown = ["es-BO", "ES", "es_419", "en-US", "pt-BR", "qu", ""].map(supported);
        assert_eq!(shown, ["es", "es", "es", "en", "en", "en", "en"]);
    }

    #[test]
    fn the_source_needs_no_table_and_hides_what_tells_two_uses_apart() {
        assert!(texts(SOURCE).is_none());
        assert_eq!(visible("Buscar##vista"), "Buscar");
        assert_eq!(texts("en").and_then(|texts| texts.get("Buscar##vista")).map(String::as_str), Some("Search"));
        assert!(NAMES.iter().all(|(id, _)| *id == SOURCE || texts(id).is_some()));
    }
}
