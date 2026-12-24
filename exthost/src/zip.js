'use strict';
const fs = require('node:fs/promises');
const path = require('node:path');
const zlib = require('node:zlib');
const { promisify } = require('node:util');

const inflate = promisify(zlib.inflateRaw);
const END = 0x06054b50;
const ENTRY = 0x02014b50;
const MAX_BYTES = 400 * 1024 * 1024;

/** Las entradas de un `.vsix`, que es un `.zip`. */
function entriesOf(bytes) {
  let end = bytes.length - 22;
  while (end >= 0 && bytes.readUInt32LE(end) !== END) end--;
  if (end < 0) throw new Error('Not a .vsix file');
  const entries = [];
  let at = bytes.readUInt32LE(end + 16);
  for (let left = bytes.readUInt16LE(end + 10); left > 0; left--) {
    if (bytes.readUInt32LE(at) !== ENTRY) throw new Error('Damaged .vsix file');
    const [nameLength, extraLength, commentLength] = [28, 30, 32].map((offset) => bytes.readUInt16LE(at + offset));
    entries.push({
      name: bytes.toString('utf8', at + 46, at + 46 + nameLength),
      method: bytes.readUInt16LE(at + 10),
      packed: bytes.readUInt32LE(at + 20),
      size: bytes.readUInt32LE(at + 24),
      mode: bytes.readUInt32LE(at + 38) >>> 16,
      offset: bytes.readUInt32LE(at + 42),
    });
    at += 46 + nameLength + extraLength + commentLength;
  }
  return entries;
}

/** Saca de un `.vsix` la carpeta de la extensión. Nada sale de `target`, y no quedan enlaces. */
async function unpack(bytes, target) {
  const entries = entriesOf(bytes).filter(({ name }) => name.startsWith('extension/') && !name.endsWith('/'));
  if (entries.reduce((all, { size }) => all + size, 0) > MAX_BYTES) throw new Error('The extension is too large');
  let left = MAX_BYTES;
  for (const { name, method, packed, mode, offset } of entries) {
    const file = path.resolve(target, name.slice('extension/'.length));
    const isLink = (mode & 0o170000) === 0o120000;
    if (!file.startsWith(`${path.resolve(target)}${path.sep}`) || name.includes('\\') || isLink) throw new Error(`Unsafe path in the .vsix: ${name}`);
    const start = offset + 30 + bytes.readUInt16LE(offset + 26) + bytes.readUInt16LE(offset + 28);
    const raw = bytes.subarray(start, start + packed);
    if (method !== 0 && method !== 8) throw new Error(`Unknown compression in the .vsix: ${name}`);
    const content = method === 8 ? await inflate(raw, { maxOutputLength: left }) : raw;
    left -= content.length;
    await fs.mkdir(path.dirname(file), { recursive: true });
    await fs.writeFile(file, content, { mode: mode & 0o111 ? 0o755 : 0o644 });
  }
}

module.exports = { unpack };
