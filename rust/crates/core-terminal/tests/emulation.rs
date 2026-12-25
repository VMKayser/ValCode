use core_terminal::{char_columns, style, Frame, Line, Terminal, DEFAULT_BG, DEFAULT_FG};

fn term(cols: usize, rows: usize) -> Terminal {
    Terminal::new(cols, rows, 2000)
}

fn fed(cols: usize, rows: usize, text: &str) -> Terminal {
    let mut t = term(cols, rows);
    t.feed(text.as_bytes());
    t
}

fn line_text(line: &Line) -> String {
    line.spans.iter().map(|s| s.text.as_str()).collect()
}

/// Reconstruye la pantalla como lo hace la app: solo con los cambios de cada `Frame`.
#[derive(Default)]
struct Mirror {
    revision: u64,
    first: u64,
    lines: Vec<Line>,
}

impl Mirror {
    fn apply(&mut self, frame: &Frame) {
        if frame.reset {
            self.lines.clear();
            self.first = frame.first_index;
        }
        let gone = (frame.first_index - self.first) as usize;
        self.lines.drain(..gone.min(self.lines.len()));
        self.first = frame.first_index;
        self.lines.truncate(frame.line_count);
        while self.lines.len() < frame.line_count {
            let index = self.first + self.lines.len() as u64;
            self.lines.push(Line { index, spans: Vec::new() });
        }
        for line in &frame.lines {
            self.lines[(line.index - self.first) as usize] = line.clone();
        }
        self.revision = frame.revision;
    }
}

#[test]
fn parses_truecolor_title_and_utf8_split_between_chunks() {
    let mut t = term(40, 6);
    t.feed(b"\x1b]0;~/proyecto\x07\x1b[38;2;255;120;50mHol\x1b[0m ");
    let word = "Programación🦀".as_bytes();
    t.feed(&word[..11]); // parte la "ó"
    t.feed(&word[11..]);
    let frame = t.frame(0);
    assert_eq!(frame.title, "~/proyecto");
    assert_eq!(t.plain_text(), "Hol Programación🦀");
    assert_eq!(frame.lines[0].spans[0].fg, 0xFFFF7832);
}

#[test]
fn clears_and_repositions() {
    let mut t = fed(20, 4, "linea1\r\nlinea2\r\n");
    assert!(t.plain_text().contains("linea1"));
    t.feed(b"\x1b[2J\x1b[Hnuevo");
    assert_eq!(t.plain_text(), "nuevo");
}

#[test]
fn charset_designations_are_not_printed() {
    assert_eq!(fed(40, 6, "\x1b(Bprompt$ \x1b)0ok").plain_text(), "prompt$ ok");
}

#[test]
fn line_drawing_charset_becomes_box_characters() {
    assert_eq!(fed(20, 4, "\x1b(0lqk\x1b(B x \x1b)0\x0ex\x0fx").plain_text(), "┌─┐ x │x");
}

#[test]
fn blank_rows_below_the_cursor_are_not_shown() {
    let frame = fed(80, 28, "user@pad7:~$ ").frame(0);
    assert_eq!((frame.line_count, frame.cursor_index, frame.cursor_col), (1, 0, 13));
}

#[test]
fn shrinking_moves_the_top_to_history_and_keeps_the_prompt() {
    let mut t = term(40, 20);
    for i in 0..13 {
        t.feed(format!("linea-{i}{}", if i < 12 { "\r\n" } else { "" }).as_bytes());
    }
    t.resize(40, 6);
    let frame = t.frame(0);
    assert_eq!((frame.rows, frame.cursor_index), (6, 12));
    let texts: Vec<String> = frame.lines.iter().map(line_text).collect();
    assert_eq!(texts.first().unwrap(), "linea-0");
    assert_eq!(texts.last().unwrap(), "linea-12");
}

#[test]
fn opening_the_keyboard_inside_vim_keeps_the_prompt_for_later() {
    let mut t = term(20, 10);
    for i in 0..9 {
        t.feed(format!("l{i}\r\n").as_bytes());
    }
    t.feed(b"$ vim\x1b[?1049h\x1b[Heditando");
    t.resize(20, 4);
    assert_eq!(t.plain_text(), "editando");
    t.feed(b"\x1b[?1049l");
    assert!(t.plain_text().ends_with("l8\n$ vim"));
    assert_eq!(t.frame(0).cursor_col, 5);
}

#[test]
fn readline_edits_and_pending_wrap() {
    let mut t = fed(10, 4, "0123456789\r\nnext");
    assert_eq!(t.plain_text(), "0123456789\nnext");
    t.feed(b"\x1b[2J\x1b[Habcdef\x1b[1;3H\x1b[2P");
    assert_eq!(t.plain_text(), "abef");
    t.feed(b"\x1b[1;3H\x1b[2@XY");
    assert_eq!(t.plain_text(), "abXYef");
    t.feed(b"\x1b[1;5H\x1b[2X");
    assert_eq!(t.plain_text(), "abXY");
    t.feed(b"\r\nrow2\r\nrow3\x1b[2;1H\x1b[1Lins");
    assert_eq!(t.plain_text(), "abXY\nins\nrow2\nrow3");
    t.feed(b"\x1b[2;1H\x1b[1M");
    assert_eq!(t.plain_text(), "abXY\nrow2\nrow3");
}

#[test]
fn alternate_screen_restores_the_main_one() {
    let mut t = fed(20, 4, "abXY\x1b[?25l");
    assert!(!t.frame(0).cursor_visible);
    t.feed(b"\x1b[?1049h\x1b[Hvim-buffer");
    assert!(t.frame(0).alternate_screen);
    assert_eq!(t.plain_text(), "vim-buffer");
    t.feed(b"\x1b[?1049l\x1b[?25h");
    let frame = t.frame(0);
    assert!(!frame.alternate_screen && frame.cursor_visible);
    assert_eq!((t.plain_text().as_str(), frame.cursor_col), ("abXY", 4));
}

#[test]
fn a_frame_only_carries_the_lines_that_changed() {
    let mut t = term(30, 5);
    for i in 0..20 {
        t.feed(format!("linea-{i}\r\n").as_bytes());
    }
    let first = t.frame(0);
    assert!(first.reset);
    assert_eq!(first.lines.len(), 21);
    t.feed(b"mas");
    let second = t.frame(first.revision);
    assert!(!second.reset);
    assert_eq!(second.lines.iter().map(line_text).collect::<Vec<_>>(), ["mas"]);
    assert!(t.frame(second.revision).lines.is_empty());
    // Una línea nueva desplaza la pantalla, pero las demás no se reenvían.
    t.feed(b"\r\nsale");
    assert_eq!(t.frame(second.revision).lines.len(), 1);
}

#[test]
fn line_indices_survive_the_history_limit() {
    let mut t = Terminal::new(20, 4, 50);
    for i in 0..60 {
        t.feed(format!("l{i}\r\n").as_bytes());
    }
    let find = |f: &Frame| f.lines.iter().find(|l| line_text(l) == "l30").map(|l| l.index);
    let before = find(&t.frame(0));
    assert!(before.is_some());
    for i in 60..70 {
        t.feed(format!("l{i}\r\n").as_bytes());
    }
    let after = t.frame(0);
    assert_eq!(find(&after), before);
    assert_eq!(after.line_count, 54);
    assert!(after.lines.windows(2).all(|w| w[1].index == w[0].index + 1));
}

#[test]
fn scroll_regions_keep_header_and_footer() {
    let mut t = fed(20, 5, "CABECERA\r\nuno\r\ndos\r\ntres\r\nPIE");
    t.feed(b"\x1b[2;4r\x1b[4;1H\n");
    assert_eq!(t.plain_text(), "CABECERA\ndos\ntres\n\nPIE");
    assert_eq!(t.frame(0).line_count, 5); // lo que sale de una región no va al historial

    let mut t = fed(20, 4, "A\r\nB\r\nC\r\nD\x1b[2;3r\x1b[2;1H\x1bM");
    assert_eq!(t.plain_text(), "A\n\nB\nD");
    t.feed(b"\x1bc");
    assert_eq!(t.plain_text(), "");

    let mut t = fed(20, 4, "A\r\nB\r\nC\r\nD\x1b[1;3r\x1b[1;1H\x1b[L");
    assert_eq!(t.plain_text(), "\nA\nB\nD");
    t.feed(b"\x1b[M");
    assert_eq!(t.plain_text(), "A\nB\n\nD");
}

#[test]
fn answers_queries() {
    let mut t = fed(20, 5, "ab\r\ncde\x1b[6n\x1b[c\x1b[>c\x1b[5n");
    assert_eq!(t.take_responses(), b"\x1b[2;4R\x1b[?62;22c\x1b[>1;10;0c\x1b[0n");
    assert!(t.take_responses().is_empty());
    t.feed(b"\x1b]11;?\x07");
    assert_eq!(t.take_responses(), b"\x1b]11;rgb:1818/1818/1818\x1b\\");
}

#[test]
fn tracks_modes() {
    let mut t = fed(20, 5, "\x1b[?1h\x1b[?2004h");
    let frame = t.frame(0);
    assert!(frame.application_cursor_keys && frame.bracketed_paste);
    t.feed(b"\x1b[?1;2004l");
    let frame = t.frame(0);
    assert!(!frame.application_cursor_keys && !frame.bracketed_paste);
}

#[test]
fn wide_characters_take_two_columns_as_one_cluster() {
    let t = fed(20, 3, "a😀b中");
    let frame = t.frame(0);
    assert_eq!((t.plain_text().as_str(), frame.cursor_col), ("a😀b中", 6));
    let spans: Vec<_> =
        frame.lines[0].spans.iter().map(|s| (s.text.as_str(), s.columns, s.is_cluster)).collect();
    assert_eq!(spans, [("a", 1, false), ("😀", 2, true), ("b", 1, false), ("中", 2, true)]);
}

#[test]
fn emoji_arriving_byte_by_byte_and_broken_utf8() {
    let mut t = term(20, 3);
    for byte in "x🦀y".bytes() {
        t.feed(&[byte]);
    }
    assert_eq!((t.plain_text().as_str(), t.frame(0).cursor_col), ("x🦀y", 4));
    let mut t = term(20, 3);
    t.feed(b"a\xF0\x9F");
    t.feed(b"b\xFFc\xC3\x1b[1md");
    assert_eq!(t.plain_text(), "a\u{FFFD}b\u{FFFD}c\u{FFFD}d");
}

#[test]
fn combining_marks_stay_with_their_letter() {
    let t = fed(20, 3, "e\u{301}x\u{2764}\u{FE0F}");
    let frame = t.frame(0);
    assert_eq!((t.plain_text().as_str(), frame.cursor_col), ("e\u{301}x\u{2764}\u{FE0F}", 3));
    let first = &frame.lines[0].spans[0];
    assert_eq!((first.text.as_str(), first.columns, first.is_cluster), ("e\u{301}", 1, true));
}

#[test]
fn wide_character_at_the_edge_wraps_and_halves_are_cleared() {
    let t = fed(10, 4, "abcdefghi中");
    assert_eq!((t.plain_text().as_str(), t.frame(0).cursor_col), ("abcdefghi\n中", 2));
    let mut t = fed(10, 4, "中文\rx");
    assert_eq!(t.plain_text(), "x 文");
    t.feed(b"\r\x1b[3Cy");
    assert_eq!(t.plain_text(), "x  y");
}

#[test]
fn widths_match_wcwidth() {
    for ch in ['a', 'ñ', '│', '✔', '\u{F0001}', '\u{AD}'] {
        assert_eq!(char_columns(ch), 1, "{ch:?}");
    }
    for ch in ['✅', '⚡', '中', '가', '😀', '🦀'] {
        assert_eq!(char_columns(ch), 2, "{ch:?}");
    }
    for ch in ['\u{301}', '\u{200D}', '\u{FE0F}', '\x07', '\u{85}'] {
        assert_eq!(char_columns(ch), 0, "{ch:?}");
    }
}

#[test]
fn repeats_characters_like_ncurses_asks() {
    assert_eq!(fed(20, 4, "[|\x1b[4b]").plain_text(), "[|||||]");
}

#[test]
fn erasing_keeps_the_current_background() {
    let mut t = fed(10, 4, "\x1b[44m\x1b[2J\x1b[H\x1b[Khola\x1b[0m");
    let frame = t.frame(0);
    assert_eq!(frame.line_count, 4);
    let blue = frame.lines[3].spans[0].bg;
    assert_ne!(blue, DEFAULT_BG);
    assert!(frame.lines.iter().all(|l| l.spans.iter().all(|s| s.bg == blue)));
    t.feed(b"\x1b[2J");
    assert_eq!(t.frame(0).line_count, 1);
}

#[test]
fn colors_of_the_theme_travel_by_number_and_the_others_as_they_are() {
    let t = fed(20, 4, "\x1b[31mA\x1b[97mB\x1b[38;5;9mC\x1b[38;5;196;44mD\x1b[0mE");
    let got: Vec<_> = t.frame(0).lines[0].spans.iter().map(|s| (s.text.clone(), s.fg, s.bg)).collect();
    let expected = [("A", 1, DEFAULT_BG), ("B", 15, DEFAULT_BG), ("C", 9, DEFAULT_BG), ("D", 0xFFFF_0000, 4), ("E", DEFAULT_FG, DEFAULT_BG)];
    assert_eq!(got, expected.map(|(text, fg, bg)| (text.to_owned(), fg, bg)));
}

#[test]
fn a_program_is_told_the_colors_in_use() {
    let mut t = Terminal::new(20, 4, 50);
    t.set_theme(0xFF3B_3B3B, 0xFFF8_F8F8);
    t.feed(b"\x1b]10;?\x07\x1b]11;?\x07");
    let answer = String::from_utf8(t.take_responses()).unwrap();
    assert!(answer.contains("]10;rgb:3b3b/3b3b/3b3b") && answer.contains("]11;rgb:f8f8/f8f8/f8f8"), "{answer:?}");
}

#[test]
fn colons_in_graphics_do_not_reset_the_style() {
    let t = fed(20, 4, "\x1b[1;4:3;38:2::1:2:3;58:5:9mA\x1b[4:0;38:5:196mB\x1b[38;5;21;22mC");
    let frame = t.frame(0);
    let got: Vec<_> = frame.lines[0].spans.iter().map(|s| (s.text.as_str(), s.fg, s.style)).collect();
    assert_eq!(
        got,
        [
            ("A", 0xFF010203, style::BOLD | style::UNDERLINE),
            ("B", 0xFFFF0000, style::BOLD),
            ("C", 0xFF0000FF, 0),
        ]
    );
}

#[test]
fn unknown_sequences_are_swallowed() {
    let t = fed(30, 4, "a\x1b[<u\x1b[>4;2m\x1b[?2026h\x1b[2 q\x1bPbasura\x1b\\\x1b_x\x1b\\\x1b]8;;http://x\x1b\\b\x1b[!p");
    assert_eq!(t.plain_text(), "ab");
}

struct Random(u64);

impl Random {
    fn next(&mut self, limit: usize) -> usize {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        (self.0 % limit as u64) as usize
    }
}

fn random_piece(rng: &mut Random) -> Vec<u8> {
    const FINALS: &[u8] = b"ABCDEFGHJKLMPSTXZ@`abdefhlmnrsu";
    match rng.next(12) {
        0..=3 => vec![b'a' + rng.next(26) as u8; 1 + rng.next(30)],
        4 => ["中", "😀", "e\u{301}", "ñ", "🦀🦀", "\u{FE0F}"][rng.next(6)].into(),
        5 => ["\r\n", "\n", "\r", "\t", "\x08", "\x1bM", "\x1b7", "\x1b8", "\x0e", "\x0f"][rng.next(10)].into(),
        6 => ["\x1b[?1049h", "\x1b[?1049l", "\x1b[?47h", "\x1b[?7l", "\x1b[?7h", "\x1b[4h", "\x1b[4l"][rng.next(7)].into(),
        7 => (0..rng.next(6)).map(|_| rng.next(256) as u8).collect(),
        8 => format!("\x1b[{};{}r", rng.next(12), rng.next(14)).into_bytes(),
        9 => format!("\x1b[{};{}H", rng.next(14), rng.next(26)).into_bytes(),
        _ => format!("\x1b[{}{}", rng.next(12), FINALS[rng.next(FINALS.len())] as char).into_bytes(),
    }
}

#[test]
fn incremental_frames_equal_the_full_screen_for_any_output() {
    for seed in 1..=300u64 {
        let mut rng = Random(seed.wrapping_mul(0x9E37_79B9_7F4A_7C15));
        let mut t = Terminal::new(20, 8, 12);
        let mut mirror = Mirror::default();
        for step in 0..200 {
            match rng.next(40) {
                0 => t.resize(10 + rng.next(20), 4 + rng.next(10)),
                1 => t.clear(),
                _ => t.feed(&random_piece(&mut rng)),
            }
            if rng.next(3) == 0 {
                mirror.apply(&t.frame(mirror.revision));
                let mut full = Mirror::default();
                full.apply(&t.frame(0));
                assert_eq!(mirror.first, full.first, "semilla {seed}, paso {step}");
                assert_eq!(mirror.lines, full.lines, "semilla {seed}, paso {step}");
            }
            t.take_responses();
        }
    }
}
