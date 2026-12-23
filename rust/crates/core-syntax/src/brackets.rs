//! Paréntesis coloreados por niveles, como los empareja VS Code.

use core_languages::configuration::Pair;
use std::ops::Range;

/// Más hondo ya no se cuentan.
const MAX_LEVEL: usize = 300;

/// Un paréntesis del texto y a qué profundidad está.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Bracket {
    pub range: Range<usize>,
    /// Ninguno si cierra algo que no se abrió.
    pub level: Option<u32>,
}

/// Un paréntesis suelto: cuál de las parejas es y si la abre.
#[derive(Copy, Clone, Debug, Eq, PartialEq)]
pub(crate) struct Mark {
    pub start: u32,
    pub length: u8,
    pair: u8,
    opens: bool,
}

/// Los de `text`, que empieza en el byte `offset`.
pub(crate) fn marks_in<'a>(text: &'a str, offset: usize, pairs: &'a [Pair]) -> impl Iterator<Item = Mark> + 'a {
    let mut at = 0;
    let first_bytes: Vec<u8> = pairs.iter().flat_map(|(open, close)| [open, close]).filter_map(|text| text.bytes().next()).collect();
    std::iter::from_fn(move || loop {
        at += text.as_bytes()[at..].iter().position(|byte| first_bytes.contains(byte))?;
        let rest = &text[at..];
        let sides = pairs.iter().enumerate().flat_map(|(i, (open, close))| [(i, open, true), (i, close, false)]);
        let longest = sides.filter(|(_, side, _)| rest.starts_with(side.as_str())).max_by_key(|(_, side, opens)| (side.len(), *opens));
        let start = at;
        let Some((pair, side, opens)) = longest else {
            at += rest.chars().next()?.len_utf8();
            continue;
        };
        at += side.len();
        return Some(Mark { start: (offset + start) as u32, length: side.len() as u8, pair: pair as u8, opens });
    })
}

/// Lo que sigue abierto al recorrer el documento.
pub(crate) struct Nesting<'a> {
    pairs: &'a [Pair],
    open: Vec<u8>,
}

impl<'a> Nesting<'a> {
    pub fn new(pairs: &'a [Pair]) -> Self {
        Self { pairs, open: Vec::new() }
    }

    /// La profundidad de `mark`, o ninguna si no cierra nada.
    pub fn enter(&mut self, mark: Mark) -> Option<u32> {
        if mark.opens {
            if self.open.len() < MAX_LEVEL {
                self.open.push(mark.pair);
            }
            return Some(self.open.len() as u32 - 1);
        }
        // Lo que quedó sin cerrar dentro se da por acabado. `{` y `${` se cierran con lo mismo.
        let close = &self.pairs[usize::from(mark.pair)].1;
        let level = self.open.iter().rposition(|pair| self.pairs[usize::from(*pair)].1 == *close)?;
        self.open.truncate(level);
        Some(level as u32)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn brackets_pair_up_even_when_some_are_missing() {
        let pairs: Vec<Pair> = [("${", "}"), ("{", "}"), ("(", ")"), ("[", "]")].map(|(a, b)| (a.to_owned(), b.to_owned())).to_vec();
        let levels = |text: &str| {
            let mut nesting = Nesting::new(&pairs);
            marks_in(text, 0, &pairs).map(|mark| (mark.start, nesting.enter(mark))).collect::<Vec<_>>()
        };
        assert_eq!(levels("ñ{(a)}"), [(2, Some(0)), (3, Some(1)), (5, Some(1)), (6, Some(0))]);
        // `[` se quedó abierto: `)` cierra el suyo igualmente. Y un `]` de más no cierra nada.
        assert_eq!(levels("([a)]"), [(0, Some(0)), (1, Some(1)), (3, Some(0)), (4, None)]);
        assert_eq!(levels("${x}"), [(0, Some(0)), (3, Some(0))]);
    }
}
