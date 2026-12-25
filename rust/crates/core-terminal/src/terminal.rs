use std::collections::{HashMap, VecDeque};

use crate::color::{self, DEFAULT_BG, DEFAULT_FG};
use crate::width::char_columns;

/// Bits de [`Span::style`].
pub mod style {
    pub const BOLD: u8 = 1;
    pub const DIM: u8 = 1 << 1;
    pub const ITALIC: u8 = 1 << 2;
    pub const UNDERLINE: u8 = 1 << 3;
    pub const STRIKETHROUGH: u8 = 1 << 4;
}

const MIN_COLS: usize = 10;
const MAX_COLS: usize = 400;
const MIN_ROWS: usize = 4;
const MAX_ROWS: usize = 200;
const TAB_WIDTH: usize = 8;
/// Topes para que un flujo malicioso no haga crecer la memoria sin límite.
const MAX_ESCAPE_BYTES: usize = 512;
const MAX_MARKS_PER_CELL: usize = 16;
const MAX_RESPONSE_BYTES: usize = 4096;

/// Tramo de una línea con el mismo estilo.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Span {
    pub text: String,
    pub fg: u32,
    pub bg: u32,
    pub style: u8,
    /// Columnas que ocupa en pantalla.
    pub columns: usize,
    /// `true` si es una sola celda especial (emoji, ideograma, letra con marcas combinantes): se
    /// dibuja entera y ocupa justo `columns`. Si no, cada `char` del texto es una columna.
    pub is_cluster: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Line {
    /// Posición absoluta desde que se abrió la terminal: no cambia al desplazarse la pantalla.
    pub index: u64,
    pub spans: Vec<Span>,
}

/// Lo que cambió desde la revisión que ya tenía quien dibuja.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Frame {
    pub revision: u64,
    /// Nada de lo anterior sirve: `lines` trae todo el contenido.
    pub reset: bool,
    /// Primera línea que aún existe; las anteriores ya salieron del historial.
    pub first_index: u64,
    /// Líneas que hay que mostrar desde `first_index`. Las que no se conozcan están vacías.
    pub line_count: usize,
    pub lines: Vec<Line>,
    pub cursor_index: u64,
    pub cursor_col: usize,
    pub cursor_visible: bool,
    pub alternate_screen: bool,
    pub application_cursor_keys: bool,
    pub bracketed_paste: bool,
    pub title: String,
    pub cols: usize,
    pub rows: usize,
}

/// Una celda ocupa 16 bytes; las marcas combinantes, que casi nunca hay, van en tabla aparte.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Cell {
    ch: char,
    fg: u32,
    bg: u32,
    /// Índice en `Terminal::marks`; 0 si no tiene.
    marks: u16,
    style: u8,
    /// 2 en la primera celda de un carácter ancho y 0 en la que le sigue.
    width: u8,
}

impl Cell {
    fn blank(bg: u32) -> Self {
        Cell { ch: ' ', fg: DEFAULT_FG, bg, marks: 0, style: 0, width: 1 }
    }

    /// No se nota si se deja de dibujar al final de la línea.
    fn is_invisible(&self) -> bool {
        self.ch == ' '
            && self.width == 1
            && self.marks == 0
            && self.bg == DEFAULT_BG
            && self.style & (style::UNDERLINE | style::STRIKETHROUGH) == 0
    }

    fn same_look(&self, other: &Cell) -> bool {
        self.fg == other.fg && self.bg == other.bg && self.style == other.style
    }
}

#[derive(Debug, Clone)]
struct Row {
    cells: Vec<Cell>,
    /// Revisión en la que cambió por última vez.
    stamp: u64,
}

impl Row {
    fn blank(cols: usize, bg: u32, stamp: u64) -> Self {
        Row { cells: vec![Cell::blank(bg); cols], stamp }
    }

    fn visible_len(&self) -> usize {
        visible_len(&self.cells)
    }
}

fn visible_len(cells: &[Cell]) -> usize {
    cells.iter().rposition(|c| !c.is_invisible()).map_or(0, |i| i + 1)
}

/// Línea que ya salió de la pantalla: no vuelve a cambiar.
#[derive(Debug)]
struct HistoryRow {
    cells: Box<[Cell]>,
    stamp: u64,
    pushed_at: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Pen {
    fg: u32,
    bg: u32,
    style: u8,
    inverse: bool,
}

impl Default for Pen {
    fn default() -> Self {
        Pen { fg: DEFAULT_FG, bg: DEFAULT_BG, style: 0, inverse: false }
    }
}

#[derive(Debug, Clone, Copy, Default)]
struct Cursor {
    row: usize,
    col: usize,
    /// Se escribió en la última columna: el salto de línea espera al siguiente carácter.
    pending_wrap: bool,
}

#[derive(Debug, Clone, Copy, Default)]
struct SavedCursor {
    cursor: Cursor,
    pen: Pen,
    line_drawing: [bool; 2],
    active_charset: usize,
}

#[derive(Debug)]
struct SavedScreen {
    screen: VecDeque<Row>,
    cursor: Cursor,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum State {
    Ground,
    Esc,
    EscIntermediate(u8),
    Csi,
    Osc,
    OscEsc,
    /// DCS, APC, PM y SOS: se ignoran hasta su terminador.
    Ignored,
    IgnoredEsc,
}

#[derive(Debug, Clone, Copy)]
struct Param {
    /// `None` si se dejó vacío.
    value: Option<u32>,
    /// Iba detrás de `:` y no de `;` (subparámetro del anterior).
    is_sub: bool,
}

#[derive(Debug)]
pub struct Terminal {
    cols: usize,
    rows: usize,
    max_history: usize,
    screen: VecDeque<Row>,
    history: VecDeque<HistoryRow>,
    /// Líneas descartadas del principio del historial.
    dropped: u64,
    cursor: Cursor,
    saved_cursor: SavedCursor,
    /// Pantalla principal mientras un programa usa la alternativa (vim, less, htop).
    primary: Option<SavedScreen>,
    /// Región de desplazamiento DECSTBM, filas inclusivas.
    scroll_top: usize,
    scroll_bottom: usize,
    pen: Pen,
    line_drawing: [bool; 2],
    active_charset: usize,
    last_printed: Option<char>,
    cursor_visible: bool,
    application_cursor_keys: bool,
    bracketed_paste: bool,
    autowrap: bool,
    insert_mode: bool,
    title: String,
    marks: Vec<String>,
    marks_index: HashMap<String, u16>,
    revision: u64,
    /// Última revisión en la que las líneas dejaron de corresponder a las que ya se entregaron.
    reset_at: u64,
    state: State,
    escape: Vec<u8>,
    params: Vec<Param>,
    utf8_pending: Vec<u8>,
    responses: Vec<u8>,
    theme: (u32, u32),
}

impl Terminal {
    pub fn new(cols: usize, rows: usize, max_history: usize) -> Self {
        let cols = cols.clamp(MIN_COLS, MAX_COLS);
        let rows = rows.clamp(MIN_ROWS, MAX_ROWS);
        Terminal {
            cols,
            rows,
            max_history,
            screen: (0..rows).map(|_| Row::blank(cols, DEFAULT_BG, 0)).collect(),
            history: VecDeque::new(),
            dropped: 0,
            cursor: Cursor::default(),
            saved_cursor: SavedCursor::default(),
            primary: None,
            scroll_top: 0,
            scroll_bottom: rows - 1,
            pen: Pen::default(),
            line_drawing: [false; 2],
            active_charset: 0,
            last_printed: None,
            cursor_visible: true,
            application_cursor_keys: false,
            bracketed_paste: false,
            autowrap: true,
            insert_mode: false,
            title: String::new(),
            marks: vec![String::new()],
            marks_index: HashMap::new(),
            revision: 1,
            reset_at: 1,
            state: State::Ground,
            escape: Vec::new(),
            params: Vec::new(),
            utf8_pending: Vec::with_capacity(4),
            responses: Vec::new(),
            theme: (0xFFCC_CCCC, 0xFF18_1818),
        }
    }

    /// El texto y el fondo del tema en uso, en ARGB, para los programas que los preguntan.
    pub fn set_theme(&mut self, fg: u32, bg: u32) {
        self.theme = (fg, bg);
    }

    pub fn revision(&self) -> u64 {
        self.revision
    }

    /// Lo que el programa espera recibir por su entrada (posición del cursor, tipo de terminal).
    /// Sin estas respuestas, fzf, vim o algunos prompts se quedan esperando.
    pub fn take_responses(&mut self) -> Vec<u8> {
        std::mem::take(&mut self.responses)
    }

    /// Procesa la salida de la shell, partida en trozos arbitrarios.
    pub fn feed(&mut self, bytes: &[u8]) {
        if bytes.is_empty() {
            return;
        }
        self.revision += 1;
        let mut rest = bytes;
        while let Some(&byte) = rest.first() {
            let used = if self.state == State::Ground {
                self.ground(rest)
            } else {
                self.escape_byte(byte);
                1
            };
            rest = &rest[used..];
        }
    }

    pub fn resize(&mut self, cols: usize, rows: usize) {
        let cols = cols.clamp(MIN_COLS, MAX_COLS);
        let rows = rows.clamp(MIN_ROWS, MAX_ROWS);
        if cols == self.cols && rows == self.rows {
            return;
        }
        self.revision += 1;
        if cols != self.cols {
            self.reset_at = self.revision;
        }

        // Al encoger, lo de arriba pasa al historial para que el prompt siga a la vista. También en
        // la pantalla principal guardada: abrir el teclado dentro de vim no debe borrar el prompt.
        let is_alternate = self.primary.is_some();
        let (mut main, mut main_cursor) = match self.primary.take() {
            Some(saved) => (saved.screen, saved.cursor),
            None => (std::mem::take(&mut self.screen), self.cursor),
        };
        while main.len() > rows && main_cursor.row >= rows {
            if let Some(top) = main.pop_front() {
                self.push_history(top);
            }
            main_cursor.row -= 1;
        }
        self.fit(&mut main, cols, rows);
        clamp_cursor(&mut main_cursor, cols, rows);
        if is_alternate {
            self.primary = Some(SavedScreen { screen: main, cursor: main_cursor });
            let mut alternate = std::mem::take(&mut self.screen);
            self.fit(&mut alternate, cols, rows);
            self.screen = alternate;
            clamp_cursor(&mut self.cursor, cols, rows);
        } else {
            self.screen = main;
            self.cursor = main_cursor;
        }
        clamp_cursor(&mut self.saved_cursor.cursor, cols, rows);
        self.cols = cols;
        self.rows = rows;
        self.reset_scroll_region();
    }

    fn fit(&self, screen: &mut VecDeque<Row>, cols: usize, rows: usize) {
        screen.truncate(rows);
        for row in screen.iter_mut() {
            row.cells.resize(cols, Cell::blank(DEFAULT_BG));
        }
        while screen.len() < rows {
            screen.push_back(Row::blank(cols, DEFAULT_BG, self.revision));
        }
    }

    /// Borra la pantalla y el historial.
    pub fn clear(&mut self) {
        self.revision += 1;
        self.clear_history();
        self.reset_scroll_region();
        self.cursor = Cursor::default();
        let bg = DEFAULT_BG;
        for r in 0..self.rows {
            self.fill(r, 0, self.cols, bg);
        }
    }

    pub fn plain_text(&self) -> String {
        let history = self.history.iter().map(|r| &r.cells[..]);
        let screen = self.screen.iter().map(|r| &r.cells[..]);
        let mut lines: Vec<String> = if self.primary.is_some() {
            screen.map(|c| self.row_text(c)).collect()
        } else {
            history.chain(screen).map(|c| self.row_text(c)).collect()
        };
        while lines.len() > 1 && lines.last().is_some_and(String::is_empty) {
            lines.pop();
        }
        lines.join("\n")
    }

    fn row_text(&self, cells: &[Cell]) -> String {
        let mut text = String::with_capacity(cells.len());
        for cell in cells.iter().filter(|c| c.width != 0) {
            text.push(cell.ch);
            text.push_str(&self.marks[cell.marks as usize]);
        }
        text.truncate(text.trim_end().len());
        text
    }

    /// Estado para dibujar. `since` es la revisión del último [`Frame`] recibido (0 si ninguno).
    pub fn frame(&self, since: u64) -> Frame {
        let reset = since < self.reset_at || since > self.revision;
        let since = if reset { 0 } else { since };
        let alternate = self.primary.is_some();
        let mut lines = Vec::new();

        let (first_index, screen_index, shown) = if alternate {
            (0, 0, self.rows)
        } else {
            // Las líneas del historial entran en orden: basta con mirar las que llegaron después.
            let new_rows = self.history.iter().rev().take_while(|r| reset || r.pushed_at > since).count();
            let skip = self.history.len() - new_rows;
            for (offset, row) in self.history.iter().enumerate().skip(skip) {
                if reset || row.stamp > since {
                    lines.push(Line { index: self.dropped + offset as u64, spans: self.spans(&row.cells) });
                }
            }
            let last_used = self.screen.iter().rposition(|r| r.visible_len() > 0).unwrap_or(0);
            (self.dropped, self.dropped + self.history.len() as u64, self.cursor.row.max(last_used) + 1)
        };
        for (r, row) in self.screen.iter().take(shown).enumerate() {
            if reset || row.stamp > since {
                lines.push(Line { index: screen_index + r as u64, spans: self.spans(&row.cells) });
            }
        }

        Frame {
            revision: self.revision,
            reset,
            first_index,
            line_count: (screen_index - first_index) as usize + shown,
            lines,
            cursor_index: screen_index + self.cursor.row as u64,
            cursor_col: self.cursor.col,
            cursor_visible: self.cursor_visible,
            alternate_screen: alternate,
            application_cursor_keys: self.application_cursor_keys,
            bracketed_paste: self.bracketed_paste,
            title: self.title.clone(),
            cols: self.cols,
            rows: self.rows,
        }
    }

    fn spans(&self, cells: &[Cell]) -> Vec<Span> {
        let cells = &cells[..visible_len(cells)];
        let mut spans: Vec<Span> = Vec::new();
        let mut look: Option<Cell> = None;
        let mut i = 0;
        while i < cells.len() {
            let cell = cells[i];
            let is_wide = cell.width == 2 && cells.get(i + 1).is_some_and(|c| c.width == 0);
            if is_wide || cell.marks != 0 || cell.ch as u32 > 0xFFFF {
                let mut text = String::from(cell.ch);
                text.push_str(&self.marks[cell.marks as usize]);
                spans.push(span(&cell, text, if is_wide { 2 } else { 1 }, true));
                look = None;
                i += if is_wide { 2 } else { 1 };
                continue;
            }
            // Medio carácter ancho que quedó suelto: un espacio.
            let ch = if cell.width == 1 { cell.ch } else { ' ' };
            match spans.last_mut() {
                Some(last) if look.is_some_and(|l| l.same_look(&cell)) => {
                    last.text.push(ch);
                    last.columns += 1;
                }
                _ => {
                    spans.push(span(&cell, String::from(ch), 1, false));
                    look = Some(cell);
                }
            }
            i += 1;
        }
        spans
    }

    // ---- Entrada ----

    /// Consume texto normal del principio de `buf` y devuelve cuántos bytes usó.
    fn ground(&mut self, buf: &[u8]) -> usize {
        if !self.utf8_pending.is_empty() {
            return self.resume_utf8(buf[0]);
        }
        let byte = buf[0];
        match byte {
            0x20..=0x7E => {
                let run = buf.iter().take_while(|b| (0x20..=0x7E).contains(*b)).count();
                self.print_ascii(&buf[..run]);
                run
            }
            0..=0x1F | 0x7F => {
                self.control(byte);
                1
            }
            _ => {
                let expected = match byte {
                    0xC2..=0xDF => 2,
                    0xE0..=0xEF => 3,
                    0xF0..=0xF4 => 4,
                    _ => 1,
                };
                let chunk = &buf[..expected.min(buf.len())];
                match std::str::from_utf8(chunk) {
                    Ok(text) => {
                        text.chars().for_each(|c| self.print(c));
                        chunk.len()
                    }
                    Err(e) => match e.error_len() {
                        Some(bad) => {
                            self.print(char::REPLACEMENT_CHARACTER);
                            bad
                        }
                        None => {
                            self.utf8_pending.extend_from_slice(chunk);
                            chunk.len()
                        }
                    },
                }
            }
        }
    }

    /// Sigue un carácter que llegó partido entre dos trozos.
    fn resume_utf8(&mut self, byte: u8) -> usize {
        self.utf8_pending.push(byte);
        match std::str::from_utf8(&self.utf8_pending).map(|s| s.chars().next()) {
            Ok(ch) => {
                self.utf8_pending.clear();
                if let Some(ch) = ch {
                    self.print(ch);
                }
                1
            }
            Err(e) if e.error_len().is_none() => 1,
            Err(_) => {
                // El byte nuevo no era la continuación: se procesa por su cuenta.
                self.utf8_pending.clear();
                self.print(char::REPLACEMENT_CHARACTER);
                0
            }
        }
    }

    fn control(&mut self, byte: u8) {
        match byte {
            0x08 => {
                if self.cursor.pending_wrap {
                    self.cursor.pending_wrap = false;
                } else {
                    self.cursor.col = self.cursor.col.saturating_sub(1);
                }
            }
            b'\t' => self.tab_forward(1),
            b'\n' | 0x0B | 0x0C => self.line_feed(),
            b'\r' => self.move_to_col(0),
            0x0E => self.active_charset = 1,
            0x0F => self.active_charset = 0,
            0x1B => self.state = State::Esc,
            _ => {}
        }
    }

    fn escape_byte(&mut self, byte: u8) {
        // CAN y SUB abandonan cualquier secuencia a medias.
        if matches!(byte, 0x18 | 0x1A) {
            self.escape.clear();
            self.state = State::Ground;
            return;
        }
        match self.state {
            State::Ground => {}
            State::Esc => self.esc_dispatch(byte),
            State::EscIntermediate(kind) => {
                if byte < 0x20 {
                    self.state = State::Ground;
                    self.control(byte);
                } else if byte >= 0x30 {
                    match kind {
                        b'(' => self.line_drawing[0] = byte == b'0',
                        b')' => self.line_drawing[1] = byte == b'0',
                        _ => {}
                    }
                    self.state = State::Ground;
                }
            }
            State::Csi => match byte {
                0x1B => {
                    self.escape.clear();
                    self.state = State::Esc;
                }
                0..=0x1F => self.control(byte),
                0x40..=0x7E => {
                    self.state = State::Ground;
                    let sequence = std::mem::take(&mut self.escape);
                    self.csi_dispatch(&sequence, byte);
                    self.escape = sequence;
                    self.escape.clear();
                }
                _ => self.collect(byte),
            },
            State::Osc => match byte {
                0x07 => self.osc_dispatch(),
                0x1B => self.state = State::OscEsc,
                _ => self.collect(byte),
            },
            State::OscEsc => {
                if byte == b'\\' {
                    self.osc_dispatch();
                } else {
                    self.escape.clear();
                    self.state = State::Esc;
                    self.esc_dispatch(byte);
                }
            }
            State::Ignored => match byte {
                0x07 => self.state = State::Ground,
                0x1B => self.state = State::IgnoredEsc,
                _ => {}
            },
            State::IgnoredEsc => {
                self.state = match byte {
                    b'\\' => State::Ground,
                    0x1B => State::IgnoredEsc,
                    _ => State::Ignored,
                }
            }
        }
    }

    fn collect(&mut self, byte: u8) {
        if self.escape.len() < MAX_ESCAPE_BYTES {
            self.escape.push(byte);
        }
    }

    fn esc_dispatch(&mut self, byte: u8) {
        self.state = State::Ground;
        match byte {
            b'[' => self.state = State::Csi,
            b']' => self.state = State::Osc,
            b'P' | b'_' | b'^' | b'X' => self.state = State::Ignored,
            0x20..=0x2F => self.state = State::EscIntermediate(byte),
            0x1B => self.state = State::Esc,
            0..=0x1F => {
                self.control(byte);
                self.state = State::Esc;
            }
            b'c' => self.full_reset(),
            b'7' => self.save_cursor(),
            b'8' => self.restore_cursor(),
            b'D' => self.line_feed(),
            b'E' => {
                self.cursor.col = 0;
                self.line_feed();
            }
            b'M' => self.reverse_index(),
            _ => {}
        }
        self.escape.clear();
    }

    fn osc_dispatch(&mut self) {
        self.state = State::Ground;
        let raw = std::mem::take(&mut self.escape);
        let text = String::from_utf8_lossy(&raw);
        if let Some((code, value)) = text.split_once(';') {
            match code {
                "0" | "2" if !value.trim().is_empty() => {
                    self.title = value.trim().chars().filter(|c| !c.is_control()).collect();
                }
                // vim, bat o delta preguntan los colores para elegir un tema claro u oscuro.
                "10" if value == "?" => self.respond_color(10, self.theme.0),
                "11" if value == "?" => self.respond_color(11, self.theme.1),
                _ => {}
            }
        }
        self.escape = raw;
        self.escape.clear();
    }

    fn respond_color(&mut self, code: u32, argb: u32) {
        let [_, r, g, b] = argb.to_be_bytes();
        self.respond(&format!("\x1b]{code};rgb:{r:02x}{r:02x}/{g:02x}{g:02x}/{b:02x}{b:02x}\x1b\\"));
    }

    fn respond(&mut self, text: &str) {
        if self.responses.len() + text.len() <= MAX_RESPONSE_BYTES {
            self.responses.extend_from_slice(text.as_bytes());
        }
    }

    // ---- Secuencias CSI ----

    fn csi_dispatch(&mut self, sequence: &[u8], action: u8) {
        let (prefix, body) = match sequence.first() {
            Some(&p @ (b'<' | b'=' | b'>' | b'?')) => (Some(p), &sequence[1..]),
            _ => (None, sequence),
        };
        let params_len = body.iter().take_while(|b| (0x30..=0x3B).contains(*b)).count();
        let intermediates = &body[params_len..];
        let mut params = std::mem::take(&mut self.params);
        parse_params(&body[..params_len], &mut params);

        match (prefix, intermediates) {
            (None, []) => self.csi(&params, action),
            (None, b"!") if action == b'p' => self.soft_reset(),
            (Some(b'?'), []) => match action {
                b'h' | b'l' => {
                    for param in &params {
                        self.set_private_mode(param.value.unwrap_or(0), action == b'h');
                    }
                }
                b'J' | b'K' => self.csi(&params, action),
                b'n' if first(&params) == Some(6) => {
                    let reply = format!("\x1b[?{};{}R", self.cursor.row + 1, self.cursor.col + 1);
                    self.respond(&reply);
                }
                _ => {}
            },
            (Some(b'>'), []) if action == b'c' => self.respond("\x1b[>1;10;0c"),
            _ => {}
        }
        self.params = params;
    }

    fn csi(&mut self, params: &[Param], action: u8) {
        let nth = |i: usize, default: usize| match params.get(i).and_then(|p| p.value) {
            Some(v) if v > 0 => v as usize,
            _ => default,
        };
        let count = nth(0, 1);
        let mode = first(params).unwrap_or(0);
        let (last_row, last_col) = (self.rows - 1, self.cols - 1);
        let Cursor { row, col, .. } = self.cursor;

        match action {
            b'A' => self.move_to(row.saturating_sub(count), col),
            b'B' | b'e' => self.move_to((row + count).min(last_row), col),
            b'C' | b'a' => self.move_to_col((col + count).min(last_col)),
            b'D' => self.move_to_col(col.saturating_sub(count)),
            b'E' => self.move_to((row + count).min(last_row), 0),
            b'F' => self.move_to(row.saturating_sub(count), 0),
            b'G' | b'`' => self.move_to_col((count - 1).min(last_col)),
            b'd' => self.move_to((count - 1).min(last_row), col),
            b'H' | b'f' => self.move_to((count - 1).min(last_row), (nth(1, 1) - 1).min(last_col)),
            b'I' => self.tab_forward(count),
            b'Z' => {
                let stops = count.min(self.cols);
                let target = (0..stops).fold(col, |c, _| c.saturating_sub(1) / TAB_WIDTH * TAB_WIDTH);
                self.move_to_col(target);
            }
            b'@' => {
                self.insert_blanks(count);
                self.cursor.pending_wrap = false;
            }
            b'P' => {
                let n = count.min(self.cols - col);
                let bg = self.pen.bg;
                self.row_mut(row).cells.copy_within(col + n.., col);
                self.fill(row, self.cols - n, self.cols, bg);
                self.cursor.pending_wrap = false;
            }
            b'X' => {
                self.fill(row, col, (col + count).min(self.cols), self.pen.bg);
                self.cursor.pending_wrap = false;
            }
            b'L' | b'M' => {
                if (self.scroll_top..=self.scroll_bottom).contains(&row) {
                    if action == b'L' {
                        self.shift_down(row, self.scroll_bottom, count);
                    } else {
                        self.shift_up(row, self.scroll_bottom, count);
                    }
                    self.cursor.col = 0;
                }
                self.cursor.pending_wrap = false;
            }
            b'S' => self.scroll_up(count),
            b'T' => self.shift_down(self.scroll_top, self.scroll_bottom, count),
            b'b' => {
                // ncurses repite así los caracteres iguales (barras de htop, bordes).
                if let Some(ch) = self.last_printed {
                    for _ in 0..count.min(self.cols * self.rows) {
                        self.print(ch);
                    }
                }
            }
            b'J' => self.erase_display(mode),
            b'K' => {
                let bg = self.pen.bg;
                match mode {
                    0 => self.fill(row, col, self.cols, bg),
                    1 => self.fill(row, 0, col + 1, bg),
                    2 => self.fill(row, 0, self.cols, bg),
                    _ => {}
                }
                self.cursor.pending_wrap = false;
            }
            b'm' => self.set_graphics(params),
            b'h' | b'l' => {
                if params.iter().any(|p| p.value == Some(4)) {
                    self.insert_mode = action == b'h';
                }
            }
            b'r' => {
                let top = nth(0, 1) - 1;
                let bottom = (nth(1, self.rows) - 1).min(last_row);
                if top < bottom {
                    self.scroll_top = top;
                    self.scroll_bottom = bottom;
                } else {
                    self.reset_scroll_region();
                }
                self.move_to(0, 0);
            }
            b'n' => match mode {
                5 => self.respond("\x1b[0n"),
                6 => self.respond(&format!("\x1b[{};{}R", row + 1, col + 1)),
                _ => {}
            },
            b'c' if mode == 0 => self.respond("\x1b[?62;22c"),
            b's' => self.save_cursor(),
            b'u' => self.restore_cursor(),
            _ => {}
        }
    }

    fn set_private_mode(&mut self, mode: u32, enable: bool) {
        match mode {
            1 => self.application_cursor_keys = enable,
            7 => self.autowrap = enable,
            25 => self.cursor_visible = enable,
            2004 => self.bracketed_paste = enable,
            1048 if enable => self.save_cursor(),
            1048 => self.restore_cursor(),
            47 | 1047 | 1049 => {
                if enable {
                    self.enter_alternate(mode == 1049);
                } else {
                    self.leave_alternate();
                }
                self.reset_scroll_region();
            }
            _ => {}
        }
    }

    fn enter_alternate(&mut self, home_cursor: bool) {
        let blank = (0..self.rows).map(|_| Row::blank(self.cols, DEFAULT_BG, self.revision)).collect();
        let previous = std::mem::replace(&mut self.screen, blank);
        if self.primary.is_none() {
            self.primary = Some(SavedScreen { screen: previous, cursor: self.cursor });
            self.reset_at = self.revision;
        }
        if home_cursor {
            self.cursor = Cursor::default();
        }
    }

    fn leave_alternate(&mut self) {
        if let Some(saved) = self.primary.take() {
            self.screen = saved.screen;
            self.cursor = saved.cursor;
            self.reset_at = self.revision;
        }
    }

    fn set_graphics(&mut self, params: &[Param]) {
        if params.is_empty() {
            self.pen = Pen::default();
            return;
        }
        let mut i = 0;
        while i < params.len() {
            let code = params[i].value.unwrap_or(0);
            // Subparámetros separados por ':' que pertenecen a este código (4:3, 38:2::r:g:b).
            let subs = params[i + 1..].iter().take_while(|p| p.is_sub).count();
            let sub = &params[i + 1..i + 1 + subs];
            i += 1 + subs;
            match code {
                0 => self.pen = Pen::default(),
                1 => self.pen.style |= style::BOLD,
                2 => self.pen.style |= style::DIM,
                3 => self.pen.style |= style::ITALIC,
                4 if first(sub) == Some(0) => self.pen.style &= !style::UNDERLINE,
                4 | 21 => self.pen.style |= style::UNDERLINE,
                7 => self.pen.inverse = true,
                9 => self.pen.style |= style::STRIKETHROUGH,
                22 => self.pen.style &= !(style::BOLD | style::DIM),
                23 => self.pen.style &= !style::ITALIC,
                24 => self.pen.style &= !style::UNDERLINE,
                27 => self.pen.inverse = false,
                29 => self.pen.style &= !style::STRIKETHROUGH,
                30..=37 => self.pen.fg = color::indexed(code - 30),
                39 => self.pen.fg = DEFAULT_FG,
                40..=47 => self.pen.bg = color::indexed(code - 40),
                49 => self.pen.bg = DEFAULT_BG,
                90..=97 => self.pen.fg = color::indexed(code - 82),
                100..=107 => self.pen.bg = color::indexed(code - 92),
                38 | 48 | 58 => {
                    let parsed = if subs > 0 {
                        extended_color(sub, true).map(|(c, _)| c)
                    } else {
                        extended_color(&params[i..], false).map(|(c, used)| {
                            i += used;
                            c
                        })
                    };
                    match (code, parsed) {
                        (38, Some(c)) => self.pen.fg = c,
                        (48, Some(c)) => self.pen.bg = c,
                        _ => {} // 58: color del subrayado, no se dibuja
                    }
                }
                _ => {}
            }
        }
    }

    fn soft_reset(&mut self) {
        self.pen = Pen::default();
        self.line_drawing = [false; 2];
        self.active_charset = 0;
        self.cursor_visible = true;
        self.application_cursor_keys = false;
        self.autowrap = true;
        self.insert_mode = false;
        self.saved_cursor = SavedCursor::default();
        self.reset_scroll_region();
    }

    fn full_reset(&mut self) {
        self.leave_alternate();
        self.soft_reset();
        self.bracketed_paste = false;
        self.clear();
    }

    // ---- Escritura ----

    fn print_ascii(&mut self, run: &[u8]) {
        if self.insert_mode || self.line_drawing[self.active_charset] || !self.autowrap {
            run.iter().for_each(|&b| self.print(b as char));
            return;
        }
        self.last_printed = run.last().map(|&b| b as char);
        let template = self.pen_cell(' ', 1);
        let mut rest = run;
        while !rest.is_empty() {
            self.wrap_if_pending();
            let Cursor { row, col, .. } = self.cursor;
            let n = rest.len().min(self.cols - col);
            self.split_wide_at(row, col, col + n);
            let cells = &mut self.row_mut(row).cells[col..col + n];
            for (cell, &byte) in cells.iter_mut().zip(rest) {
                *cell = Cell { ch: byte as char, ..template };
            }
            self.advance(n);
            rest = &rest[n..];
        }
    }

    fn print(&mut self, ch: char) {
        let ch = if self.line_drawing[self.active_charset] { line_drawing(ch) } else { ch };
        let width = char_columns(ch);
        if width == 0 {
            if ch as u32 > 0x9F {
                self.attach_mark(ch);
            }
            return;
        }
        self.last_printed = Some(ch);
        self.wrap_if_pending();
        if width == 2 && self.cursor.col == self.cols - 1 {
            if !self.autowrap {
                return;
            }
            // No cabe en la última columna: como xterm, se deja en blanco y pasa a la siguiente.
            let Cursor { row, col, .. } = self.cursor;
            self.split_wide_at(row, col, col + 1);
            self.row_mut(row).cells[col] = self.pen_cell(' ', 1);
            self.cursor.col = 0;
            self.line_feed();
        }
        if self.insert_mode {
            self.insert_blanks(width);
        }
        let Cursor { row, col, .. } = self.cursor;
        self.split_wide_at(row, col, col + width);
        let cell = self.pen_cell(ch, width as u8);
        let filler = self.pen_cell(' ', 0);
        let cells = &mut self.row_mut(row).cells;
        cells[col] = cell;
        if width == 2 {
            cells[col + 1] = filler;
        }
        self.advance(width);
    }

    fn pen_cell(&self, ch: char, width: u8) -> Cell {
        let Pen { fg, bg, style, inverse } = self.pen;
        let (fg, bg) = if inverse { (bg, fg) } else { (fg, bg) };
        Cell { ch, fg, bg, marks: 0, style, width }
    }

    fn advance(&mut self, columns: usize) {
        self.cursor.col += columns;
        if self.cursor.col >= self.cols {
            self.cursor.col = self.cols - 1;
            self.cursor.pending_wrap = self.autowrap;
        }
    }

    fn wrap_if_pending(&mut self) {
        if self.cursor.pending_wrap {
            self.cursor.col = 0;
            self.line_feed();
        }
    }

    /// Al sobrescribir `[start, end)`, borra la otra mitad de los caracteres anchos que corta.
    fn split_wide_at(&mut self, row: usize, start: usize, end: usize) {
        let cells = &mut self.screen[row].cells;
        if start > 0 && cells[start].width == 0 && cells[start - 1].width == 2 {
            cells[start - 1] = Cell::blank(cells[start - 1].bg);
        }
        if end < cells.len() && cells[end - 1].width == 2 && cells[end].width == 0 {
            cells[end] = Cell::blank(cells[end].bg);
        }
    }

    /// Marca combinante, ZWJ o selector de variación: se pega al último carácter escrito.
    fn attach_mark(&mut self, mark: char) {
        let Cursor { row, col, pending_wrap } = self.cursor;
        let Some(mut target) = (if pending_wrap { Some(col) } else { col.checked_sub(1) }) else {
            return;
        };
        if self.screen[row].cells[target].width == 0 && target > 0 {
            target -= 1;
        }
        let mut marks = self.marks[self.screen[row].cells[target].marks as usize].clone();
        if marks.chars().count() >= MAX_MARKS_PER_CELL {
            return;
        }
        marks.push(mark);
        let id = match self.marks_index.get(&marks) {
            Some(&id) => id,
            None => {
                let Ok(id) = u16::try_from(self.marks.len()) else { return };
                self.marks.push(marks.clone());
                self.marks_index.insert(marks, id);
                id
            }
        };
        self.row_mut(row).cells[target].marks = id;
    }

    // ---- Pantalla ----

    fn row_mut(&mut self, row: usize) -> &mut Row {
        let stamp = self.revision;
        let row = &mut self.screen[row];
        row.stamp = stamp;
        row
    }

    fn fill(&mut self, row: usize, start: usize, end: usize, bg: u32) {
        self.row_mut(row).cells[start..end].fill(Cell::blank(bg));
    }

    fn insert_blanks(&mut self, count: usize) {
        let Cursor { row, col, .. } = self.cursor;
        let n = count.min(self.cols - col);
        let (cols, bg) = (self.cols, self.pen.bg);
        self.row_mut(row).cells.copy_within(col..cols - n, col + n);
        self.fill(row, col, col + n, bg);
    }

    fn erase_display(&mut self, mode: u32) {
        let Cursor { row, col, .. } = self.cursor;
        let (cols, bg) = (self.cols, self.pen.bg);
        let whole_rows = match mode {
            0 => {
                self.fill(row, col, cols, bg);
                row + 1..self.rows
            }
            1 => {
                self.fill(row, 0, col + 1, bg);
                0..row
            }
            2 | 3 => 0..self.rows,
            _ => return,
        };
        for r in whole_rows {
            self.fill(r, 0, cols, bg);
        }
        if mode == 3 && self.primary.is_none() {
            self.clear_history();
        }
        self.cursor.pending_wrap = false;
    }

    fn line_feed(&mut self) {
        self.cursor.pending_wrap = false;
        if self.cursor.row == self.scroll_bottom {
            self.scroll_up(1);
        } else if self.cursor.row < self.rows - 1 {
            self.cursor.row += 1;
        }
    }

    fn reverse_index(&mut self) {
        self.cursor.pending_wrap = false;
        if self.cursor.row == self.scroll_top {
            self.shift_down(self.scroll_top, self.scroll_bottom, 1);
        } else {
            self.cursor.row = self.cursor.row.saturating_sub(1);
        }
    }

    /// Sube la región de desplazamiento; lo que sale va al historial solo si es toda la pantalla.
    fn scroll_up(&mut self, count: usize) {
        let whole_screen = self.scroll_top == 0 && self.scroll_bottom == self.rows - 1;
        if !whole_screen || self.primary.is_some() {
            self.shift_up(self.scroll_top, self.scroll_bottom, count);
            return;
        }
        for _ in 0..count.min(self.rows) {
            if let Some(top) = self.screen.pop_front() {
                let mut recycled = self.push_history(top);
                recycled.cells.fill(Cell::blank(self.pen.bg));
                recycled.stamp = self.revision;
                self.screen.push_back(recycled);
            }
        }
    }

    fn shift_up(&mut self, top: usize, bottom: usize, count: usize) {
        self.rotate(top, bottom, count, true);
    }

    fn shift_down(&mut self, top: usize, bottom: usize, count: usize) {
        self.rotate(top, bottom, count, false);
    }

    fn rotate(&mut self, top: usize, bottom: usize, count: usize, up: bool) {
        let height = bottom - top + 1;
        let n = count.min(height);
        let region = &mut self.screen.make_contiguous()[top..=bottom];
        if up {
            region.rotate_left(n);
        } else {
            region.rotate_right(n);
        }
        let blank = Cell::blank(self.pen.bg);
        for (i, row) in region.iter_mut().enumerate() {
            let is_new = if up { i >= height - n } else { i < n };
            if is_new {
                row.cells.fill(blank);
            }
            row.stamp = self.revision;
        }
    }

    /// Guarda la fila (sin los espacios del final) y la devuelve para reutilizar su memoria.
    fn push_history(&mut self, row: Row) -> Row {
        self.history.push_back(HistoryRow {
            cells: row.cells[..row.visible_len()].into(),
            stamp: row.stamp,
            pushed_at: self.revision,
        });
        while self.history.len() > self.max_history {
            self.history.pop_front();
            self.dropped += 1;
        }
        row
    }

    fn clear_history(&mut self) {
        // Sin reutilizar los índices: así las líneas de la pantalla no cambian de nombre.
        self.dropped += self.history.len() as u64;
        self.history.clear();
    }

    fn reset_scroll_region(&mut self) {
        self.scroll_top = 0;
        self.scroll_bottom = self.rows - 1;
    }

    fn move_to(&mut self, row: usize, col: usize) {
        self.cursor = Cursor { row, col, pending_wrap: false };
    }

    fn move_to_col(&mut self, col: usize) {
        self.move_to(self.cursor.row, col);
    }

    fn tab_forward(&mut self, count: usize) {
        let col = (self.cursor.col / TAB_WIDTH + count.min(self.cols)) * TAB_WIDTH;
        self.move_to_col(col.min(self.cols - 1));
    }

    fn save_cursor(&mut self) {
        self.saved_cursor = SavedCursor {
            cursor: self.cursor,
            pen: self.pen,
            line_drawing: self.line_drawing,
            active_charset: self.active_charset,
        };
    }

    fn restore_cursor(&mut self) {
        let saved = self.saved_cursor;
        self.cursor = saved.cursor;
        self.pen = saved.pen;
        self.line_drawing = saved.line_drawing;
        self.active_charset = saved.active_charset;
    }
}

fn clamp_cursor(cursor: &mut Cursor, cols: usize, rows: usize) {
    cursor.row = cursor.row.min(rows - 1);
    cursor.col = cursor.col.min(cols - 1);
    cursor.pending_wrap = false;
}

fn span(cell: &Cell, text: String, columns: usize, is_cluster: bool) -> Span {
    Span { text, fg: cell.fg, bg: cell.bg, style: cell.style, columns, is_cluster }
}

fn first(params: &[Param]) -> Option<u32> {
    params.first().and_then(|p| p.value)
}

fn parse_params(body: &[u8], out: &mut Vec<Param>) {
    out.clear();
    if body.is_empty() {
        return;
    }
    let mut current = Param { value: None, is_sub: false };
    for &byte in body {
        match byte {
            b'0'..=b'9' => {
                let digit = u32::from(byte - b'0');
                // Con tope: nadie necesita más y evita desbordes al sumar posiciones.
                current.value = Some((current.value.unwrap_or(0) * 10 + digit).min(65_535));
            }
            _ => {
                out.push(current);
                current = Param { value: None, is_sub: byte == b':' };
            }
        }
    }
    out.push(current);
}

/// Color de `38`/`48`: `5;n` o `2;r;g;b`. Con `:` puede haber un campo extra (`2::r:g:b`).
/// Devuelve el color y cuántos parámetros usó.
fn extended_color(params: &[Param], colons: bool) -> Option<(u32, usize)> {
    let value = |i: usize| params.get(i).map(|p| p.value.unwrap_or(0));
    match value(0)? {
        5 => Some((color::indexed(value(1)?), 2)),
        2 => {
            let start = if colons && params.len() >= 5 { 2 } else { 1 };
            let rgb = color::rgb(value(start)?, value(start + 1)?, value(start + 2)?);
            Some((rgb, start + 3))
        }
        _ => None,
    }
}

/// Juego de caracteres DEC para bordes (`ESC ( 0`): lo usan dialog, mc o tmux.
fn line_drawing(ch: char) -> char {
    const GLYPHS: [char; 31] = [
        '◆', '▒', '␉', '␌', '␍', '␊', '°', '±', '␤', '␋', '┘', '┐', '┌', '└', '┼', '⎺', '⎻', '─',
        '⎼', '⎽', '├', '┤', '┴', '┬', '│', '≤', '≥', 'π', '≠', '£', '·',
    ];
    match ch {
        '`'..='~' => GLYPHS[ch as usize - '`' as usize],
        _ => ch,
    }
}
