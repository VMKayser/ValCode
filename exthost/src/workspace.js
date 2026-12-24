'use strict';
const path = require('node:path');
const { list, to } = require('./convert');
const { Disposable, EventEmitter, NEVER } = require('./events');
const { fileSystem, findFiles } = require('./files');
const { matches } = require('./glob');
const types = require('./types');
const { Uri } = require('./uri');

/** Lo que tarda una extensión en decir qué cambia al guardar no puede retrasarlo más que esto. */
const SAVE_PATIENCE_MS = 1500;
const CHANGE_KINDS = { 1: 'onDidCreate', 2: 'onDidChange', 3: 'onDidDelete' };

class Workspace {
  constructor(peer, documents, configuration) {
    this.peer = peer;
    this.documents = documents;
    this.configuration = configuration;
    this.folders = undefined;
    this.watchers = new Set();
    this.contentProviders = new Map();
    // Solo se retrasa el guardado cuando a alguien le importa.
    this.onWillSave = new EventEmitter({ onInterest: (isOn) => peer.notify('valcode/willSave', { isOn }) });
    peer.onNotification('workspace/didChangeWatchedFiles', ({ changes }) => changes.forEach((change) => this.fileChanged(change)));
    peer.onRequest('textDocument/willSaveWaitUntil', (params) => this.willSave(params));
    this.api = this.createApi();
  }

  open(root) {
    this.folders = root ? [Object.freeze({ uri: Uri.file(root), name: path.basename(root), index: 0 })] : undefined;
  }

  fileChanged({ uri, type }) {
    const changed = Uri.parse(uri);
    for (const watcher of this.watchers) {
      if (matches(watcher.pattern, changed.fsPath)) watcher[CHANGE_KINDS[type]]?.fire(changed);
    }
  }

  async willSave({ textDocument, reason = 1 }) {
    const document = this.documents.get(textDocument.uri)?.api;
    if (!document) return null;
    const waited = [];
    this.onWillSave.fire({ document, reason, waitUntil: (promise) => waited.push(Promise.resolve(promise).catch(() => [])) });
    const late = new Promise((resolve) => setTimeout(resolve, SAVE_PATIENCE_MS, []).unref());
    const answers = await Promise.all(waited.map((promise) => Promise.race([promise, late])));
    return answers
      .flatMap(list)
      .filter((edit) => edit?.range)
      .map(to.edit);
  }

  watch(pattern, ...ignored) {
    const watcher = { pattern };
    for (const name of Object.values(CHANGE_KINDS)) watcher[name] = new EventEmitter();
    this.watchers.add(watcher);
    const [ignoreCreateEvents = false, ignoreChangeEvents = false, ignoreDeleteEvents = false] = ignored;
    return {
      ignoreCreateEvents,
      ignoreChangeEvents,
      ignoreDeleteEvents,
      onDidCreate: ignoreCreateEvents ? NEVER : watcher.onDidCreate.event,
      onDidChange: ignoreChangeEvents ? NEVER : watcher.onDidChange.event,
      onDidDelete: ignoreDeleteEvents ? NEVER : watcher.onDidDelete.event,
      dispose: () => this.watchers.delete(watcher),
    };
  }

  folderOf(uri) {
    return this.folders?.find((folder) => uri.scheme === folder.uri.scheme && (uri.path === folder.uri.path || uri.path.startsWith(`${folder.uri.path}/`)));
  }

  /** Abre un documento sin enseñarlo; si ya estaba en el editor, es ese. */
  async openDocument(what) {
    if (what && typeof what === 'object' && !Uri.isUri(what)) {
      this.untitled = (this.untitled ?? 0) + 1;
      const uri = Uri.from({ scheme: 'untitled', path: `Untitled-${this.untitled}` });
      return this.documents.open({ uri: uri.toString(), languageId: what.language ?? 'plaintext', version: 1, text: what.content ?? '' }).api;
    }
    const uri = Uri.isUri(what) ? what : Uri.file(String(what ?? ''));
    const known = this.documents.get(uri);
    if (known) return known.api;
    const text = await this.textOf(uri);
    const languageId = await this.peer.request('valcode/languageOf', { path: uri.path });
    // Mientras se leía lo pudo abrir el editor, u otra extensión.
    return (this.documents.get(uri) ?? this.documents.open({ uri: uri.toString(), languageId: languageId ?? 'plaintext', version: 1, text })).api;
  }

  async textOf(uri) {
    if (uri.scheme === 'file') return new TextDecoder().decode(await fileSystem.readFile(uri));
    const provider = this.contentProviders.get(uri.scheme);
    const text = await provider?.provideTextDocumentContent(uri, { isCancellationRequested: false, onCancellationRequested: NEVER });
    if (typeof text !== 'string') throw types.FileSystemError.Unavailable(uri);
    return text;
  }

  async find(include, exclude, limit = Infinity, token) {
    const isRelative = typeof include !== 'string';
    const root = isRelative ? include.baseUri.fsPath : this.folders?.[0].uri.fsPath;
    if (!root) return [];
    const hidden = Object.entries(this.configuration.get('files').get('exclude') ?? {}).filter(([, isOn]) => isOn === true);
    // `null` es «sin excluir nada»; sin decirlo, lo que ya se oculta en el explorador.
    const excludes = exclude === null ? [] : [...hidden.map(([pattern]) => pattern), ...(exclude ? [exclude.pattern ?? exclude] : [])];
    const files = await findFiles(root, isRelative ? include.pattern : include, excludes, limit, token);
    return files.map((file) => Uri.file(file));
  }

  createApi() {
    const { documents, peer } = this;
    const self = this;
    return {
      get workspaceFolders() {
        return self.folders;
      },
      get name() {
        return self.folders?.[0].name;
      },
      get rootPath() {
        return self.folders?.[0].uri.fsPath;
      },
      workspaceFile: undefined,
      isTrusted: true,
      get textDocuments() {
        return documents.list();
      },
      notebookDocuments: [],
      fs: fileSystem,
      getWorkspaceFolder: (uri) => this.folderOf(uri),
      asRelativePath: (what, includeWorkspaceFolder = false) => {
        const file = typeof what === 'string' ? what : what.fsPath;
        const folder = this.folderOf(Uri.file(file));
        if (!folder) return file;
        const inside = path.posix.relative(folder.uri.path, file);
        return includeWorkspaceFolder ? `${folder.name}/${inside}` : inside;
      },
      getConfiguration: (section, scope) => this.configuration.get(section, scope),
      findFiles: (include, exclude, limit, token) => this.find(include, exclude, limit, token),
      openTextDocument: (what) => this.openDocument(what),
      applyEdit: async (edit) => Boolean((await peer.request('workspace/applyEdit', { edit: to.workspaceEdit(edit) }))?.applied),
      save: async (uri) => ((await peer.request('valcode/save', { uri: uri.toString() })) ? uri : undefined),
      saveAll: async () => Boolean(await peer.request('valcode/save', {})),
      updateWorkspaceFolders: () => false,
      createFileSystemWatcher: (pattern, ...ignored) => this.watch(pattern, ...ignored),
      registerTextDocumentContentProvider: (scheme, provider) => {
        this.contentProviders.set(scheme, provider);
        return new Disposable(() => this.contentProviders.delete(scheme));
      },
      onDidOpenTextDocument: documents.onDidOpen.event,
      onDidChangeTextDocument: documents.onDidChange.event,
      onDidSaveTextDocument: documents.onDidSave.event,
      onDidCloseTextDocument: documents.onDidClose.event,
      onWillSaveTextDocument: this.onWillSave.event,
      onDidChangeConfiguration: this.configuration.onDidChange.event,
      // ValCode abre un proyecto a la vez, y con otro el anfitrión vuelve a arrancar.
      onDidChangeWorkspaceFolders: NEVER,
      onDidGrantWorkspaceTrust: NEVER,
      onDidCreateFiles: NEVER,
      onDidDeleteFiles: NEVER,
      onDidRenameFiles: NEVER,
      onWillCreateFiles: NEVER,
      onWillDeleteFiles: NEVER,
      onWillRenameFiles: NEVER,
      onDidOpenNotebookDocument: NEVER,
      onDidCloseNotebookDocument: NEVER,
      onDidChangeNotebookDocument: NEVER,
      onDidSaveNotebookDocument: NEVER,
      onWillSaveNotebookDocument: NEVER,
      registerFileSystemProvider: () => new Disposable(() => {}),
      registerNotebookSerializer: () => new Disposable(() => {}),
    };
  }
}

module.exports = { Workspace };
