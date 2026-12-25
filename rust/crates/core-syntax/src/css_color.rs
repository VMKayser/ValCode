//! Los colores escritos como en CSS, que es como los dan las extensiones: `rgba(255, 0, 0, 0.3)`, `#f00`, `gold`.

use crate::theme::parse_vscode_hex_to_argb;

/// En ARGB, o nada si no se entiende.
pub fn parse_css_color(text: &str) -> Option<u32> {
    let text = text.trim().to_ascii_lowercase();
    if text == "transparent" {
        return Some(0);
    }
    if let Some(digits) = text.strip_prefix('#') {
        // De cuatro cifras, cada una vale por dos iguales.
        let long: String = digits.chars().flat_map(|digit| [digit, digit]).collect();
        return parse_vscode_hex_to_argb(&if digits.len() == 4 { format!("#{long}") } else { text }).ok();
    }
    let Some((function, rest)) = text.split_once('(') else {
        let index = NAMES.binary_search_by_key(&text.as_str(), |(name, _)| name).ok()?;
        return Some(0xFF00_0000 | NAMES[index].1);
    };
    let parts: Vec<&str> = rest.strip_suffix(')')?.split([',', ' ', '/']).filter(|part| !part.is_empty()).collect();
    let [a, b, c, ref alpha @ ..] = parts[..] else { return None };
    let alpha = alpha.first().map_or(Some(1.0), |alpha| share(alpha, 1.0))?;
    let [red, green, blue] = match function.trim() {
        "rgb" | "rgba" => [share(a, 255.0)?, share(b, 255.0)?, share(c, 255.0)?],
        "hsl" | "hsla" => from_hsl(a.trim_end_matches("deg").parse().ok()?, share(b, 100.0)?, share(c, 100.0)?),
        _ => return None,
    };
    let byte = |share: f32| (share * 255.0).round() as u32;
    Some(byte(alpha) << 24 | byte(red) << 16 | byte(green) << 8 | byte(blue))
}

/// Qué parte de `whole` es, de 0 a 1. Un tanto por ciento lo es siempre de cien.
fn share(text: &str, whole: f32) -> Option<f32> {
    let (number, whole) = text.strip_suffix('%').map_or((text, whole), |number| (number, 100.0));
    number.parse::<f32>().ok().filter(|number| number.is_finite()).map(|number| (number / whole).clamp(0.0, 1.0))
}

fn from_hsl(hue: f32, saturation: f32, lightness: f32) -> [f32; 3] {
    let reach = saturation * lightness.min(1.0 - lightness);
    [0.0, 8.0, 4.0].map(|offset| {
        let place = (offset + hue / 30.0).rem_euclid(12.0);
        lightness - reach * (place - 3.0).min(9.0 - place).clamp(-1.0, 1.0)
    })
}

#[rustfmt::skip]
const NAMES: [(&str, u32); 148] = [
    ("aliceblue", 0xF0F8FF), ("antiquewhite", 0xFAEBD7), ("aqua", 0x00FFFF), ("aquamarine", 0x7FFFD4),
    ("azure", 0xF0FFFF), ("beige", 0xF5F5DC), ("bisque", 0xFFE4C4), ("black", 0x000000), ("blanchedalmond", 0xFFEBCD),
    ("blue", 0x0000FF), ("blueviolet", 0x8A2BE2), ("brown", 0xA52A2A), ("burlywood", 0xDEB887), ("cadetblue", 0x5F9EA0),
    ("chartreuse", 0x7FFF00), ("chocolate", 0xD2691E), ("coral", 0xFF7F50), ("cornflowerblue", 0x6495ED),
    ("cornsilk", 0xFFF8DC), ("crimson", 0xDC143C), ("cyan", 0x00FFFF), ("darkblue", 0x00008B), ("darkcyan", 0x008B8B),
    ("darkgoldenrod", 0xB8860B), ("darkgray", 0xA9A9A9), ("darkgreen", 0x006400), ("darkgrey", 0xA9A9A9),
    ("darkkhaki", 0xBDB76B), ("darkmagenta", 0x8B008B), ("darkolivegreen", 0x556B2F), ("darkorange", 0xFF8C00),
    ("darkorchid", 0x9932CC), ("darkred", 0x8B0000), ("darksalmon", 0xE9967A), ("darkseagreen", 0x8FBC8F),
    ("darkslateblue", 0x483D8B), ("darkslategray", 0x2F4F4F), ("darkslategrey", 0x2F4F4F), ("darkturquoise", 0x00CED1),
    ("darkviolet", 0x9400D3), ("deeppink", 0xFF1493), ("deepskyblue", 0x00BFFF), ("dimgray", 0x696969),
    ("dimgrey", 0x696969), ("dodgerblue", 0x1E90FF), ("firebrick", 0xB22222), ("floralwhite", 0xFFFAF0),
    ("forestgreen", 0x228B22), ("fuchsia", 0xFF00FF), ("gainsboro", 0xDCDCDC), ("ghostwhite", 0xF8F8FF),
    ("gold", 0xFFD700), ("goldenrod", 0xDAA520), ("gray", 0x808080), ("green", 0x008000), ("greenyellow", 0xADFF2F),
    ("grey", 0x808080), ("honeydew", 0xF0FFF0), ("hotpink", 0xFF69B4), ("indianred", 0xCD5C5C), ("indigo", 0x4B0082),
    ("ivory", 0xFFFFF0), ("khaki", 0xF0E68C), ("lavender", 0xE6E6FA), ("lavenderblush", 0xFFF0F5),
    ("lawngreen", 0x7CFC00), ("lemonchiffon", 0xFFFACD), ("lightblue", 0xADD8E6), ("lightcoral", 0xF08080),
    ("lightcyan", 0xE0FFFF), ("lightgoldenrodyellow", 0xFAFAD2), ("lightgray", 0xD3D3D3), ("lightgreen", 0x90EE90),
    ("lightgrey", 0xD3D3D3), ("lightpink", 0xFFB6C1), ("lightsalmon", 0xFFA07A), ("lightseagreen", 0x20B2AA),
    ("lightskyblue", 0x87CEFA), ("lightslategray", 0x778899), ("lightslategrey", 0x778899), ("lightsteelblue", 0xB0C4DE),
    ("lightyellow", 0xFFFFE0), ("lime", 0x00FF00), ("limegreen", 0x32CD32), ("linen", 0xFAF0E6), ("magenta", 0xFF00FF),
    ("maroon", 0x800000), ("mediumaquamarine", 0x66CDAA), ("mediumblue", 0x0000CD), ("mediumorchid", 0xBA55D3),
    ("mediumpurple", 0x9370DB), ("mediumseagreen", 0x3CB371), ("mediumslateblue", 0x7B68EE),
    ("mediumspringgreen", 0x00FA9A), ("mediumturquoise", 0x48D1CC), ("mediumvioletred", 0xC71585),
    ("midnightblue", 0x191970), ("mintcream", 0xF5FFFA), ("mistyrose", 0xFFE4E1), ("moccasin", 0xFFE4B5),
    ("navajowhite", 0xFFDEAD), ("navy", 0x000080), ("oldlace", 0xFDF5E6), ("olive", 0x808000), ("olivedrab", 0x6B8E23),
    ("orange", 0xFFA500), ("orangered", 0xFF4500), ("orchid", 0xDA70D6), ("palegoldenrod", 0xEEE8AA),
    ("palegreen", 0x98FB98), ("paleturquoise", 0xAFEEEE), ("palevioletred", 0xDB7093), ("papayawhip", 0xFFEFD5),
    ("peachpuff", 0xFFDAB9), ("peru", 0xCD853F), ("pink", 0xFFC0CB), ("plum", 0xDDA0DD), ("powderblue", 0xB0E0E6),
    ("purple", 0x800080), ("rebeccapurple", 0x663399), ("red", 0xFF0000), ("rosybrown", 0xBC8F8F),
    ("royalblue", 0x4169E1), ("saddlebrown", 0x8B4513), ("salmon", 0xFA8072), ("sandybrown", 0xF4A460),
    ("seagreen", 0x2E8B57), ("seashell", 0xFFF5EE), ("sienna", 0xA0522D), ("silver", 0xC0C0C0), ("skyblue", 0x87CEEB),
    ("slateblue", 0x6A5ACD), ("slategray", 0x708090), ("slategrey", 0x708090), ("snow", 0xFFFAFA),
    ("springgreen", 0x00FF7F), ("steelblue", 0x4682B4), ("tan", 0xD2B48C), ("teal", 0x008080), ("thistle", 0xD8BFD8),
    ("tomato", 0xFF6347), ("turquoise", 0x40E0D0), ("violet", 0xEE82EE), ("wheat", 0xF5DEB3), ("white", 0xFFFFFF),
    ("whitesmoke", 0xF5F5F5), ("yellow", 0xFFFF00), ("yellowgreen", 0x9ACD32),
];

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn css_colors_are_understood() {
        let known = [
            ("#f00", 0xFFFF_0000),
            ("#F008", 0x88FF_0000),
            ("#ff8000", 0xFFFF_8000),
            ("#ff800040", 0x40FF_8000),
            (" Gold ", 0xFFFF_D700),
            ("transparent", 0),
            ("rgb(255, 128, 0)", 0xFFFF_8000),
            ("rgba(255,255,64,0.07)", 0x12FF_FF40),
            ("rgb(100% 0% 0% / 50%)", 0x80FF_0000),
            ("hsl(120, 100%, 50%)", 0xFF00_FF00),
            ("hsla(240deg 100% 25% / 0.5)", 0x8000_0080),
            ("hsl(0, 0%, 50%)", 0xFF80_8080),
        ];
        for (text, argb) in known {
            assert_eq!(parse_css_color(text), Some(argb), "{text}");
        }
        for text in ["", "rojo", "#12", "rgb(1, 2)", "rgb(a, b, c)", "var(--x)", "rgb(1, 2, 3", "#ñññ"] {
            assert_eq!(parse_css_color(text), None, "{text}");
        }
        assert!(NAMES.is_sorted_by_key(|(name, _)| *name));
    }
}
