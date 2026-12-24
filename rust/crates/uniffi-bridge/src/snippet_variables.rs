//! Las variables que un snippet puede usar: el archivo, la fecha, los comentarios del lenguaje…

use core_l10n::{t_later, tr};
use core_languages::configuration::LanguageConfiguration;
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

const MONTHS: [&str; 12] = [
    t_later!("enero"), t_later!("febrero"), t_later!("marzo"), t_later!("abril"), t_later!("mayo"), t_later!("junio"),
    t_later!("julio"), t_later!("agosto"), t_later!("septiembre"), t_later!("octubre"), t_later!("noviembre"), t_later!("diciembre"),
];
const DAYS: [&str; 7] = [
    t_later!("domingo"), t_later!("lunes"), t_later!("martes"), t_later!("miércoles"), t_later!("jueves"), t_later!("viernes"), t_later!("sábado"),
];

pub(crate) struct SnippetVariables {
    path: String,
    root: String,
    line_comment: String,
    block_comment: (String, String),
    now: libc::tm,
    seconds: i64,
    random: u128,
}

impl SnippetVariables {
    pub fn new(path: Option<&str>, title: &str, root: Option<&str>, language: &LanguageConfiguration) -> Self {
        let since = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default();
        let seconds = since.as_secs() as i64;
        // SAFETY: `tm` es un registro de enteros, y las dos direcciones valen durante la llamada.
        let now = unsafe {
            let mut now: libc::tm = std::mem::zeroed();
            libc::localtime_r(&(seconds as libc::time_t), &mut now);
            now
        };
        Self {
            path: path.unwrap_or(title).to_owned(),
            root: root.unwrap_or_default().trim_end_matches('/').to_owned(),
            line_comment: language.line_comment.clone().unwrap_or_default(),
            block_comment: language.block_comment.clone().unwrap_or_default(),
            now,
            seconds,
            random: scrambled(since.as_nanos()),
        }
    }

    /// Vacío si aquí no tiene valor, y nada si no existe.
    pub fn value(&self, name: &str) -> Option<String> {
        let path = Path::new(&self.path);
        let text = |part: Option<&std::ffi::OsStr>| part.unwrap_or_default().to_string_lossy().into_owned();
        let named = |names: &[&str], at: i32| tr(names.get(at as usize).copied().unwrap_or_default()).to_owned();
        let short = |name: String| name.chars().take(3).collect();
        let now = &self.now;
        Some(match name {
            "TM_FILENAME" => text(path.file_name()),
            "TM_FILENAME_BASE" => text(path.file_stem()),
            "TM_DIRECTORY" => text(path.parent().map(Path::as_os_str)),
            "TM_FILEPATH" => self.path.clone(),
            "RELATIVE_FILEPATH" => path.strip_prefix(&self.root).unwrap_or(path).to_string_lossy().into_owned(),
            "WORKSPACE_NAME" => text(Path::new(&self.root).file_name()),
            "WORKSPACE_FOLDER" => self.root.clone(),
            // Android avisa cada vez que se lee el portapapeles, así que no se usa.
            "CLIPBOARD" => String::new(),
            "LINE_COMMENT" => self.line_comment.clone(),
            "BLOCK_COMMENT_START" => self.block_comment.0.clone(),
            "BLOCK_COMMENT_END" => self.block_comment.1.clone(),
            "CURRENT_YEAR" => (now.tm_year + 1900).to_string(),
            "CURRENT_YEAR_SHORT" => format!("{:02}", now.tm_year % 100),
            "CURRENT_MONTH" => format!("{:02}", now.tm_mon + 1),
            "CURRENT_MONTH_NAME" => named(&MONTHS, now.tm_mon),
            "CURRENT_MONTH_NAME_SHORT" => short(named(&MONTHS, now.tm_mon)),
            "CURRENT_DATE" => format!("{:02}", now.tm_mday),
            "CURRENT_DAY_NAME" => named(&DAYS, now.tm_wday),
            "CURRENT_DAY_NAME_SHORT" => short(named(&DAYS, now.tm_wday)),
            "CURRENT_HOUR" => format!("{:02}", now.tm_hour),
            "CURRENT_MINUTE" => format!("{:02}", now.tm_min),
            "CURRENT_SECOND" => format!("{:02}", now.tm_sec),
            "CURRENT_SECONDS_UNIX" => self.seconds.to_string(),
            "CURRENT_TIMEZONE_OFFSET" => {
                let minutes = now.tm_gmtoff / 60;
                format!("{}{:02}:{:02}", if minutes < 0 { '-' } else { '+' }, minutes.abs() / 60, minutes.abs() % 60)
            }
            "RANDOM" => format!("{:06}", self.random % 1_000_000),
            "RANDOM_HEX" => format!("{:06x}", self.random % 0x100_0000),
            "UUID" => {
                let hex = format!("{:032x}", self.random);
                // El 4 es la versión, y la letra siguiente a él solo puede ser 8, 9, a o b.
                let variant = ["8", "9", "a", "b"][(self.random >> 60) as usize % 4];
                format!("{}-{}-4{}-{variant}{}-{}", &hex[..8], &hex[8..12], &hex[13..16], &hex[17..20], &hex[20..])
            }
            _ => return None,
        })
    }
}

/// Reparte los bits de la hora: basta para que dos plantillas no salgan iguales.
fn scrambled(seed: u128) -> u128 {
    use std::hash::{BuildHasher, RandomState};
    let half = |salt: u8| u128::from(RandomState::new().hash_one((seed, salt)));
    half(0) << 64 | half(1)
}
