'use strict';
const path = require('node:path');

const PARTS = /^(([^:/?#]+?):)?(\/\/([^/?#]*))?([^?#]*)(\?([^#]*))?(#(.*))?/;
/** Lo único que `encodeURIComponent` deja como está y VS Code no. */
const LEFT_OUT = /[!'()*]/g;

const encode = (text, keepSlash) => {
  const encoded = encodeURIComponent(text).replace(LEFT_OUT, (char) => `%${char.charCodeAt(0).toString(16).toUpperCase()}`);
  return keepSlash ? encoded.replace(/%2F/g, '/') : encoded;
};

/** Solo lo que cambiaría el sentido de la dirección al volver a leerla. */
const encodeLittle = (text) => text.replace(/[#?]/g, (char) => (char === '#' ? '%23' : '%3F'));

const decode = (text) => {
  try {
    return decodeURIComponent(text);
  } catch {
    // Un `%` suelto: se descodifica lo que se pueda.
    return text.replace(/(%[0-9a-f]{2})+/gi, (part) => {
      try {
        return decodeURIComponent(part);
      } catch {
        return part;
      }
    });
  }
};

class Uri {
  static parse(value) {
    const found = PARTS.exec(String(value)) ?? [];
    return new Uri(found[2] ?? 'file', decode(found[4] ?? ''), decode(found[5] ?? ''), decode(found[7] ?? ''), decode(found[9] ?? ''));
  }

  static file(file) {
    return new Uri('file', '', file.startsWith('/') ? file : `/${file}`, '', '');
  }

  static from({ scheme, authority = '', path: ofPath = '', query = '', fragment = '' }) {
    return new Uri(scheme, authority, ofPath, query, fragment);
  }

  static joinPath(base, ...segments) {
    if (!base.path) throw new Error('[UriError]: cannot call joinPath on URI without path');
    return base.with({ path: path.posix.join(base.path, ...segments) });
  }

  static isUri(value) {
    return value instanceof Uri || (typeof value?.scheme === 'string' && typeof value.path === 'string' && typeof value.with === 'function');
  }

  /** También con todas las partes en un objeto. No se congela: hay extensiones que heredan de ella y le añaden cosas. */
  constructor(first, ...rest) {
    const [scheme, authority = '', ofPath = '', query = '', fragment = ''] = typeof first === 'object' ? [first.scheme, first.authority, first.path, first.query, first.fragment] : [first, ...rest];
    this.scheme = scheme;
    this.authority = authority;
    this.path = !ofPath && (scheme === 'file' || scheme === 'http' || scheme === 'https') ? '/' : ofPath;
    this.query = query;
    this.fragment = fragment;
  }

  get fsPath() {
    return this.authority && this.scheme === 'file' ? `//${this.authority}${this.path}` : this.path;
  }

  with(change) {
    const { scheme, authority, path: ofPath, query, fragment } = { ...this, ...change };
    return new Uri(scheme, authority ?? '', ofPath ?? '', query ?? '', fragment ?? '');
  }

  toString(skipEncoding = false) {
    const write = skipEncoding ? encodeLittle : encode;
    const authority = this.authority || this.scheme === 'file' ? `//${skipEncoding ? this.authority : encode(this.authority).replace(/%3A/g, ':').replace(/%40/g, '@')}` : '';
    const query = this.query && `?${skipEncoding ? this.query : encode(this.query)}`;
    const fragment = this.fragment && `#${skipEncoding ? this.fragment : encode(this.fragment)}`;
    return `${this.scheme}:${authority}${write(this.path, true)}${query}${fragment}`;
  }

  toJSON() {
    const { scheme, authority, path: ofPath, query, fragment } = this;
    return { $mid: 1, fsPath: this.fsPath, external: this.toString(), scheme, authority, path: ofPath, query, fragment };
  }
}

module.exports = { Uri };
