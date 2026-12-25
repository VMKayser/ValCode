'use strict';
const { Uri } = require('./uri');

class Position {
  constructor(line, character) {
    if (!(line >= 0) || !(character >= 0)) throw new Error('illegal argument: a position cannot be negative');
    this.line = line;
    this.character = character;
  }

  compareTo(other) {
    return Math.sign(this.line - other.line) || Math.sign(this.character - other.character);
  }

  isBefore(other) {
    return this.compareTo(other) < 0;
  }

  isBeforeOrEqual(other) {
    return this.compareTo(other) <= 0;
  }

  isAfter(other) {
    return this.compareTo(other) > 0;
  }

  isAfterOrEqual(other) {
    return this.compareTo(other) >= 0;
  }

  isEqual(other) {
    return this.compareTo(other) === 0;
  }

  translate(change = 0, characterDelta = 0) {
    const delta = typeof change === 'object' ? change : { lineDelta: change, characterDelta };
    return new Position(this.line + (delta.lineDelta ?? 0), this.character + (delta.characterDelta ?? 0));
  }

  with(change = this.line, character = this.character) {
    const next = typeof change === 'object' ? change : { line: change, character };
    return new Position(next.line ?? this.line, next.character ?? this.character);
  }
}

const min = (a, b) => (a.compareTo(b) <= 0 ? a : b);
const max = (a, b) => (a.compareTo(b) >= 0 ? a : b);
const position = (value) => (value instanceof Position ? value : new Position(value.line, value.character));

class Range {
  constructor(...args) {
    const [a, b] = args.length === 4 ? [new Position(args[0], args[1]), new Position(args[2], args[3])] : args.map(position);
    this.start = min(a, b);
    this.end = max(a, b);
  }

  get isEmpty() {
    return this.start.isEqual(this.end);
  }

  get isSingleLine() {
    return this.start.line === this.end.line;
  }

  contains(what) {
    const { start, end } = what.start ? what : { start: what, end: what };
    return this.start.compareTo(start) <= 0 && this.end.compareTo(end) >= 0;
  }

  isEqual(other) {
    return this.start.isEqual(other.start) && this.end.isEqual(other.end);
  }

  intersection(other) {
    const start = max(this.start, position(other.start));
    const end = min(this.end, position(other.end));
    return start.isAfter(end) ? undefined : new Range(start, end);
  }

  union(other) {
    return new Range(min(this.start, position(other.start)), max(this.end, position(other.end)));
  }

  with(change = this.start, end = this.end) {
    const next = change instanceof Position || typeof change.line === 'number' ? { start: change, end } : change;
    return new Range(next.start ?? this.start, next.end ?? this.end);
  }
}

class Selection extends Range {
  constructor(...args) {
    super(...args);
    [this.anchor, this.active] = args.length === 4 ? [new Position(args[0], args[1]), new Position(args[2], args[3])] : args.map(position);
  }

  get isReversed() {
    return this.anchor.isAfter(this.active);
  }
}

const range = (value) => (value instanceof Range ? value : new Range(value.start, value.end));

class TextEdit {
  static replace(where, newText) {
    return new TextEdit(where, newText);
  }

  static insert(at, newText) {
    return new TextEdit(new Range(at, at), newText);
  }

  static delete(where) {
    return new TextEdit(where, '');
  }

  static setEndOfLine(eol) {
    const edit = new TextEdit(new Range(0, 0, 0, 0), '');
    edit.newEol = eol;
    return edit;
  }

  constructor(where, newText) {
    this.range = range(where);
    this.newText = newText ?? '';
  }
}

class SnippetTextEdit {
  static replace(where, snippet) {
    return new SnippetTextEdit(where, snippet);
  }

  static insert(at, snippet) {
    return new SnippetTextEdit(new Range(at, at), snippet);
  }

  constructor(where, snippet) {
    this.range = range(where);
    this.snippet = snippet;
  }
}

class WorkspaceEdit {
  constructor() {
    this.changes = [];
  }

  /** Por archivo y en el orden en que se pidieron. */
  text(uri) {
    const key = uri.toString();
    let found = this.changes.find((change) => change.edits && change.uri.toString() === key);
    if (!found) this.changes.push((found = { uri, edits: [] }));
    return found.edits;
  }

  get size() {
    return this.changes.length;
  }

  replace(uri, where, newText) {
    this.text(uri).push(TextEdit.replace(where, newText));
  }

  insert(uri, at, newText) {
    this.text(uri).push(TextEdit.insert(at, newText));
  }

  delete(uri, where) {
    this.text(uri).push(TextEdit.delete(where));
  }

  has(uri) {
    return this.changes.some((change) => change.edits && change.uri.toString() === uri.toString());
  }

  set(uri, edits) {
    this.changes = this.changes.filter((change) => !change.edits || change.uri.toString() !== uri.toString());
    // Cada cambio puede venir con lo que se le cuenta a la persona, `[cambio, detalles]`.
    for (const edit of edits ?? []) this.text(uri).push(Array.isArray(edit) ? edit[0] : edit);
  }

  get(uri) {
    return [...(this.changes.find((change) => change.edits && change.uri.toString() === uri.toString())?.edits ?? [])];
  }

  entries() {
    return this.changes.filter((change) => change.edits).map((change) => [change.uri, [...change.edits]]);
  }

  createFile(uri, options = {}) {
    this.changes.push({ create: uri, options });
  }

  deleteFile(uri, options = {}) {
    this.changes.push({ delete: uri, options });
  }

  renameFile(from, to, options = {}) {
    this.changes.push({ rename: from, to, options });
  }
}

class SnippetString {
  static isSnippetString(value) {
    return value instanceof SnippetString || typeof value?.appendPlaceholder === 'function';
  }

  constructor(value = '') {
    this.value = value;
    this.tabstop = 1;
  }

  appendText(text) {
    this.value += text.replace(/[$}\\]/g, '\\$&');
    return this;
  }

  appendTabstop(number = this.tabstop++) {
    this.value += `$${number}`;
    return this;
  }

  appendPlaceholder(value, number = this.tabstop++) {
    let inner = value;
    if (typeof value === 'function') {
      const nested = new SnippetString();
      nested.tabstop = this.tabstop;
      value(nested);
      this.tabstop = nested.tabstop;
      inner = nested.value;
    } else {
      inner = value.replace(/[$}\\]/g, '\\$&');
    }
    this.value += `\${${number}:${inner}}`;
    return this;
  }

  appendChoice(values, number = this.tabstop++) {
    this.value += `\${${number}|${values.map((value) => value.replace(/[|\\,]/g, '\\$&')).join(',')}|}`;
    return this;
  }

  appendVariable(name, defaultValue) {
    let inner = defaultValue;
    if (typeof defaultValue === 'function') {
      const nested = new SnippetString();
      nested.tabstop = this.tabstop;
      defaultValue(nested);
      this.tabstop = nested.tabstop;
      inner = nested.value;
    }
    this.value += inner ? `\${${name}:${inner}}` : `\${${name}}`;
    return this;
  }
}

class MarkdownString {
  static isMarkdownString(value) {
    return typeof value?.value === 'string' && typeof value.appendMarkdown === 'function';
  }

  constructor(value = '', supportThemeIcons = false) {
    this.value = value;
    this.supportThemeIcons = supportThemeIcons;
  }

  appendText(text) {
    this.value += text.replace(/[\\`*_{}[\]()#+\-!~]/g, '\\$&').replace(/\n/g, '\n\n');
    return this;
  }

  appendMarkdown(text) {
    this.value += text;
    return this;
  }

  appendCodeblock(code, language = '') {
    this.value += `\n\`\`\`${language}\n${code}\n\`\`\`\n`;
    return this;
  }
}

class Location {
  constructor(uri, where) {
    this.uri = uri;
    this.range = where.start ? range(where) : new Range(where, where);
  }
}

class Diagnostic {
  constructor(where, message, severity = 0) {
    this.range = range(where);
    this.message = message;
    this.severity = severity;
  }
}

class CodeActionKind {
  constructor(value) {
    this.value = value;
  }

  append(part) {
    return new CodeActionKind(this.value ? `${this.value}.${part}` : part);
  }

  contains(other) {
    return !this.value || other.value === this.value || other.value.startsWith(`${this.value}.`);
  }

  intersects(other) {
    return this.contains(other) || other.contains(this);
  }
}
CodeActionKind.Empty = new CodeActionKind('');
for (const [name, value] of Object.entries({
  QuickFix: 'quickfix',
  Refactor: 'refactor',
  RefactorExtract: 'refactor.extract',
  RefactorInline: 'refactor.inline',
  RefactorMove: 'refactor.move',
  RefactorRewrite: 'refactor.rewrite',
  Source: 'source',
  SourceOrganizeImports: 'source.organizeImports',
  SourceFixAll: 'source.fixAll',
  Notebook: 'notebook',
})) {
  CodeActionKind[name] = new CodeActionKind(value);
}

class CodeAction {
  constructor(title, kind) {
    this.title = title;
    this.kind = kind;
  }
}

class CompletionItem {
  constructor(label, kind) {
    this.label = label;
    this.kind = kind;
  }
}

class CompletionList {
  constructor(items = [], isIncomplete = false) {
    this.items = items;
    this.isIncomplete = isIncomplete;
  }
}

class Hover {
  constructor(contents, where) {
    this.contents = (Array.isArray(contents) ? contents : [contents]).filter(Boolean);
    this.range = where;
  }
}

class ThemeColor {
  constructor(id) {
    this.id = id;
  }
}

class ThemeIcon {
  constructor(id, color) {
    this.id = id;
    this.color = color;
  }
}
ThemeIcon.File = new ThemeIcon('file');
ThemeIcon.Folder = new ThemeIcon('folder');

class RelativePattern {
  constructor(base, pattern) {
    this.baseUri = typeof base === 'string' ? Uri.file(base) : (base.uri ?? base);
    this.base = this.baseUri.fsPath;
    this.pattern = pattern;
  }
}

class FileSystemError extends Error {
  static make(code, what) {
    const error = new FileSystemError(what);
    error.code = code;
    error.name = `${code} (FileSystemError)`;
    return error;
  }

  constructor(what) {
    super(Uri.isUri(what) ? what.toString() : what);
    this.code = 'Unknown';
    this.name = 'FileSystemError';
  }
}
for (const code of ['FileNotFound', 'FileExists', 'FileNotADirectory', 'FileIsADirectory', 'NoPermissions', 'Unavailable']) {
  FileSystemError[code] = (what) => FileSystemError.make(code, what);
}

class CancellationError extends Error {
  constructor() {
    super('Canceled');
    this.name = 'Canceled';
  }
}

/** Una clase que solo guarda lo que recibe, con esos nombres. */
const record = (name, ...fields) =>
  ({
    [name]: class {
      constructor(...values) {
        fields.forEach((field, index) => {
          if (values[index] !== undefined) this[field] = values[index];
        });
      }
    },
  })[name];

class SymbolInformation {
  constructor(name, kind, containerName, where, uri) {
    this.name = name;
    this.kind = kind;
    this.containerName = containerName ?? '';
    // También se construye como (nombre, clase, dónde, archivo, contenedor), que es como era antes.
    this.location = containerName instanceof Range ? new Location(where, containerName) : where instanceof Location ? where : new Location(uri, where);
    if (containerName instanceof Range) this.containerName = uri ?? '';
  }
}

class DocumentSymbol {
  constructor(name, detail, kind, where, selectionRange) {
    this.name = name;
    this.detail = detail;
    this.kind = kind;
    this.range = where;
    this.selectionRange = selectionRange;
    this.children = [];
  }
}

class SignatureHelp {
  constructor() {
    this.signatures = [];
    this.activeSignature = 0;
    this.activeParameter = 0;
  }
}

class SignatureInformation {
  constructor(label, documentation) {
    this.label = label;
    this.documentation = documentation;
    this.parameters = [];
  }
}

class CodeLens {
  constructor(where, command) {
    this.range = where;
    this.command = command;
  }

  get isResolved() {
    return Boolean(this.command);
  }
}

class TreeItem {
  constructor(labelOrUri, collapsibleState = 0) {
    if (Uri.isUri(labelOrUri)) this.resourceUri = labelOrUri;
    else this.label = labelOrUri;
    this.collapsibleState = collapsibleState;
  }
}

class DataTransfer {
  constructor() {
    this.items = new Map();
  }

  get(mime) {
    return this.items.get(mime.toLowerCase());
  }

  set(mime, item) {
    this.items.set(mime.toLowerCase(), item);
  }

  forEach(callback, thisArg) {
    this.items.forEach((item, mime) => callback.call(thisArg, item, mime, this));
  }

  *[Symbol.iterator]() {
    yield* this.items;
  }
}

class SemanticTokensLegend {
  constructor(tokenTypes, tokenModifiers = []) {
    this.tokenTypes = tokenTypes;
    this.tokenModifiers = tokenModifiers;
  }
}

class SemanticTokensBuilder {
  constructor(legend) {
    this.legend = legend;
    this.tokens = [];
  }

  push(...args) {
    if (args[0] instanceof Range) {
      const [where, type, modifiers = []] = args;
      const bits = modifiers.reduce((all, modifier) => all | (1 << this.legend.tokenModifiers.indexOf(modifier)), 0);
      this.tokens.push([where.start.line, where.start.character, where.end.character - where.start.character, this.legend.tokenTypes.indexOf(type), bits]);
    } else {
      const [line, character, length, type, bits = 0] = args;
      this.tokens.push([line, character, length, type, bits]);
    }
  }

  build(resultId) {
    const data = [];
    let [line, character] = [0, 0];
    for (const token of this.tokens.sort((a, b) => a[0] - b[0] || a[1] - b[1])) {
      data.push(token[0] - line, token[0] === line ? token[1] - character : token[1], token[2], token[3], token[4]);
      [line, character] = token;
    }
    return { resultId, data: new Uint32Array(data) };
  }
}

/** Un grupo de tareas o una clase de pegado: un nombre con unos cuantos ya hechos. */
const withMade = (type, made) => Object.assign(type, Object.fromEntries(Object.entries(made).map(([name, args]) => [name, new type(...args)])));

/** De lo que la interfaz todavía no enseña. Existen porque sin ellas una extensión ni siquiera arranca. */
const UNSHOWN = {
  SemanticTokensEdit: record('SemanticTokensEdit', 'start', 'deleteCount', 'data'),
  SemanticTokensEdits: record('SemanticTokensEdits', 'edits', 'resultId'),
  CallHierarchyIncomingCall: record('CallHierarchyIncomingCall', 'from', 'fromRanges'),
  CallHierarchyOutgoingCall: record('CallHierarchyOutgoingCall', 'to', 'fromRanges'),
  DocumentDropOrPasteEditKind: withMade(
    class DocumentDropOrPasteEditKind extends CodeActionKind {},
    { Empty: [''], Text: ['text'], TextUpdateImports: ['text.updateImports'] },
  ),
  TaskGroup: withMade(record('TaskGroup', 'id', 'label'), { Clean: ['clean', 'Clean'], Build: ['build', 'Build'], Rebuild: ['rebuild', 'Rebuild'], Test: ['test', 'Test'] }),
  QuickInputButtons: { Back: { iconPath: new ThemeIcon('arrow-left') } },
  TimelineItem: record('TimelineItem', 'label', 'timestamp'),
  NotebookRange: record('NotebookRange', 'start', 'end'),
  NotebookCellData: record('NotebookCellData', 'kind', 'value', 'languageId'),
  NotebookData: record('NotebookData', 'cells'),
  NotebookEdit: record('NotebookEdit', 'range', 'newCells'),
  NotebookCellOutput: record('NotebookCellOutput', 'items', 'metadata'),
  NotebookCellOutputItem: record('NotebookCellOutputItem', 'data', 'mime'),
  NotebookCellStatusBarItem: record('NotebookCellStatusBarItem', 'text', 'alignment'),
  DebugThread: record('DebugThread', 'session', 'threadId'),
  DebugStackFrame: record('DebugStackFrame', 'session', 'threadId', 'frameId'),
  TestMessageStackFrame: record('TestMessageStackFrame', 'label', 'uri', 'position'),
  TestCoverageCount: record('TestCoverageCount', 'covered', 'total'),
  FileCoverage: record('FileCoverage', 'uri', 'statementCoverage', 'branchCoverage', 'declarationCoverage', 'includesTests'),
  StatementCoverage: record('StatementCoverage', 'executed', 'location', 'branches'),
  BranchCoverage: record('BranchCoverage', 'executed', 'location', 'label'),
  DeclarationCoverage: record('DeclarationCoverage', 'name', 'executed', 'location'),
  ChatRequestTurn: record('ChatRequestTurn', 'prompt', 'command', 'references', 'participant', 'toolReferences'),
  ChatResponseTurn: record('ChatResponseTurn', 'response', 'result', 'participant'),
  ChatResponseMarkdownPart: record('ChatResponseMarkdownPart', 'value'),
  ChatResponseFileTreePart: record('ChatResponseFileTreePart', 'value', 'baseUri'),
  ChatResponseAnchorPart: record('ChatResponseAnchorPart', 'value', 'title'),
  ChatResponseProgressPart: record('ChatResponseProgressPart', 'value'),
  ChatResponseReferencePart: record('ChatResponseReferencePart', 'value', 'iconPath'),
  ChatResponseCommandButtonPart: record('ChatResponseCommandButtonPart', 'value'),
  LanguageModelChatMessage: record('LanguageModelChatMessage', 'role', 'content', 'name'),
  LanguageModelError: class LanguageModelError extends Error {},
  LanguageModelToolCallPart: record('LanguageModelToolCallPart', 'callId', 'name', 'input'),
  LanguageModelToolResultPart: record('LanguageModelToolResultPart', 'callId', 'content'),
  LanguageModelToolResult: record('LanguageModelToolResult', 'content'),
  LanguageModelTextPart: record('LanguageModelTextPart', 'value'),
  LanguageModelPromptTsxPart: record('LanguageModelPromptTsxPart', 'value'),
  LanguageModelDataPart: record('LanguageModelDataPart', 'data', 'mimeType'),
  McpStdioServerDefinition: record('McpStdioServerDefinition', 'label', 'command', 'args', 'env', 'version'),
  McpHttpServerDefinition: record('McpHttpServerDefinition', 'label', 'uri', 'headers', 'version'),
};

module.exports = {
  Position,
  Range,
  Selection,
  TextEdit,
  SnippetTextEdit,
  WorkspaceEdit,
  SnippetString,
  MarkdownString,
  Location,
  Diagnostic,
  CodeActionKind,
  CodeAction,
  CompletionItem,
  CompletionList,
  Hover,
  ThemeColor,
  ThemeIcon,
  RelativePattern,
  FileSystemError,
  CancellationError,
  SymbolInformation,
  DocumentSymbol,
  SignatureHelp,
  SignatureInformation,
  CodeLens,
  TreeItem,
  DataTransfer,
  SemanticTokensLegend,
  SemanticTokensBuilder,
  ...UNSHOWN,
  DiagnosticRelatedInformation: record('DiagnosticRelatedInformation', 'location', 'message'),
  ParameterInformation: record('ParameterInformation', 'label', 'documentation'),
  DocumentHighlight: record('DocumentHighlight', 'range', 'kind'),
  DocumentLink: record('DocumentLink', 'range', 'target'),
  Color: record('Color', 'red', 'green', 'blue', 'alpha'),
  ColorInformation: record('ColorInformation', 'range', 'color'),
  ColorPresentation: record('ColorPresentation', 'label'),
  FoldingRange: record('FoldingRange', 'start', 'end', 'kind'),
  SelectionRange: record('SelectionRange', 'range', 'parent'),
  InlayHint: record('InlayHint', 'position', 'label', 'kind'),
  InlayHintLabelPart: record('InlayHintLabelPart', 'value'),
  InlineCompletionItem: record('InlineCompletionItem', 'insertText', 'range', 'command'),
  InlineCompletionList: record('InlineCompletionList', 'items'),
  CallHierarchyItem: record('CallHierarchyItem', 'kind', 'name', 'detail', 'uri', 'range', 'selectionRange'),
  TypeHierarchyItem: record('TypeHierarchyItem', 'kind', 'name', 'detail', 'uri', 'range', 'selectionRange'),
  LinkedEditingRanges: record('LinkedEditingRanges', 'ranges', 'wordPattern'),
  SemanticTokens: record('SemanticTokens', 'data', 'resultId'),
  EvaluatableExpression: record('EvaluatableExpression', 'range', 'expression'),
  InlineValueText: record('InlineValueText', 'range', 'text'),
  InlineValueVariableLookup: record('InlineValueVariableLookup', 'range', 'variableName', 'caseSensitiveLookup'),
  InlineValueEvaluatableExpression: record('InlineValueEvaluatableExpression', 'range', 'expression'),
  TabInputText: record('TabInputText', 'uri'),
  TabInputTextDiff: record('TabInputTextDiff', 'original', 'modified'),
  TabInputCustom: record('TabInputCustom', 'uri', 'viewType'),
  TabInputWebview: record('TabInputWebview', 'viewType'),
  TabInputNotebook: record('TabInputNotebook', 'uri', 'notebookType'),
  TabInputNotebookDiff: record('TabInputNotebookDiff', 'original', 'modified', 'notebookType'),
  TabInputTerminal: record('TabInputTerminal'),
  DataTransferItem: record('DataTransferItem', 'value'),
  DocumentDropEdit: record('DocumentDropEdit', 'insertText', 'title', 'kind'),
  DocumentPasteEdit: record('DocumentPasteEdit', 'insertText', 'title', 'kind'),
  ProcessExecution: record('ProcessExecution', 'process', 'args', 'options'),
  ShellExecution: record('ShellExecution', 'commandLine', 'args', 'options'),
  CustomExecution: record('CustomExecution', 'callback'),
  Task: record('Task', 'definition', 'scope', 'name', 'source', 'execution', 'problemMatchers'),
  TerminalProfile: record('TerminalProfile', 'options'),
  TerminalLink: record('TerminalLink', 'startIndex', 'length', 'tooltip'),
  Breakpoint: record('Breakpoint', 'enabled', 'condition', 'hitCondition', 'logMessage'),
  SourceBreakpoint: record('SourceBreakpoint', 'location', 'enabled', 'condition', 'hitCondition', 'logMessage'),
  FunctionBreakpoint: record('FunctionBreakpoint', 'functionName', 'enabled', 'condition', 'hitCondition', 'logMessage'),
  DebugAdapterExecutable: record('DebugAdapterExecutable', 'command', 'args', 'options'),
  DebugAdapterServer: record('DebugAdapterServer', 'port', 'host'),
  DebugAdapterNamedPipeServer: record('DebugAdapterNamedPipeServer', 'path'),
  DebugAdapterInlineImplementation: record('DebugAdapterInlineImplementation', 'implementation'),
  FileDecoration: record('FileDecoration', 'badge', 'tooltip', 'color'),
  TestRunRequest: record('TestRunRequest', 'include', 'exclude', 'profile', 'continuous'),
  TestMessage: record('TestMessage', 'message'),
  TestTag: record('TestTag', 'id'),
  TelemetryTrustedValue: record('TelemetryTrustedValue', 'value'),
};
