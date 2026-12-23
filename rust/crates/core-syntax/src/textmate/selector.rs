//! Selectores de ámbito de las inyecciones: `L:text.html -comment, source.js meta.tag`.

use crate::theme::is_within;

/// Un selector y su prioridad: `L:` gana a las reglas de la gramática y `R:` pierde.
#[derive(Debug)]
pub struct Selector {
    pub priority: i8,
    expression: Expression,
}

#[derive(Debug)]
enum Expression {
    /// Estos ámbitos aparecen en este orden, no necesariamente seguidos.
    Path(Vec<String>),
    Not(Box<Expression>),
    All(Vec<Expression>),
    Any(Vec<Expression>),
}

impl Selector {
    pub fn parse(source: &str) -> Vec<Selector> {
        let mut parser = Parser { tokens: tokens(source), at: 0 };
        let mut selectors = Vec::new();
        while let Some(token) = parser.peek() {
            let priority = match token {
                "L:" => -1,
                "R:" => 1,
                _ => 0,
            };
            if token.len() == 2 && token.ends_with(':') {
                parser.at += 1;
            }
            selectors.push(Selector { priority, expression: parser.all() });
            if parser.peek() != Some(",") {
                break;
            }
            parser.at += 1;
        }
        selectors
    }

    /// `scopes` va de fuera hacia dentro.
    pub fn matches(&self, scopes: &[&str]) -> bool {
        self.expression.matches(scopes)
    }
}

impl Expression {
    fn matches(&self, scopes: &[&str]) -> bool {
        match self {
            Expression::Path(path) => {
                let mut rest = scopes.iter();
                path.iter().all(|wanted| rest.any(|scope| is_within(scope, wanted)))
            }
            Expression::Not(inner) => !inner.matches(scopes),
            Expression::All(list) => list.iter().all(|e| e.matches(scopes)),
            Expression::Any(list) => list.iter().any(|e| e.matches(scopes)),
        }
    }
}

struct Parser<'a> {
    tokens: Vec<&'a str>,
    at: usize,
}

impl<'a> Parser<'a> {
    fn peek(&self) -> Option<&'a str> {
        self.tokens.get(self.at).copied()
    }

    fn all(&mut self) -> Expression {
        Expression::All(std::iter::from_fn(|| self.operand()).collect())
    }

    fn any(&mut self) -> Expression {
        let mut list = vec![self.all()];
        while matches!(self.peek(), Some("|" | ",")) {
            self.at += 1;
            list.push(self.all());
        }
        Expression::Any(list)
    }

    fn operand(&mut self) -> Option<Expression> {
        match self.peek()? {
            "-" => {
                self.at += 1;
                Some(Expression::Not(Box::new(self.operand()?)))
            }
            "(" => {
                self.at += 1;
                let inner = self.any();
                if self.peek() == Some(")") {
                    self.at += 1;
                }
                Some(inner)
            }
            "|" | "," | ")" => None,
            _ => {
                let mut path = Vec::new();
                while let Some(token) = self.peek().filter(|t| !matches!(*t, "|" | "," | "-" | "(" | ")")) {
                    path.push(token.to_owned());
                    self.at += 1;
                }
                Some(Expression::Path(path))
            }
        }
    }
}

fn tokens(source: &str) -> Vec<&str> {
    let is_name = |c: char| c.is_alphanumeric() || matches!(c, '_' | '.' | ':');
    let mut out = Vec::new();
    let mut rest = source;
    while let Some(start) = rest.find(|c: char| is_name(c) || matches!(c, ',' | '|' | '-' | '(' | ')')) {
        rest = &rest[start..];
        let end = if rest.starts_with("L:") || rest.starts_with("R:") {
            2
        } else if rest.starts_with(is_name) {
            rest.find(|c: char| !is_name(c) && c != '-').unwrap_or(rest.len())
        } else {
            1
        };
        out.push(&rest[..end]);
        rest = &rest[end..];
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn selectors_follow_paths_exclusions_and_alternatives() {
        let matches = |source: &str, scopes: &str| {
            let scopes: Vec<&str> = scopes.split(' ').collect();
            Selector::parse(source).iter().any(|s| s.matches(&scopes))
        };
        assert!(matches("L:text.html meta.tag -comment", "text.html.vue x meta.tag.start"));
        assert!(!matches("L:text.html meta.tag -comment", "text.html.vue meta.tag comment.block"));
        assert!(!matches("meta.tag text.html", "text.html meta.tag"));
        assert!(!matches("text.html", "text.htmlx"));
        assert!(matches("source.a, source.b", "source.b"));
        assert!(matches("source - (string | comment)", "source.a meta"));
        assert!(!matches("source - (string | comment)", "source.a string.quoted"));
        assert_eq!(Selector::parse("L:a, R:b, c").iter().map(|s| s.priority).collect::<Vec<_>>(), [-1, 1, 0]);
    }
}
