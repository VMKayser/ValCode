//! El idioma de la interfaz.

use crate::ValCodeEngine;
use std::collections::HashMap;

/// Un idioma en el que se puede ver ValCode, con su nombre en esa misma lengua.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DisplayLanguageDto {
    pub id: String,
    pub name: String,
}

/// El idioma que quedó en uso y sus textos; ninguno si es el del código.
#[derive(Debug, Clone, uniffi::Record)]
pub struct DisplayTextsDto {
    pub id: String,
    pub texts: HashMap<String, String>,
}

#[uniffi::export]
impl ValCodeEngine {
    pub fn display_languages(&self) -> Vec<DisplayLanguageDto> {
        core_l10n::NAMES.iter().map(|(id, name)| DisplayLanguageDto { id: (*id).to_owned(), name: (*name).to_owned() }).collect()
    }

    /// Pone la interfaz en el idioma `tag`, como `es` o `en-US`, o en el que la gente entiende si no lo hay.
    pub fn set_display_language(&self, tag: String) -> DisplayTextsDto {
        let id = core_l10n::supported(&tag);
        if id != core_l10n::language() {
            core_l10n::set_language(id);
            // Su origen se enseña junto a cada sugerencia.
            self.state.lock().unwrap_or_else(|p| p.into_inner()).reload_user_snippets();
        }
        DisplayTextsDto { id: id.to_owned(), texts: core_l10n::texts(id).cloned().unwrap_or_default() }
    }

    /// Cómo se dice en inglés cada texto de la interfaz: los comandos se buscan también por ese nombre.
    pub fn english_texts(&self) -> std::collections::HashMap<String, String> {
        core_l10n::texts("en").cloned().unwrap_or_default()
    }
}
