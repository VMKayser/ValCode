//! Lo que necesita la página de una extensión: su descripción y su README en bloques.

use core_markdown::{Align, Block, BlockKind, Span};
use core_syntax::{Contribution, ExtensionDetails};

use crate::StyledSpan;

#[derive(Debug, Clone, uniffi::Record)]
pub struct ExtensionDetailsDto {
    pub license: String,
    pub repository: String,
    pub homepage: String,
    pub bugs: String,
    pub categories: Vec<String>,
    pub has_code: bool,
    pub contributions: Vec<ContributionDto>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ContributionDto {
    pub point: String,
    pub works: bool,
    pub items: Vec<ContributionItemDto>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ContributionItemDto {
    pub name: String,
    pub description: String,
    pub detail: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct MarkdownBlockDto {
    pub kind: MarkdownKindDto,
    pub indent: u8,
    pub marker: Option<String>,
    pub quoted: bool,
    pub centered: bool,
}

#[derive(Debug, Clone, uniffi::Enum)]
pub enum MarkdownKindDto {
    Paragraph { spans: Vec<MarkdownSpanDto> },
    Heading { level: u8, spans: Vec<MarkdownSpanDto> },
    /// Los colores cuentan sus columnas desde el principio de `text`, saltos de línea incluidos.
    Code { language: String, text: String, colors: Vec<StyledSpan> },
    Table { rows: Vec<Vec<Vec<MarkdownSpanDto>>>, aligns: Vec<MarkdownAlignDto> },
    Rule,
}

#[derive(Debug, Clone, Copy, uniffi::Enum)]
pub enum MarkdownAlignDto {
    Start,
    Center,
    End,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct MarkdownSpanDto {
    pub text: String,
    pub bold: bool,
    pub italic: bool,
    pub strike: bool,
    pub code: bool,
    pub link: Option<String>,
    pub image: Option<String>,
    pub image_width: Option<u32>,
}

impl From<ExtensionDetails> for ExtensionDetailsDto {
    fn from(details: ExtensionDetails) -> Self {
        Self {
            license: details.license,
            repository: details.repository,
            homepage: details.homepage,
            bugs: details.bugs,
            categories: details.categories,
            has_code: details.has_code,
            contributions: details.contributions.into_iter().map(ContributionDto::from).collect(),
        }
    }
}

impl From<Contribution> for ContributionDto {
    fn from(contribution: Contribution) -> Self {
        let items = contribution.items.into_iter().map(|item| ContributionItemDto {
            name: item.name,
            description: item.description,
            detail: item.detail,
        });
        Self { point: contribution.point, works: contribution.works, items: items.collect() }
    }
}

/// Qué enlaces se pueden seguir: los de fuera, o también los que llevan a otro archivo del proyecto.
#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum Links {
    Web,
    Project,
}

impl Links {
    fn allows(self, link: &str) -> bool {
        let is_web = link.starts_with("https://") || link.starts_with("http://");
        // Lo que va delante de los dos puntos es un esquema si no lleva ninguna barra.
        let scheme = link.split_once(':').map(|(scheme, _)| scheme).filter(|scheme| !scheme.contains(['/', '#', '?']));
        is_web || (self == Links::Project && !link.is_empty() && matches!(scheme, None | Some("mailto")))
    }
}

impl MarkdownBlockDto {
    pub(crate) fn new(block: Block, links: Links) -> Self {
        let spans_of = |spans| spans_of(spans, links);
        let kind = match block.kind {
            BlockKind::Paragraph(spans) => MarkdownKindDto::Paragraph { spans: spans_of(spans) },
            BlockKind::Heading(level, spans) => MarkdownKindDto::Heading { level, spans: spans_of(spans) },
            BlockKind::Code { language, text } => MarkdownKindDto::Code { language, text, colors: Vec::new() },
            BlockKind::Table { rows, aligns } => MarkdownKindDto::Table {
                rows: rows.into_iter().map(|row| row.into_iter().map(&spans_of).collect()).collect(),
                aligns: aligns.into_iter().map(MarkdownAlignDto::from).collect(),
            },
            BlockKind::Rule => MarkdownKindDto::Rule,
        };
        Self { kind, indent: block.indent, marker: block.marker, quoted: block.quoted, centered: block.centered }
    }
}

impl From<Align> for MarkdownAlignDto {
    fn from(align: Align) -> Self {
        match align {
            Align::Start => Self::Start,
            Align::Center => Self::Center,
            Align::End => Self::End,
        }
    }
}

fn spans_of(spans: Vec<Span>, links: Links) -> Vec<MarkdownSpanDto> {
    spans
        .into_iter()
        .map(|span| {
            let (image, image_width) = span.image.map_or((None, None), |image| (Some(image.source), image.width));
            MarkdownSpanDto {
                text: span.text,
                bold: span.bold,
                italic: span.italic,
                strike: span.strike,
                code: span.code,
                link: span.link.filter(|link| links.allows(link)),
                image,
                image_width,
            }
        })
        .collect()
}
