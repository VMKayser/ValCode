'use strict';
const { createHash } = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const EXTENSIONS = { 'image/svg+xml': 'svg', 'image/png': 'png', 'image/jpeg': 'jpg', 'image/webp': 'webp', 'image/gif': 'gif' };
const written = new Map();

/** El dibujo que va dentro de una dirección `data:`, en un archivo: ValCode solo sabe leer archivos. */
function writeOut({ path: head, query, fragment }) {
  // Un «#fff» sin codificar parte la dirección por ahí.
  const whole = `${head}${query && `?${query}`}${fragment && `#${fragment}`}`;
  const known = written.get(whole);
  if (known) return known;
  const comma = whole.indexOf(',');
  const [mime, ...options] = whole.slice(0, comma).split(';');
  const extension = EXTENSIONS[mime.trim().toLowerCase()];
  if (comma < 0 || !extension) return undefined;
  const bytes = Buffer.from(whole.slice(comma + 1), options.some((option) => option.trim() === 'base64') ? 'base64' : 'utf8');
  const folder = path.join(os.tmpdir(), 'valcode-icons');
  const file = path.join(folder, `${createHash('sha256').update(bytes).digest('hex').slice(0, 32)}.${extension}`);
  try {
    fs.mkdirSync(folder, { recursive: true });
    fs.writeFileSync(file, bytes);
  } catch {
    return undefined;
  }
  written.set(whole, file);
  return file;
}

/** El archivo de un icono, que puede ser una ruta, una `Uri` o un dibujo escrito en ella. */
function iconFile(icon) {
  if (!icon) return undefined;
  if (typeof icon === 'string') return icon;
  return icon.scheme === 'data' ? writeOut(icon) : icon.fsPath;
}

/** El de una pestaña o una fila: uno de los de VS Code, o un archivo para cada clase de tema. */
function shownIcon(icon) {
  if (!icon) return undefined;
  if (icon.id) return { name: icon.id };
  const { light = icon, dark = icon } = icon;
  return { light: iconFile(light), dark: iconFile(dark) };
}

module.exports = { iconFile, shownIcon };
