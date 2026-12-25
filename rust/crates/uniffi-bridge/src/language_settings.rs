//! Los ajustes que en VS Code pone la extensión de cada lenguaje, y cómo los llama su servidor.

use core_l10n::t_later;
use serde_json::Value;

pub(crate) struct LanguageSetting {
    pub group: &'static str,
    pub key: &'static str,
    pub description: &'static str,
    /// Los valores que admite y qué hacen, con el de fábrica el primero. Sin ninguno, es un sí o no que viene
    /// apagado.
    pub options: &'static [(&'static str, &'static str)],
}

impl LanguageSetting {
    pub fn default(&self) -> Value {
        self.options.first().map_or(Value::Bool(false), |(value, _)| (*value).into())
    }
}

const fn toggle(group: &'static str, key: &'static str, description: &'static str) -> LanguageSetting {
    LanguageSetting { group, key, description, options: &[] }
}

const TS: &str = "TypeScript";
const JS: &str = "JavaScript";

const PARAMETER_NAMES: &[(&str, &str)] = &[
    ("none", t_later!("No se muestra ninguno.")),
    ("literals", t_later!("Solo delante de números, textos y otros valores escritos tal cual.")),
    ("all", t_later!("Delante de todos los argumentos.")),
];
const ABOUT_PARAMETER_NAMES: &str = t_later!("Muestra el nombre de cada parámetro delante del argumento que recibe.");
const ABOUT_PARAMETER_TYPES: &str = t_later!("Muestra el tipo de los parámetros que no lo tienen escrito.");
const ABOUT_VARIABLE_TYPES: &str = t_later!("Muestra el tipo de las variables que no lo tienen escrito.");
const ABOUT_PROPERTY_TYPES: &str = t_later!("Muestra el tipo de las propiedades de una clase que no lo tienen escrito.");
const ABOUT_RETURN_TYPES: &str = t_later!("Muestra lo que devuelven las funciones que no lo tienen escrito.");
const ABOUT_ENUM_VALUES: &str = t_later!("Muestra el valor de cada miembro de una enumeración.");

pub(crate) const LANGUAGE_SETTINGS: &[LanguageSetting] = &[
    toggle(TS, "typescript.referencesCodeLens.enabled", t_later!("Habilita o deshabilita las referencias CodeLens en archivos de TypeScript.")),
    toggle(TS, "typescript.referencesCodeLens.showOnAllFunctions", t_later!("Habilita o deshabilita las referencias CodeLens en todas las funciones de los archivos de TypeScript.")),
    toggle(TS, "typescript.implementationsCodeLens.enabled", t_later!("Habilita o deshabilita las implementaciones CodeLens. Este CodeLens muestra los implementadores de una interfaz.")),
    LanguageSetting { group: TS, key: "typescript.inlayHints.parameterNames.enabled", description: ABOUT_PARAMETER_NAMES, options: PARAMETER_NAMES },
    toggle(TS, "typescript.inlayHints.parameterTypes.enabled", ABOUT_PARAMETER_TYPES),
    toggle(TS, "typescript.inlayHints.variableTypes.enabled", ABOUT_VARIABLE_TYPES),
    toggle(TS, "typescript.inlayHints.propertyDeclarationTypes.enabled", ABOUT_PROPERTY_TYPES),
    toggle(TS, "typescript.inlayHints.functionLikeReturnTypes.enabled", ABOUT_RETURN_TYPES),
    toggle(TS, "typescript.inlayHints.enumMemberValues.enabled", ABOUT_ENUM_VALUES),
    toggle(JS, "javascript.referencesCodeLens.enabled", t_later!("Habilita o deshabilita las referencias CodeLens en archivos de JavaScript.")),
    toggle(JS, "javascript.referencesCodeLens.showOnAllFunctions", t_later!("Habilita o deshabilita las referencias CodeLens en todas las funciones de los archivos de JavaScript.")),
    LanguageSetting { group: JS, key: "javascript.inlayHints.parameterNames.enabled", description: ABOUT_PARAMETER_NAMES, options: PARAMETER_NAMES },
    toggle(JS, "javascript.inlayHints.parameterTypes.enabled", ABOUT_PARAMETER_TYPES),
    toggle(JS, "javascript.inlayHints.variableTypes.enabled", ABOUT_VARIABLE_TYPES),
    toggle(JS, "javascript.inlayHints.propertyDeclarationTypes.enabled", ABOUT_PROPERTY_TYPES),
    toggle(JS, "javascript.inlayHints.functionLikeReturnTypes.enabled", ABOUT_RETURN_TYPES),
];

/// Cómo llama typescript-language-server a los de las pistas, y si el suyo dice justo lo contrario.
const SERVER_NAMES: &[(&str, &str, bool)] = &[
    ("parameterNames/enabled", "includeInlayParameterNameHints", false),
    ("parameterNames/suppressWhenArgumentMatchesName", "includeInlayParameterNameHintsWhenArgumentMatchesName", true),
    ("parameterTypes/enabled", "includeInlayFunctionParameterTypeHints", false),
    ("variableTypes/enabled", "includeInlayVariableTypeHints", false),
    ("variableTypes/suppressWhenTypeMatchesName", "includeInlayVariableTypeHintsWhenTypeMatchesName", true),
    ("propertyDeclarationTypes/enabled", "includeInlayPropertyDeclarationTypeHints", false),
    ("functionLikeReturnTypes/enabled", "includeInlayFunctionLikeReturnTypeHints", false),
    ("enumMemberValues/enabled", "includeInlayEnumMemberValueHints", false),
];

/// Añade a los ajustes, ya agrupados por nombre, los que ese servidor espera con otro.
pub(crate) fn add_server_names(settings: &mut Value) {
    for language in ["typescript", "javascript"] {
        let Some(hints) = settings.pointer_mut(&format!("/{language}/inlayHints")) else { continue };
        let named = SERVER_NAMES.iter().filter_map(|(key, name, is_opposite)| {
            let value = hints.pointer(&format!("/{key}"))?;
            Some(((*name).to_owned(), if *is_opposite { Value::Bool(!value.as_bool()?) } else { value.clone() }))
        });
        let named: Vec<_> = named.collect();
        if let Some(hints) = hints.as_object_mut() {
            hints.extend(named);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn the_server_gets_its_own_names_too() {
        let hints = json!({ "parameterNames": { "enabled": "all", "suppressWhenArgumentMatchesName": false }, "variableTypes": { "enabled": true } });
        let mut settings = json!({ "typescript": { "inlayHints": hints }, "javascript": { "inlayHints": true }, "editor": {} });
        add_server_names(&mut settings);
        let added = &settings["typescript"]["inlayHints"];
        assert_eq!(added["includeInlayParameterNameHints"], "all");
        assert_eq!(added["includeInlayParameterNameHintsWhenArgumentMatchesName"], true);
        assert_eq!((&added["includeInlayVariableTypeHints"], added.get("includeInlayEnumMemberValueHints")), (&json!(true), None));
        assert_eq!(added["parameterNames"], json!({ "enabled": "all", "suppressWhenArgumentMatchesName": false }));
        assert_eq!(settings["javascript"]["inlayHints"], true);
    }
}
