//! Emulador de terminal VT100/xterm de ValCode.
//!
//! No sabe de procesos, sockets ni Android: recibe los bytes que escribe la shell con
//! [`Terminal::feed`] y entrega lo que hay que dibujar con [`Terminal::frame`], que solo incluye
//! las líneas que cambiaron desde la última vez.

mod color;
mod terminal;
mod width;

pub use color::{DEFAULT_BG, DEFAULT_FG};
pub use terminal::{style, Frame, Line, Span, Terminal};
pub use width::char_columns;
