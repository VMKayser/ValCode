//! Paleta de la terminal en ARGB. La interfaz cambia los dos valores por defecto por los del tema.

pub const DEFAULT_FG: u32 = 0xFFCC_CCCC;
pub const DEFAULT_BG: u32 = 0xFF18_1818;

const ANSI: [u32; 16] = [
    0xFF00_0000, 0xFFCD_3131, 0xFF0D_BC79, 0xFFE5_E510, 0xFF24_72C8, 0xFFBC_3FBC, 0xFF11_A8CD,
    0xFFE5_E5E5, 0xFF66_6666, 0xFFF1_4C4C, 0xFF23_D18B, 0xFFF5_F543, 0xFF3B_8EEA, 0xFFD6_70D6,
    0xFF29_B8DB, 0xFFFF_FFFF,
];

pub fn rgb(r: u32, g: u32, b: u32) -> u32 {
    0xFF00_0000 | (r.min(255) << 16) | (g.min(255) << 8) | b.min(255)
}

/// Color de la paleta de 256: 16 básicos, cubo de 6×6×6 y 24 grises.
pub fn indexed(index: u32) -> u32 {
    let level = |step: u32| if step == 0 { 0 } else { 55 + step * 40 };
    match index.min(255) {
        n @ 0..=15 => ANSI[n as usize],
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
