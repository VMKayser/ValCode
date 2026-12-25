//! El anfitrión de extensiones, que está escrito para Node y viaja dentro de ValCode.

macro_rules! sources {
    ($($name:literal),* $(,)?) => {
        &[$(($name, include_str!(concat!("../../../../../exthost/src/", $name)))),*]
    };
}

/// `main.js` va el último: si está, están todos.
pub(super) const SOURCES: &[(&str, &str)] = sources![
    "api.js",
    "commands.js",
    "configuration.js",
    "convert.js",
    "documents.js",
    "enums.js",
    "events.js",
    "extensions.js",
    "files.js",
    "glob.js",
    "icons.js",
    "languages.js",
    "loader.js",
    "rpc.js",
    "types.js",
    "unsupported.js",
    "uri.js",
    "views.js",
    "webviews.js",
    "window.js",
    "workspace.js",
    "zip.js",
    "main.js",
];

/// Cambia con cualquiera de los archivos.
pub(super) fn version() -> String {
    const START: u64 = 0xcbf2_9ce4_8422_2325;
    let bytes = SOURCES.iter().flat_map(|(name, text)| name.bytes().chain(text.bytes()));
    format!("{:016x}", bytes.fold(START, |hash, byte| (hash ^ u64::from(byte)).wrapping_mul(0x0100_0000_01b3)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn every_file_of_the_host_travels() {
        let folder = concat!(env!("CARGO_MANIFEST_DIR"), "/../../../exthost/src");
        let mut there: Vec<String> = std::fs::read_dir(folder).unwrap().map(|file| file.unwrap().file_name().into_string().unwrap()).collect();
        let mut sent: Vec<&str> = SOURCES.iter().map(|(name, _)| *name).collect();
        assert_eq!(sent.last(), Some(&"main.js"));
        there.sort();
        sent.sort();
        assert_eq!(sent, there);
    }
}
