//! Markdown a bloques con estilo, para dibujarlo con componentes nativos. Entiende también el HTML
//! que se usa en los README (`<img>`, `<p align="center">`, `<table>`…) y descarta el resto.

use core_l10n::t;
use std::collections::HashMap;

use pulldown_cmark::{Alignment, BlockQuoteKind, CodeBlockKind, Event, HeadingLevel, Options, Parser, Tag, TagEnd};

const MAX_BYTES: usize = 512 * 1024;
const MAX_BLOCKS: usize = 4000;

/// Un trozo de texto con un solo estilo, o una imagen.
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct Span {
    /// El texto; en una imagen, el que la describe.
    pub text: String,
    pub bold: bool,
    pub italic: bool,
    pub strike: bool,
    pub code: bool,
    pub link: Option<String>,
    pub image: Option<Image>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Image {
    pub source: String,
    /// Ancho pedido, en píxeles CSS.
    pub width: Option<u32>,
}

/// Hacia dónde va el texto de una columna.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Align {
    Start,
    Center,
    End,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum BlockKind {
    Paragraph(Vec<Span>),
    Heading(u8, Vec<Span>),
    Code { language: String, text: String },
    /// Filas de celdas; la primera es la cabecera. `aligns` puede traer menos columnas que las filas.
    Table { rows: Vec<Vec<Vec<Span>>>, aligns: Vec<Align> },
    Rule,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Block {
    pub kind: BlockKind,
    /// Niveles de lista en los que está.
    pub indent: u8,
    /// Viñeta o número, solo en el primer bloque de cada elemento.
    pub marker: Option<String>,
    pub quoted: bool,
    pub centered: bool,
    /// Línea del texto en la que empieza, desde 0.
    pub line: u32,
}

/// Un documento entero y los sitios a los que se puede ir con un enlace `#nombre`.
#[derive(Clone, Debug, Default)]
pub struct Document {
    pub blocks: Vec<Block>,
    /// El nombre y el bloque en el que está, en el orden del documento.
    pub anchors: Vec<(String, usize)>,
}

/// Los bloques de un texto que llega de fuera; lo que pase de un tamaño razonable no se mira.
pub fn parse(text: &str) -> Vec<Block> {
    let mut end = text.len().min(MAX_BYTES);
    while !text.is_char_boundary(end) {
        end -= 1;
    }
    build(&text[..end], MAX_BLOCKS).blocks
}

pub fn parse_document(text: &str) -> Document {
    build(text, usize::MAX)
}

fn build(text: &str, max_blocks: usize) -> Document {
    let options = Options::ENABLE_TABLES | Options::ENABLE_STRIKETHROUGH | Options::ENABLE_TASKLISTS | Options::ENABLE_GFM;
    let line_ends: Vec<usize> = text.match_indices('\n').map(|(at, _)| at).collect();
    let mut builder = Builder { line_ends, ..Builder::default() };
    for (event, range) in Parser::new_ext(text, options).into_offset_iter() {
        builder.at = range.start;
        builder.event(event);
        if builder.blocks.len() >= max_blocks {
            break;
        }
    }
    builder.flush();
    let Builder { blocks, mut anchors, .. } = builder;
    anchors.retain(|(_, block)| *block < blocks.len());
    anchors.extend(heading_anchors(&blocks));
    anchors.sort_by_key(|(_, block)| *block);
    Document { blocks, anchors }
}

/// Los nombres de los títulos, como los de GitHub y VS Code: `Cómo se usa` es `cómo-se-usa`.
fn heading_anchors(blocks: &[Block]) -> Vec<(String, usize)> {
    let mut times: HashMap<String, usize> = HashMap::new();
    let mut anchors = Vec::new();
    for (index, block) in blocks.iter().enumerate() {
        let BlockKind::Heading(_, spans) = &block.kind else { continue };
        let title: String = spans.iter().filter(|span| span.image.is_none()).map(|span| span.text.as_str()).collect();
        let name: String = title
            .trim()
            .to_lowercase()
            .chars()
            .filter(|c| c.is_alphanumeric() || matches!(c, ' ' | '-' | '_'))
            .map(|c| if c == ' ' { '-' } else { c })
            .collect();
        let repeated = times.entry(name.clone()).or_default();
        anchors.push((if *repeated == 0 { name } else { format!("{name}-{repeated}") }, index));
        *repeated += 1;
    }
    anchors
}

#[derive(Default)]
struct Table {
    rows: Vec<Vec<Vec<Span>>>,
    row: Vec<Vec<Span>>,
    aligns: Vec<Align>,
}

#[derive(Default)]
struct Builder {
    line_ends: Vec<usize>,
    /// Dónde está en el texto lo que se lee, y dónde empezó el bloque en curso.
    at: usize,
    began: usize,
    blocks: Vec<Block>,
    /// Los que pone el HTML: `<a name="uso">`, `<h2 id="uso">`.
    anchors: Vec<(String, usize)>,
    spans: Vec<Span>,
    bold: usize,
    italic: usize,
    strike: usize,
    code: usize,
    links: Vec<String>,
    heading: Option<u8>,
    /// Una por lista abierta, con el número que toca si es numerada.
    lists: Vec<Option<u64>>,
    marker: Option<String>,
    quotes: usize,
    /// Bloques HTML abiertos y si piden centrar.
    containers: Vec<(String, bool)>,
    table: Option<Table>,
    code_block: Option<(String, String)>,
    /// El HTML de un bloque llega línea a línea y una etiqueta puede ocupar varias.
    html_block: Option<String>,
}

impl Builder {
    fn event(&mut self, event: Event<'_>) {
        match event {
            Event::Start(tag) => self.start(tag),
            Event::End(tag) => self.end(tag),
            Event::Text(text) => match &mut self.code_block {
                Some((_, code)) => code.push_str(&text),
                None => self.text(&text),
            },
            Event::Code(text) => {
                self.code += 1;
                self.text(&text);
                self.code -= 1;
            }
            Event::Html(html) => match &mut self.html_block {
                Some(block) => block.push_str(&html),
                None => self.html(&html),
            },
            Event::InlineHtml(html) => self.html(&html),
            Event::SoftBreak => self.text(" "),
            Event::HardBreak => self.text("\n"),
            Event::Rule => {
                self.flush();
                self.began = self.at;
                self.push(BlockKind::Rule);
            }
            Event::TaskListMarker(done) => self.marker = Some(if done { "☑" } else { "☐" }.to_owned()),
            Event::InlineMath(text) | Event::DisplayMath(text) => self.text(&text),
            Event::FootnoteReference(_) => {}
        }
    }

    fn start(&mut self, tag: Tag<'_>) {
        match tag {
            Tag::Paragraph => self.flush(),
            Tag::Heading { level, .. } => {
                self.flush();
                self.heading = Some(level_number(level));
            }
            Tag::BlockQuote(kind) => {
                self.flush();
                self.quotes += 1;
                if let Some(kind) = kind {
                    self.bold += 1;
                    self.text(alert_title(kind));
                    self.flush();
                    self.bold -= 1;
                }
            }
            Tag::CodeBlock(kind) => {
                self.flush();
                let language = match kind {
                    CodeBlockKind::Fenced(info) => info.split([' ', ',']).next().unwrap_or_default().to_owned(),
                    CodeBlockKind::Indented => String::new(),
                };
                self.began = self.at;
                self.code_block = Some((language, String::new()));
            }
            Tag::HtmlBlock => self.html_block = Some(String::new()),
            Tag::List(first) => {
                self.flush();
                self.lists.push(first);
            }
            Tag::Item => self.start_item(),
            Tag::Table(columns) => self.start_table(&columns),
            Tag::Emphasis => self.italic += 1,
            Tag::Strong => self.bold += 1,
            Tag::Strikethrough => self.strike += 1,
            Tag::Link { dest_url, .. } => self.links.push(dest_url.into_string()),
            // El texto que describe la imagen llega después, como texto normal.
            Tag::Image { dest_url, .. } => {
                let image = Image { source: dest_url.into_string(), width: None };
                self.add(Span { image: Some(image), link: self.links.last().cloned(), ..Default::default() });
            }
            _ => {}
        }
    }

    fn end(&mut self, tag: TagEnd) {
        match tag {
            TagEnd::Paragraph => self.flush(),
            TagEnd::Heading(_) => {
                self.flush();
                self.heading = None;
            }
            TagEnd::BlockQuote(_) => {
                self.flush();
                self.quotes = self.quotes.saturating_sub(1);
            }
            TagEnd::CodeBlock => {
                if let Some((language, text)) = self.code_block.take() {
                    self.push(BlockKind::Code { language, text: text.trim_end().to_owned() });
                }
            }
            TagEnd::HtmlBlock => {
                if let Some(html) = self.html_block.take() {
                    self.html(&html);
                }
            }
            TagEnd::List(_) => self.end_list(),
            TagEnd::Item => self.end_item(),
            TagEnd::TableCell => self.end_cell(),
            TagEnd::TableRow | TagEnd::TableHead => self.end_row(),
            TagEnd::Table => self.end_table(),
            TagEnd::Emphasis => self.italic = self.italic.saturating_sub(1),
            TagEnd::Strong => self.bold = self.bold.saturating_sub(1),
            TagEnd::Strikethrough => self.strike = self.strike.saturating_sub(1),
            TagEnd::Link => {
                self.links.pop();
            }
            // Cierra la imagen: lo que siga ya no la describe.
            TagEnd::Image => self.add(Span::default()),
            _ => {}
        }
    }

    fn text(&mut self, text: &str) {
        if let Some(last) = self.spans.last_mut() {
            if last.image.is_some() {
                last.text.push_str(text);
                return;
            }
        }
        let span = Span {
            text: text.to_owned(),
            bold: self.bold > 0,
            italic: self.italic > 0,
            strike: self.strike > 0,
            code: self.code > 0,
            link: self.links.last().cloned(),
            image: None,
        };
        self.mark_start();
        match self.spans.last_mut() {
            Some(last) if same_style(last, &span) => last.text.push_str(text),
            _ => self.add(span),
        }
    }

    fn add(&mut self, span: Span) {
        self.mark_start();
        self.spans.push(span);
    }

    /// Un párrafo empieza en lo primero que se ve; una tabla, en la tabla y no en cada celda.
    fn mark_start(&mut self) {
        if self.table.is_none() && self.spans.iter().all(is_blank) {
            self.began = self.at;
        }
    }

    /// Cierra el párrafo o título en curso; dentro de una celda solo cambia de línea.
    fn flush(&mut self) {
        if self.table.is_some() {
            if self.spans.iter().any(|span| !is_blank(span)) {
                self.text("\n");
            }
            return;
        }
        let spans = trimmed(std::mem::take(&mut self.spans));
        if spans.is_empty() {
            return;
        }
        self.push(match self.heading {
            Some(level) => BlockKind::Heading(level, spans),
            None => BlockKind::Paragraph(spans),
        });
    }

    fn push(&mut self, kind: BlockKind) {
        self.blocks.push(Block {
            kind,
            indent: self.lists.len().min(8) as u8,
            marker: self.marker.take(),
            quoted: self.quotes > 0,
            centered: self.containers.iter().any(|(_, centered)| *centered),
            line: self.line_ends.partition_point(|end| *end < self.began) as u32,
        });
    }

    fn start_item(&mut self) {
        self.flush();
        self.marker = Some(match self.lists.last_mut() {
            Some(Some(number)) => {
                *number += 1;
                format!("{}.", *number - 1)
            }
            _ => if self.lists.len() > 1 { "◦" } else { "•" }.to_owned(),
        });
    }

    fn end_item(&mut self) {
        self.flush();
        self.marker = None;
    }

    fn end_list(&mut self) {
        self.flush();
        self.lists.pop();
    }

    fn start_table(&mut self, columns: &[Alignment]) {
        self.flush();
        if self.table.is_none() {
            self.began = self.at;
            let align = |column: &Alignment| match column {
                Alignment::None | Alignment::Left => Align::Start,
                Alignment::Center => Align::Center,
                Alignment::Right => Align::End,
            };
            self.table = Some(Table { aligns: columns.iter().map(align).collect(), ..Table::default() });
        }
    }

    fn end_cell(&mut self) {
        let spans = trimmed(std::mem::take(&mut self.spans));
        if let Some(table) = &mut self.table {
            table.row.push(spans);
        }
    }

    fn end_row(&mut self) {
        if let Some(table) = &mut self.table {
            let row = std::mem::take(&mut table.row);
            if row.iter().any(|cell| !cell.is_empty()) {
                table.rows.push(row);
            }
        }
    }

    fn end_table(&mut self) {
        self.end_row();
        if let Some(table) = self.table.take() {
            if !table.rows.is_empty() {
                self.push(BlockKind::Table { rows: table.rows, aligns: table.aligns });
            }
        }
    }

    fn html(&mut self, html: &str) {
        let start = self.at;
        let mut rest = html;
        while !rest.is_empty() {
            self.at = start + html.len() - rest.len();
            let Some(open) = rest.find('<') else {
                self.html_text(rest);
                return;
            };
            self.html_text(&rest[..open]);
            rest = &rest[open..];
            let (closing, len) = if rest.starts_with("<!--") { ("-->", 3) } else { (">", 1) };
            let Some(close) = rest.find(closing) else {
                return;
            };
            let tag = &rest[1..close];
            rest = &rest[close + len..];
            let name: String = tag.trim_start_matches('/').chars().take_while(char::is_ascii_alphanumeric).collect();
            let name = name.to_ascii_lowercase();
            if matches!(name.as_str(), "script" | "style" | "svg") && !tag.starts_with('/') {
                let end = format!("</{name}");
                rest = rest.to_ascii_lowercase().find(&end).map_or("", |at| &rest[at..]);
            } else if tag.starts_with('/') {
                self.end_html(&name);
            } else {
                self.start_html(&name, tag);
            }
        }
    }

    fn html_text(&mut self, text: &str) {
        if text.is_empty() {
            return;
        }
        let words = text.split_whitespace().collect::<Vec<_>>().join(" ");
        let lead = if text.starts_with(char::is_whitespace) { " " } else { "" };
        let trail = if !words.is_empty() && text.ends_with(char::is_whitespace) { " " } else { "" };
        self.text(&decode_entities(&format!("{lead}{words}{trail}")));
    }

    fn start_html(&mut self, name: &str, tag: &str) {
        match name {
            "p" | "div" | "center" | "details" | "h1" | "h2" | "h3" | "h4" | "h5" | "h6" => {
                self.flush();
                // Un `<p>` sin cerrar acaba donde empieza el siguiente.
                if name == "p" && self.containers.last().is_some_and(|(open, _)| open == "p") {
                    self.containers.pop();
                }
                let centered = name == "center" || attribute(tag, "align").is_some_and(|align| align == "center");
                self.containers.push((name.to_owned(), centered));
                if let Some(level) = name.strip_prefix('h').and_then(|level| level.parse().ok()) {
                    self.heading = Some(level);
                }
            }
            "br" => self.text("\n"),
            "hr" => self.event(Event::Rule),
            "img" => {
                if let Some(source) = attribute(tag, "src").filter(|source| !source.is_empty()) {
                    let width = attribute(tag, "width").and_then(|width| width.trim_end_matches("px").parse().ok());
                    let text = attribute(tag, "alt").unwrap_or_default();
                    let link = self.links.last().cloned();
                    self.add(Span { text, link, image: Some(Image { source, width }), ..Default::default() });
                    self.add(Span::default());
                }
            }
            "a" => self.links.push(attribute(tag, "href").unwrap_or_default()),
            "b" | "strong" | "summary" | "th" => self.bold += 1,
            "i" | "em" => self.italic += 1,
            "s" | "del" => self.strike += 1,
            "code" | "kbd" | "tt" => self.code += 1,
            "ul" => self.start(Tag::List(None)),
            "ol" => self.start(Tag::List(Some(1))),
            "li" => self.start_item(),
            "table" => self.start_table(&[]),
            _ => {}
        }
        for name in ["id", "name"].into_iter().filter_map(|key| attribute(tag, key)) {
            self.anchors.push((name, self.blocks.len()));
        }
    }

    fn end_html(&mut self, name: &str) {
        match name {
            "p" | "div" | "center" | "details" | "h1" | "h2" | "h3" | "h4" | "h5" | "h6" => {
                self.flush();
                if let Some(at) = self.containers.iter().rposition(|(open, _)| open == name) {
                    self.containers.truncate(at);
                }
                if name.starts_with('h') {
                    self.heading = None;
                }
            }
            "a" => {
                self.links.pop();
            }
            "b" | "strong" => self.bold = self.bold.saturating_sub(1),
            "summary" => {
                self.flush();
                self.bold = self.bold.saturating_sub(1);
            }
            "i" | "em" => self.italic = self.italic.saturating_sub(1),
            "s" | "del" => self.strike = self.strike.saturating_sub(1),
            "code" | "kbd" | "tt" => self.code = self.code.saturating_sub(1),
            "ul" | "ol" => self.end_list(),
            "li" => self.end_item(),
            "td" => self.end_cell(),
            "th" => {
                self.bold = self.bold.saturating_sub(1);
                self.end_cell();
            }
            "tr" => self.end_row(),
            "table" => self.end_table(),
            _ => {}
        }
    }
}

fn level_number(level: HeadingLevel) -> u8 {
    level as u8
}

fn alert_title(kind: BlockQuoteKind) -> &'static str {
    match kind {
        BlockQuoteKind::Note => t!("Nota"),
        BlockQuoteKind::Tip => t!("Consejo"),
        BlockQuoteKind::Important => t!("Importante"),
        BlockQuoteKind::Warning => t!("Advertencia"),
        BlockQuoteKind::Caution => t!("Precaución"),
    }
}

fn is_blank(span: &Span) -> bool {
    span.image.is_none() && span.text.trim().is_empty()
}

fn same_style(a: &Span, b: &Span) -> bool {
    a.image.is_none()
        && (a.bold, a.italic, a.strike, a.code, &a.link) == (b.bold, b.italic, b.strike, b.code, &b.link)
}

/// Sin espacios en los extremos ni trozos vacíos.
fn trimmed(mut spans: Vec<Span>) -> Vec<Span> {
    while spans.first().is_some_and(is_blank) {
        spans.remove(0);
    }
    while spans.last().is_some_and(is_blank) {
        spans.pop();
    }
    if let Some(first) = spans.first_mut().filter(|span| span.image.is_none()) {
        first.text = first.text.trim_start().to_owned();
    }
    if let Some(last) = spans.last_mut().filter(|span| span.image.is_none()) {
        last.text = last.text.trim_end().to_owned();
    }
    spans.retain(|span| span.image.is_some() || !span.text.is_empty());
    spans
}

/// El valor de un atributo, con comillas o sin ellas.
fn attribute(tag: &str, name: &str) -> Option<String> {
    let lower = tag.to_ascii_lowercase();
    let mut from = 0;
    while let Some(found) = lower[from..].find(name) {
        let at = from + found;
        from = at + name.len();
        let starts_word = lower[..at].ends_with(|c: char| c.is_whitespace() || matches!(c, '"' | '\''));
        let Some(value) = tag[from..].trim_start().strip_prefix('=') else {
            continue;
        };
        if !starts_word {
            continue;
        }
        let value = value.trim_start();
        let raw = match value.chars().next()? {
            quote @ ('"' | '\'') => value[1..].split(quote).next()?,
            _ => value.split(|c: char| c.is_whitespace() || c == '>').next()?,
        };
        return Some(decode_entities(raw.trim()));
    }
    None
}

fn decode_entities(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(at) = rest.find('&') {
        out.push_str(&rest[..at]);
        rest = &rest[at..];
        let decoded = rest.find(';').filter(|end| *end <= 10).and_then(|end| {
            let entity = &rest[1..end];
            let number = entity.strip_prefix('#').and_then(|code| match code.strip_prefix(['x', 'X']) {
                Some(hex) => u32::from_str_radix(hex, 16).ok(),
                None => code.parse().ok(),
            });
            let found = match entity {
                "amp" => '&',
                "lt" => '<',
                "gt" => '>',
                "quot" => '"',
                "apos" => '\'',
                "nbsp" => '\u{a0}',
                "copy" => '©',
                "mdash" => '—',
                "ndash" => '–',
                "middot" => '·',
                "bull" => '•',
                "hellip" => '…',
                _ => char::from_u32(number?)?,
            };
            Some((found, end + 1))
        });
        let (found, len) = decoded.unwrap_or(('&', 1));
        out.push(found);
        rest = &rest[len..];
    }
    out.push_str(rest);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn plain(spans: &[Span]) -> String {
        spans.iter().map(|span| span.text.as_str()).collect()
    }

    #[test]
    fn lists_keep_markers_and_nesting() {
        let blocks = parse("3. tres\n4. cuatro\n   - dentro\n\n     otro párrafo\n- [x] hecho\n");
        let seen: Vec<(u8, Option<&str>, String)> = blocks
            .iter()
            .map(|block| match &block.kind {
                BlockKind::Paragraph(spans) => (block.indent, block.marker.as_deref(), plain(spans)),
                other => panic!("{other:?}"),
            })
            .collect();
        assert_eq!(
            seen,
            [
                (1, Some("3."), "tres".to_owned()),
                (1, Some("4."), "cuatro".to_owned()),
                (2, Some("◦"), "dentro".to_owned()),
                (2, None, "otro párrafo".to_owned()),
                (1, Some("☑"), "hecho".to_owned()),
            ]
        );
    }

    #[test]
    fn styles_links_and_images_become_spans() {
        let blocks = parse("Un **texto *mixto*** con `código` y [![logo](a.png) sitio](https://x.y).");
        let BlockKind::Paragraph(spans) = &blocks[0].kind else { panic!() };
        assert!(spans[1].bold && !spans[1].italic && spans[2].bold && spans[2].italic);
        assert!(spans.iter().any(|span| span.code && span.text == "código"));
        let image = spans.iter().find(|span| span.image.is_some()).unwrap();
        assert_eq!((image.text.as_str(), image.link.as_deref()), ("logo", Some("https://x.y")));
        assert!(spans.iter().any(|span| span.text == " sitio" && span.link.is_some()));
        assert_eq!(spans.last().unwrap().text, ".");
    }

    #[test]
    fn readme_html_is_understood_and_scripts_are_dropped() {
        let blocks = parse(
            "<h1 align=\"center\">\n  <img\n    src=\"https://x.y/l.png\" width=\"96\" alt=\"Logo\">\n  <br>Mi &amp; extensión\n</h1>\n\n\
             <p align=center><a href='https://z.w'><b>Sitio</b></a></p>\n<!-- nota\n > -->\n<script>malo()</script>\n\nNormal <kbd>Ctrl</kbd>\n\n\
             <table><tr><th>A</th><th>B</th></tr><tr><td>1</td><td><p>2</p></td></tr></table>\n",
        );
        let BlockKind::Heading(1, title) = &blocks[0].kind else { panic!("{blocks:?}") };
        assert!(blocks[0].centered);
        assert_eq!(title[0].image, Some(Image { source: "https://x.y/l.png".to_owned(), width: Some(96) }));
        assert!(title.last().unwrap().text.ends_with("Mi & extensión"));
        let BlockKind::Paragraph(site) = &blocks[1].kind else { panic!("{blocks:?}") };
        assert!(blocks[1].centered && site[0].bold && site[0].link.as_deref() == Some("https://z.w"));
        let BlockKind::Paragraph(normal) = &blocks[2].kind else { panic!("{blocks:?}") };
        assert!(!blocks[2].centered && normal[1].code && normal[1].text == "Ctrl");
        let BlockKind::Table { rows, .. } = &blocks[3].kind else { panic!("{blocks:?}") };
        assert_eq!((rows.len(), plain(&rows[0][1]), plain(&rows[1][1])), (2, "B".to_owned(), "2".to_owned()));
        assert_eq!(blocks.len(), 4);
    }

    #[test]
    fn code_tables_quotes_and_rules_are_blocks() {
        let blocks = parse("```rust ignore\nfn a() {}\n```\n\n| a | b |\n|---|--:|\n| 1 | **2** |\n\n> [!NOTE]\n> cita\n\n---\n");
        assert_eq!(blocks[0].kind, BlockKind::Code { language: "rust".to_owned(), text: "fn a() {}".to_owned() });
        assert!(matches!(&blocks[1].kind, BlockKind::Table { rows, aligns } if rows.len() == 2 && rows[1][1][0].bold && *aligns == [Align::Start, Align::End]));
        assert!(matches!(&blocks[2].kind, BlockKind::Paragraph(spans) if spans[0].text == "Nota" && spans[0].bold));
        assert!(blocks[3].quoted);
        assert_eq!(blocks[4].kind, BlockKind::Rule);
    }

    #[test]
    fn blocks_know_their_line_and_titles_their_name() {
        let text = "# Cómo se usa\n\nUno\ndos\n\n- a\n- b\n\n```sh\nls\n```\n\n| a |\n|---|\n| 1 |\n\n---\n\n\
                    <p>\n\n<a name=\"sitio\"></a>\n\n## Cómo se usa\n\n<div>\n  <h2 id=\"uso\">Uso (rápido)</h2>\n</div>\n";
        let document = parse_document(text);
        let lines: Vec<u32> = document.blocks.iter().map(|block| block.line).collect();
        assert_eq!(lines, [0, 2, 5, 6, 8, 12, 16, 22, 25]);
        let anchors: Vec<(&str, usize)> = document.anchors.iter().map(|(name, block)| (name.as_str(), *block)).collect();
        assert_eq!(anchors, [("cómo-se-usa", 0), ("sitio", 7), ("cómo-se-usa-1", 7), ("uso", 8), ("uso-rápido", 8)]);
    }

    #[test]
    fn odd_input_never_panics() {
        for text in ["", "<", "<img", "&", "&#xZZ;", "</p></p>", "<td>", "|", "<a href=>x", "é<b", "<p align=\"cénter\">ñ", "[", "<li>x</ul>"] {
            parse(text);
        }
    }
}
