'use strict';
const { EventEmitter } = require('./events');
const { Position, Range } = require('./types');
const { Uri } = require('./uri');

/** La palabra de siempre, si el lenguaje no dice otra cosa. */
const WORD = /(-?\d*\.\d\w*)|([^`~!@#%^&*()\-=+[{\]}\\|;:'",.<>/?\s]+)/g;
const LINE_END = /\r\n|\r|\n/;

/** Un documento tal como lo ve la extensión. El de verdad está en el núcleo. */
const isHalf = (text, at) => at > 0 && at < text.length && /[\r\ud800-\udbff]/.test(text[at - 1]) && /[\n\udc00-\udfff]/.test(text[at]);

/** Lo único que cambió de un texto a otro, para que la extensión vea lo que se escribió y no el archivo entero. */
function difference(before, after) {
  const shortest = Math.min(before.length, after.length);
  let start = 0;
  while (start < shortest && before.charCodeAt(start) === after.charCodeAt(start)) start++;
  while (isHalf(before, start) || isHalf(after, start)) start--;
  let same = 0;
  while (same < shortest - start && before.charCodeAt(before.length - 1 - same) === after.charCodeAt(after.length - 1 - same)) same++;
  while (same > 0 && (isHalf(before, before.length - same) || isHalf(after, after.length - same))) same--;
  return { start, end: before.length - same, text: after.slice(start, after.length - same) };
}

class Document {
  constructor(uri, languageId, version, text, wordPattern) {
    this.uri = uri;
    this.languageId = languageId;
    this.isClosed = false;
    this.isDirty = false;
    this.wordPattern = wordPattern;
    this.setText(text, version);
    this.api = documentApi(this);
  }

  setText(text, version) {
    this.version = version;
    this.eol = text.includes('\r\n') ? '\r\n' : '\n';
    this.lines = text.split(LINE_END);
    this.text = undefined;
    this.starts = undefined;
  }

  /** Como en `textDocument/didChange`; sin `range` llega el documento entero. Devuelve lo que cambió. */
  change(changes, version) {
    const done = changes.map((sent) => {
      const change = sent.range ? sent : this.narrowed(sent.text);
      const start = change.range ? this.validPosition(change.range.start) : new Position(0, 0);
      const end = change.range ? this.validPosition(change.range.end) : this.end();
      const rangeOffset = this.offsetAt(start);
      const rangeLength = this.offsetAt(end) - rangeOffset;
      const [first, last] = [this.lines[start.line].slice(0, start.character), this.lines[end.line].slice(end.character)];
      const lines = change.text.split(LINE_END);
      lines[0] = first + lines[0];
      lines[lines.length - 1] += last;
      // Con `splice` y miles de argumentos se desborda la pila.
      if (change.range) {
        this.lines = this.lines.slice(0, start.line).concat(lines, this.lines.slice(end.line + 1));
        this.text = undefined;
        this.starts = undefined;
      } else {
        this.setText(change.text, version);
      }
      return { range: new Range(start, end), rangeOffset, rangeLength, text: change.text };
    });
    this.version = version;
    return done.filter(({ rangeLength, text }) => rangeLength || text);
  }

  /** El mismo cambio, contado solo con lo distinto. Si cambian los finales de línea, sí es todo el texto. */
  narrowed(text) {
    const eol = text.includes('\r\n') ? '\r\n' : '\n';
    if (eol !== this.eol) return { text };
    const found = difference(this.getText(), text);
    return { range: { start: this.positionAt(found.start), end: this.positionAt(found.end) }, text: found.text };
  }

  end() {
    const line = this.lines.length - 1;
    return new Position(line, this.lines[line].length);
  }

  getText(where) {
    if (!where) return (this.text ??= this.lines.join(this.eol));
    const { start, end } = this.validRange(where);
    if (start.line === end.line) return this.lines[start.line].slice(start.character, end.character);
    const middle = this.lines.slice(start.line + 1, end.line);
    return [this.lines[start.line].slice(start.character), ...middle, this.lines[end.line].slice(0, end.character)].join(this.eol);
  }

  /** Dónde empieza cada línea. */
  offsets() {
    if (!this.starts) {
      let at = 0;
      this.starts = this.lines.map((line) => {
        const start = at;
        at += line.length + this.eol.length;
        return start;
      });
    }
    return this.starts;
  }

  offsetAt(position) {
    const { line, character } = this.validPosition(position);
    return this.offsets()[line] + character;
  }

  positionAt(offset) {
    const starts = this.offsets();
    const target = Math.max(0, Math.floor(offset));
    let [low, high] = [0, starts.length - 1];
    while (low < high) {
      const middle = Math.ceil((low + high) / 2);
      if (starts[middle] <= target) low = middle;
      else high = middle - 1;
    }
    return new Position(low, Math.min(target - starts[low], this.lines[low].length));
  }

  validPosition({ line, character }) {
    if (line < 0) return new Position(0, 0);
    if (line >= this.lines.length) return this.end();
    return new Position(line, Math.min(Math.max(character, 0), this.lines[line].length));
  }

  validRange({ start, end }) {
    return new Range(this.validPosition(start), this.validPosition(end));
  }

  lineAt(where) {
    const number = typeof where === 'number' ? where : where.line;
    const text = this.lines[number];
    if (text === undefined || !Number.isInteger(number)) throw new Error('Illegal value for `line`');
    const range = new Range(number, 0, number, text.length);
    const firstNonWhitespaceCharacterIndex = /^\s*/.exec(text)[0].length;
    return Object.freeze({
      lineNumber: number,
      text,
      range,
      rangeIncludingLineBreak: number + 1 < this.lines.length ? new Range(number, 0, number + 1, 0) : range,
      firstNonWhitespaceCharacterIndex,
      isEmptyOrWhitespace: firstNonWhitespaceCharacterIndex === text.length,
    });
  }

  wordRangeAt(position, pattern) {
    const { line, character } = this.validPosition(position);
    const source = pattern ?? this.wordPattern?.(this.languageId) ?? WORD;
    const words = new RegExp(source.source, source.flags.includes('g') ? source.flags : `${source.flags}g`);
    for (const match of this.lines[line].matchAll(words)) {
      if (match.index > character) return undefined;
      if (match[0] && match.index + match[0].length >= character) return new Range(line, match.index, line, match.index + match[0].length);
    }
    return undefined;
  }
}

/** Lo que recibe la extensión: siempre el mismo objeto, aunque el texto cambie. */
function documentApi(document) {
  return Object.freeze({
    get uri() {
      return document.uri;
    },
    get fileName() {
      return document.uri.fsPath;
    },
    get isUntitled() {
      return document.uri.scheme === 'untitled';
    },
    get languageId() {
      return document.languageId;
    },
    get version() {
      return document.version;
    },
    get isDirty() {
      return document.isDirty;
    },
    get isClosed() {
      return document.isClosed;
    },
    get eol() {
      return document.eol === '\n' ? 1 : 2;
    },
    get lineCount() {
      return document.lines.length;
    },
    get encoding() {
      return 'utf8';
    },
    save: () => document.save?.() ?? Promise.resolve(false),
    lineAt: (where) => document.lineAt(where),
    offsetAt: (position) => document.offsetAt(position),
    positionAt: (offset) => document.positionAt(offset),
    getText: (range) => document.getText(range),
    getWordRangeAtPosition: (position, pattern) => document.wordRangeAt(position, pattern),
    validateRange: (range) => document.validRange(range),
    validatePosition: (position) => document.validPosition(position),
  });
}

/** Los documentos abiertos, al día con lo que manda el núcleo. */
class Documents {
  constructor(peer) {
    this.peer = peer;
    this.all = new Map();
    this.wordPatterns = new Map();
    this.onDidOpen = new EventEmitter();
    this.onDidChange = new EventEmitter();
    this.onDidSave = new EventEmitter();
    this.onDidClose = new EventEmitter();
    peer.onNotification('textDocument/didOpen', ({ textDocument }) => this.open(textDocument));
    peer.onNotification('textDocument/didChange', ({ textDocument, contentChanges }) => this.change(textDocument, contentChanges));
    peer.onNotification('textDocument/didSave', ({ textDocument }) => this.saved(textDocument));
    peer.onNotification('textDocument/didClose', ({ textDocument }) => this.close(textDocument));
  }

  get(uri) {
    return this.all.get(Uri.parse(String(uri)).toString());
  }

  /** Todos los que hay, como los ve la extensión. */
  list() {
    return [...this.all.values()].map((document) => document.api);
  }

  open({ uri, languageId, version, text }) {
    const parsed = Uri.parse(uri);
    // Lo había abierto una extensión para leerlo: sigue siendo el mismo documento.
    const known = this.get(uri);
    if (known?.languageId === languageId) {
      this.change({ uri, version }, [{ text }]);
      known.isDirty = false;
      return known;
    }
    if (known) this.close({ uri });
    const document = new Document(parsed, languageId, version, text, (language) => this.wordPatterns.get(language));
    document.save = () => this.peer.request('valcode/save', { uri: parsed.toString() });
    this.all.set(parsed.toString(), document);
    this.onDidOpen.fire(document.api);
    return document;
  }

  change({ uri, version }, changes) {
    const document = this.get(uri);
    if (!document) return;
    const contentChanges = document.change(changes, version);
    if (!contentChanges.length) return;
    document.isDirty = true;
    this.onDidChange.fire({ document: document.api, contentChanges, reason: undefined });
  }

  saved({ uri }) {
    const document = this.get(uri);
    if (!document) return;
    document.isDirty = false;
    this.onDidSave.fire(document.api);
  }

  close({ uri }) {
    const document = this.get(uri);
    if (!document) return;
    document.isClosed = true;
    this.all.delete(document.uri.toString());
    this.onDidClose.fire(document.api);
  }
}

module.exports = { Document, Documents };
