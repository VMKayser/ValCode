//! Las condiciones `when` de VS Code: `editorLangId == markdown && !editorReadonly`.

use fancy_regex::RegexBuilder;
use serde_json::Value;

/// Lo que vale una clave en este momento, si vale algo.
pub type Lookup<'a> = &'a dyn Fn(&str) -> Option<Value>;

/// Si se cumple. Una vacía se cumple siempre, y una mal escrita también, como en VS Code.
pub fn holds(when: &str, lookup: Lookup) -> bool {
    let mut parser = Parser { rest: when };
    match parser.either() {
        Some(expression) if parser.peek().is_empty() => expression.holds(lookup),
        _ => true,
    }
}

enum Expression<'a> {
    Constant(bool),
    Has(&'a str),
    Not(Box<Expression<'a>>),
    All(Vec<Expression<'a>>),
    Any(Vec<Expression<'a>>),
    Equals(&'a str, &'a str),
    Compares(&'a str, fn(f64, f64) -> bool, &'a str),
    Matches { key: &'a str, pattern: &'a str, flags: &'a str },
    /// El valor de la primera está en la lista, o en las claves del objeto, que hay en la segunda.
    IsIn(&'a str, &'a str),
}

impl Expression<'_> {
    fn holds(&self, lookup: Lookup) -> bool {
        match self {
            Self::Constant(value) => *value,
            Self::Has(key) => lookup(key).is_some_and(|value| is_truthy(&value)),
            Self::Not(inner) => !inner.holds(lookup),
            Self::All(parts) => parts.iter().all(|part| part.holds(lookup)),
            Self::Any(parts) => parts.iter().any(|part| part.holds(lookup)),
            Self::Equals(key, wanted) => lookup(key).is_some_and(|value| text(&value) == *wanted),
            Self::Compares(key, compare, limit) => {
                let value = lookup(key).and_then(|value| text(&value).trim().parse().ok());
                value.zip(limit.trim().parse().ok()).is_some_and(|(value, limit)| compare(value, limit))
            }
            Self::Matches { key, pattern, flags } => {
                let regex = RegexBuilder::new(pattern).case_insensitive(flags.contains('i')).multi_line(flags.contains('m')).build();
                let value = lookup(key).map(|value| text(&value)).unwrap_or_default();
                regex.is_ok_and(|regex| regex.is_match(&value).unwrap_or(false))
            }
            Self::IsIn(key, list) => {
                let Some(value) = lookup(key).map(|value| text(&value)) else { return false };
                match lookup(list) {
                    Some(Value::Array(items)) => items.iter().any(|item| text(item) == value),
                    Some(Value::Object(map)) => map.contains_key(&value),
                    _ => false,
                }
            }
        }
    }
}

fn is_truthy(value: &Value) -> bool {
    match value {
        Value::Null => false,
        Value::Bool(is_on) => *is_on,
        Value::Number(number) => number.as_f64() != Some(0.0),
        Value::String(text) => !text.is_empty(),
        Value::Array(_) | Value::Object(_) => true,
    }
}

fn text(value: &Value) -> String {
    match value {
        Value::String(text) => text.clone(),
        other => other.to_string(),
    }
}

struct Parser<'a> {
    rest: &'a str,
}

impl<'a> Parser<'a> {
    fn peek(&mut self) -> &'a str {
        self.rest = self.rest.trim_start();
        self.rest
    }

    fn take(&mut self, token: &str) -> bool {
        let rest = self.peek().strip_prefix(token);
        self.rest = rest.unwrap_or(self.rest);
        rest.is_some()
    }

    /// Una palabra suelta, como `in`.
    fn take_word(&mut self, word: &str) -> bool {
        self.peek();
        let before = self.rest;
        if self.word() == Some(word) {
            return true;
        }
        self.rest = before;
        false
    }

    fn word(&mut self) -> Option<&'a str> {
        let rest = self.peek();
        let end = rest.find(|c: char| c.is_whitespace() || "()!&|=~'".contains(c)).unwrap_or(rest.len());
        let (word, after) = rest.split_at(end);
        self.rest = after;
        (!word.is_empty()).then_some(word)
    }

    /// Hasta el siguiente `mark` sin barra invertida delante.
    fn until(&mut self, mark: char) -> Option<&'a str> {
        let mut is_escaped = false;
        let end = self.rest.find(|c: char| {
            let is_end = c == mark && !is_escaped;
            is_escaped = c == '\\' && !is_escaped;
            is_end
        })?;
        let inside = &self.rest[..end];
        self.rest = &self.rest[end + mark.len_utf8()..];
        Some(inside)
    }

    fn either(&mut self) -> Option<Expression<'a>> {
        self.list("||", Self::every, Expression::Any)
    }

    fn every(&mut self) -> Option<Expression<'a>> {
        self.list("&&", Self::term, Expression::All)
    }

    fn list(
        &mut self,
        separator: &str,
        part: fn(&mut Self) -> Option<Expression<'a>>,
        join: fn(Vec<Expression<'a>>) -> Expression<'a>,
    ) -> Option<Expression<'a>> {
        let mut parts = vec![part(self)?];
        while self.take(separator) {
            parts.push(part(self)?);
        }
        if parts.len() == 1 { parts.pop() } else { Some(join(parts)) }
    }

    fn term(&mut self) -> Option<Expression<'a>> {
        if self.take("!") {
            return Some(Expression::Not(Box::new(self.term()?)));
        }
        if self.take("(") {
            let inner = self.either()?;
            return self.take(")").then_some(inner);
        }
        let key = self.word()?;
        match key {
            "true" => return Some(Expression::Constant(true)),
            "false" => return Some(Expression::Constant(false)),
            _ => {}
        }
        if self.take("=~") {
            self.take("/").then_some(())?;
            let pattern = self.until('/')?;
            let end = self.rest.find(|c: char| !c.is_ascii_alphabetic()).unwrap_or(self.rest.len());
            let (flags, after) = self.rest.split_at(end);
            self.rest = after;
            return Some(Expression::Matches { key, pattern, flags });
        }
        // Las de tres signos son de antes, y siguen valiendo.
        if self.take("===") || self.take("==") {
            return self.equals(key);
        }
        if self.take("!==") || self.take("!=") {
            return Some(Expression::Not(Box::new(self.equals(key)?)));
        }
        let comparisons: [(&str, fn(f64, f64) -> bool); 4] =
            [("<=", |a, b| a <= b), (">=", |a, b| a >= b), ("<", |a, b| a < b), (">", |a, b| a > b)];
        for (sign, compare) in comparisons {
            if self.take(sign) {
                return Some(Expression::Compares(key, compare, self.value()));
            }
        }
        if self.take_word("in") {
            return Some(Expression::IsIn(key, self.value()));
        }
        if self.take_word("not") {
            return self.take_word("in").then(|| Expression::Not(Box::new(Expression::IsIn(key, self.value()))));
        }
        Some(Expression::Has(key))
    }

    fn equals(&mut self, key: &'a str) -> Option<Expression<'a>> {
        let is_quoted = self.peek().starts_with('\'');
        Some(match self.value() {
            "true" if !is_quoted => Expression::Has(key),
            "false" if !is_quoted => Expression::Not(Box::new(Expression::Has(key))),
            value => Expression::Equals(key, value),
        })
    }

    fn value(&mut self) -> &'a str {
        if self.take("'") { self.until('\'') } else { self.word() }.unwrap_or_default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn lookup(key: &str) -> Option<Value> {
        Some(match key {
            "editorTextFocus" => json!(true),
            "editorReadonly" => json!(false),
            "editorLangId" => json!("markdown"),
            "resource" => json!("file:///w/a b.md"),
            "x:open" => json!({ "file:///w/a b.md": true }),
            "x:langs" => json!(["markdown", "rmd"]),
            "x:none" => json!([]),
            "count" => json!(2),
            "config.x.on" => json!(true),
            "config.x.mode" => json!("true"),
            _ => return None,
        })
    }

    #[test]
    fn conditions_are_read_like_vs_code_does() {
        let is_true = [
            "",
            "editorTextFocus && !editorReadonly && editorLangId =~ /^markdown$|^rmd$/",
            "editorLangId == markdown",
            "editorLangId == 'markdown' && config.x.on",
            "editorLangId != python && unknown != python",
            "config.x.on == true && editorReadonly == false && unknown == false",
            "config.x.mode == 'true'",
            "unknown || (editorTextFocus && !(editorReadonly || unknown))",
            "resource in x:open && editorLangId in x:langs && editorLangId not in x:none",
            "editorLangId not in unknown",
            "count > 1 && count >= 2 && count < 3 && count <= 2 && !(count > 2)",
            "resource =~ /^FILE:\\/\\/.*\\.md$/i",
            "true && !false",
            // Mal escritas.
            "editorReadonly &&",
            "(editorReadonly",
        ];
        for when in is_true {
            assert!(holds(when, &lookup), "{when}");
        }
        let is_false = [
            "false",
            "unknown",
            "x:none == true && unknown",
            "editorLangId == python",
            "editorLangId =~ /^MARK/",
            "unknown =~ /a/",
            "unknown == ''",
            "editorLangId =~ /(/",
            "unknown > 1",
            "unknown in x:langs",
            "editorTextFocus && editorReadonly || unknown",
        ];
        for when in is_false {
            assert!(!holds(when, &lookup), "{when}");
        }
    }
}
