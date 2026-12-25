'use strict';
// Entre los objetos de la API de VS Code y los mensajes de un servidor de lenguaje.
const types = require('./types');
const { Uri } = require('./uri');

const { Position, Range, Location } = types;

const list = (value) => (Array.isArray(value) ? value : value ? [value] : []);

const to = {
  position: ({ line, character }) => ({ line, character }),
  range: ({ start, end }) => ({ start: to.position(start), end: to.position(end) }),
  edit: ({ range, newText }) => ({ range: to.range(range), newText }),

  colorIn: ({ range, color: { red, green, blue, alpha } }) => ({ range: to.range(range), color: { red, green, blue, alpha } }),

  colorForm: ({ label, textEdit, additionalTextEdits = [] }) => ({
    label,
    textEdit: textEdit && to.edit(textEdit),
    additionalTextEdits: additionalTextEdits.map(to.edit),
  }),

  inlayHint: ({ position, label, kind, paddingLeft, paddingRight }) => ({
    position: to.position(position),
    label: typeof label === 'string' ? label : label.map(({ value }) => ({ value })),
    ...(kind && { kind }),
    paddingLeft: Boolean(paddingLeft),
    paddingRight: Boolean(paddingRight),
  }),

  /** También `Uri` sueltas y los `LocationLink`. */
  location(value) {
    if (value.targetUri) {
      return { uri: value.targetUri.toString(), range: to.range(value.targetSelectionRange ?? value.targetRange) };
    }
    return { uri: value.uri.toString(), range: to.range(value.range) };
  },

  /** Una `MarkedString`: texto, `{ language, value }` o un `MarkdownString`. */
  markdown(value) {
    if (value === undefined || value === null) return undefined;
    if (typeof value === 'string') return value;
    return value.language ? `\`\`\`${value.language}\n${value.value}\n\`\`\`` : value.value;
  },

  documentation(value) {
    if (value === undefined || value === null) return undefined;
    return typeof value === 'string' ? value : { kind: 'markdown', value: value.value };
  },

  diagnostic(value) {
    const code = value.code?.value ?? value.code;
    return {
      range: to.range(value.range),
      message: value.message,
      severity: (value.severity ?? 0) + 1,
      ...(value.source && { source: value.source }),
      ...(code !== undefined && code !== null && { code }),
      ...(value.code?.target && { codeDescription: { href: value.code.target.toString() } }),
      ...(value.tags && { tags: value.tags }),
      ...(value.relatedInformation && {
        relatedInformation: value.relatedInformation.map(({ location, message }) => ({ location: to.location(location), message })),
      }),
    };
  },

  workspaceEdit(edit) {
    const documentChanges = edit.changes.map((change) => {
      if (change.create) return { kind: 'create', uri: change.create.toString(), options: change.options };
      if (change.delete) return { kind: 'delete', uri: change.delete.toString(), options: change.options };
      if (change.rename) return { kind: 'rename', oldUri: change.rename.toString(), newUri: change.to.toString(), options: change.options };
      return {
        textDocument: { uri: change.uri.toString(), version: null },
        // Los huecos de un snippet dentro de un cambio se quedan en su texto.
        edits: change.edits.filter((each) => each.range).map((each) => (each.snippet ? { range: to.range(each.range), newText: plainSnippet(each.snippet.value) } : to.edit(each))),
      };
    });
    return { documentChanges };
  },

  symbol(value) {
    if (value.location) return { name: value.name, kind: value.kind + 1, containerName: value.containerName, location: to.location(value.location) };
    return {
      name: value.name,
      detail: value.detail,
      kind: value.kind + 1,
      ...(value.tags && { tags: value.tags }),
      range: to.range(value.range),
      selectionRange: to.range(value.selectionRange),
      children: (value.children ?? []).map(to.symbol),
    };
  },

  signatureHelp(value) {
    return {
      activeSignature: value.activeSignature,
      activeParameter: value.activeParameter,
      signatures: value.signatures.map((signature) => ({
        label: signature.label,
        documentation: to.documentation(signature.documentation),
        ...(signature.activeParameter !== undefined && { activeParameter: signature.activeParameter }),
        parameters: (signature.parameters ?? []).map(({ label, documentation }) => ({ label, documentation: to.documentation(documentation) })),
      })),
    };
  },
};

/** `${1:nombre}` pasa a `nombre`, y `$1`, a nada. */
function plainSnippet(body) {
  return body
    .replace(/\$\{\d+\|((?:\\.|[^,|\\])*)[^}]*\|\}/g, '$1')
    .replace(/\$\{\w+:((?:\\.|[^}\\])*)\}/g, '$1')
    .replace(/\$\{?\w+\}?/g, '')
    .replace(/\\([$}\\,|])/g, '$1');
}

const from = {
  position: ({ line, character }) => new Position(line, character),
  range: ({ start, end }) => new Range(from.position(start), from.position(end)),
  edit: ({ range, newText }) => new types.TextEdit(from.range(range), newText),
  location: ({ uri, range }) => new Location(Uri.parse(uri), from.range(range)),

  diagnostic(value) {
    const diagnostic = new types.Diagnostic(from.range(value.range), value.message, (value.severity ?? 1) - 1);
    if (value.source !== undefined) diagnostic.source = value.source;
    if (value.code !== undefined) diagnostic.code = value.code;
    if (value.tags) diagnostic.tags = value.tags;
    return diagnostic;
  },
};

module.exports = { to, from, list, plainSnippet };
