'use strict';
const path = require('node:path');

const known = new Map();

/** Un patrón de VS Code (`src/*.{js,ts}`) como expresión regular sobre una ruta con `/`. */
function toRegExp(pattern) {
  let found = known.get(pattern);
  if (!found) {
    found = new RegExp(`^${translate(pattern)}$`);
    known.set(pattern, found);
  }
  return found;
}

function translate(pattern) {
  let out = '';
  let depth = 0;
  for (let i = 0; i < pattern.length; i++) {
    const char = pattern[i];
    if (char === '*' && pattern[i + 1] === '*') {
      const startsPart = i === 0 || '/{,'.includes(pattern[i - 1]);
      while (pattern[i + 1] === '*') i++;
      if (startsPart && pattern[i + 1] === '/') {
        i++;
        out += '(?:[^/]*/)*';
      } else {
        out += '.*';
      }
    } else if (char === '*') {
      out += '[^/]*';
    } else if (char === '?') {
      out += '[^/]';
    } else if (char === '{') {
      depth++;
      out += '(?:';
    } else if (char === '}' && depth) {
      depth--;
      out += ')';
    } else if (char === ',' && depth) {
      out += '|';
    } else if (char === '[' && pattern.indexOf(']', i + 2) > 0) {
      const end = pattern.indexOf(']', i + 2);
      const inside = pattern.slice(i + 1, end).replace(/\\/g, '\\\\').replace(/^[!^]/, '^');
      out += `[${inside}]`;
      i = end;
    } else {
      out += char.replace(/[\\^$.|+()[\]{}]/g, '\\$&');
    }
  }
  return out + ')'.repeat(depth);
}

/** Si `file`, una ruta completa, entra en un patrón suelto o relativo a una carpeta. */
function matches(pattern, file) {
  if (typeof pattern === 'string') return toRegExp(pattern).test(file);
  const base = pattern.baseUri?.path ?? pattern.base;
  const inside = path.posix.relative(base, file);
  return !inside.startsWith('../') && toRegExp(pattern.pattern).test(inside);
}

module.exports = { toRegExp, matches };
