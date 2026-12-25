//! Colores de la terminal. Los que decide el tema viajan con su número y sin opacidad, así lo ya
//! escrito cambia con él; los que pide un programa, en ARGB.

/// Tras los 16 básicos, que van del 0 al 15.
pub const DEFAULT_FG: u32 = 16;
pub const DEFAULT_BG: u32 = 17;

pub fn rgb(r: u32, g: u32, b: u32) -> u32 {
    0xFF00_0000 | (r.min(255) << 16) | (g.min(255) << 8) | b.min(255)
}

/// Color de la paleta de 256: 16 básicos, cubo de 6×6×6 y 24 grises.
pub fn indexed(index: u32) -> u32 {
    let level = |step: u32| if step == 0 { 0 } else { 55 + step * 40 };
    match index.min(255) {
        n @ 0..=15 => n,
        n @ 16..=231 => {
            let v = n - 16;
            rgb(level(v / 36), level(v / 6 % 6), level(v % 6))
        }
        n => {
            let gray = 8 + (n - 232) * 10;
            rgb(gray, gray, gray)
        }
    }
}
