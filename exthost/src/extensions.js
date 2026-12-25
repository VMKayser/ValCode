'use strict';
const fs = require('node:fs');
const path = require('node:path');
const { EventEmitter } = require('./events');
const { findFiles } = require('./files');
const { loadMain } = require('./loader');
const { nothing } = require('./unsupported');
const { Uri } = require('./uri');

const WAIT_BEFORE_SAVING_MS = 200;

/** Lo que una extensión guarda entre una vez y otra. */
class Memento {
  constructor(file) {
    this.file = file;
    try {
      this.values = JSON.parse(fs.readFileSync(file, 'utf8'));
    } catch {
      this.values = {};
    }
  }

  keys() {
    return Object.keys(this.values);
  }

  get(key, fallback) {
    return Object.hasOwn(this.values, key) ? this.values[key] : fallback;
  }

  update(key, value) {
    if (value === undefined) delete this.values[key];
    else this.values[key] = structuredClone(value);
    this.saving ??= new Promise((resolve, reject) => {
      setTimeout(() => {
        this.saving = undefined;
        try {
          fs.mkdirSync(path.dirname(this.file), { recursive: true });
          const draft = `${this.file}.new`;
          fs.writeFileSync(draft, JSON.stringify(this.values), { mode: 0o600 });
          fs.renameSync(draft, this.file);
          resolve();
        } catch (error) {
          reject(error);
        }
      }, WAIT_BEFORE_SAVING_MS);
    });
    return this.saving;
  }

  setKeysForSync() {}
}

const createSecrets = (file) => {
  const store = new Memento(file);
  const changed = new EventEmitter();
  const put = async (key, value) => {
    await store.update(key, value);
    changed.fire({ key });
  };
  return { keys: async () => store.keys(), get: async (key) => store.get(key), store: put, delete: (key) => put(key), onDidChange: changed.event };
};

class Extensions {
  constructor({ peer, configuration, workspace, documents, storage, createApi, log }) {
    Object.assign(this, { peer, configuration, workspace, documents, storage, createApi, log });
    this.all = new Map();
    this.onDidChange = new EventEmitter();
    documents.onDidOpen.event((document) => this.activateBy(`onLanguage:${document.languageId}`, 'onLanguage'));
  }

  /**
   * Lo que en VS Code traen sus propias extensiones: cómo se escribe en cada lenguaje. Muchas lo buscan
   * en `extensions.all` para saber, por ejemplo, cómo se comenta.
   */
  addLanguages(languages) {
    const folder = path.join(this.storage, 'languages');
    // Con su número: el nombre de un lenguaje lo elige una extensión y no tiene por qué valer para un archivo.
    const contributed = languages.map(({ configuration, ...language }, index) => ({ ...language, configuration: `./${index}.json` }));
    const manifest = { name: 'languages', publisher: 'vscode', version: '1.0.0', contributes: { languages: contributed } };
    const files = new Map(languages.map(({ configuration }, index) => [`${index}.json`, configuration]));
    try {
      fs.mkdirSync(folder, { recursive: true });
      for (const [name, content] of files.set('package.json', manifest)) {
        const text = JSON.stringify(content);
        const file = path.join(folder, name);
        if (!fs.existsSync(file) || fs.readFileSync(file, 'utf8') !== text) fs.writeFileSync(file, text);
      }
    } catch (error) {
      this.log(error);
      return;
    }
    this.languages = Object.freeze({
      id: 'vscode.languages',
      extensionPath: folder,
      extensionUri: Uri.file(folder),
      packageJSON: manifest,
      extensionKind: 2,
      isActive: true,
      exports: undefined,
      activate: async () => undefined,
    });
  }

  handles() {
    const installed = [...this.all.values()].map(({ handle }) => handle);
    return this.languages ? [this.languages, ...installed] : installed;
  }

  /** Lee el `package.json` de cada carpeta. Una que no se entiende no impide las demás. */
  add(folder) {
    const manifest = JSON.parse(fs.readFileSync(path.join(folder, 'package.json'), 'utf8'));
    const id = `${manifest.publisher}.${manifest.name}`;
    const extension = { id, folder, manifest, state: 'idle', unsupported: new Set() };
    this.all.set(id.toLowerCase(), extension);
    this.configuration.addDefaults(manifest);
    extension.api = this.createApi(extension);
    extension.handle = this.handleOf(extension);
    return extension;
  }

  get(id) {
    return this.all.get(id.toLowerCase());
  }

  handleOf(extension) {
    const { id, folder, manifest } = extension;
    const activate = () => this.activate(extension);
    return Object.freeze({
      id,
      extensionPath: folder,
      extensionUri: Uri.file(folder),
      packageJSON: manifest,
      extensionKind: 2,
      get isActive() {
        return extension.state === 'active';
      },
      get exports() {
        return extension.exports;
      },
      activate,
    });
  }

  /** De quién es un archivo, para darle su `vscode`. */
  ownerOf(file) {
    const isInside = ({ folder }) => file?.startsWith(`${folder}${path.sep}`);
    return [...this.all.values()].find(isInside);
  }

  eventsOf({ manifest }) {
    const { commands = [], languages = [], views = {} } = manifest.contributes ?? {};
    const implied = [...[commands].flat().map(({ command }) => `onCommand:${command}`), ...languages.map(({ id }) => `onLanguage:${id}`), ...Object.values(views).flat().map(({ id }) => `onView:${id}`)];
    return [...(manifest.activationEvents ?? []), ...implied];
  }

  async activateBy(...events) {
    const waiting = [...this.all.values()].filter((extension) => extension.state === 'idle' && this.eventsOf(extension).some((event) => events.includes(event)));
    await Promise.all(waiting.map((extension) => this.activate(extension).catch(() => {})));
  }

  /** Lo que arranca con el proyecto: primero lo que lo pide siempre, lo de los documentos ya abiertos y lo que busca un archivo suyo. */
  async start() {
    const root = this.workspace.folders?.[0].uri.fsPath;
    const contains = async (extension) => {
      const wanted = this.eventsOf(extension).filter((event) => event.startsWith('workspaceContains:'));
      for (const event of root ? wanted : []) {
        const pattern = event.slice('workspaceContains:'.length);
        const isThere = /[*?{[]/.test(pattern) ? (await findFiles(root, pattern, ['**/node_modules', '**/.git'], 1)).length > 0 : fs.existsSync(path.join(root, pattern));
        if (isThere) return this.activate(extension).catch(() => {});
      }
      return undefined;
    };
    const languages = new Set(this.documents.list().map(({ languageId }) => `onLanguage:${languageId}`));
    if (languages.size) languages.add('onLanguage');
    await Promise.all([this.activateBy('*', ...languages), ...[...this.all.values()].filter(({ state }) => state === 'idle').map(contains)]);
    await this.activateBy('onStartupFinished');
  }

  activate(extension) {
    extension.activation ??= this.run(extension);
    return extension.activation;
  }

  async run(extension) {
    const { id, folder, manifest } = extension;
    const startedAt = performance.now();
    const tell = (state, more) => {
      extension.state = state;
      this.peer.notify('valcode/extension', { id, state, ...more });
    };
    tell('activating');
    try {
      for (const needed of manifest.extensionDependencies ?? []) {
        // Las que trae VS Code de serie, como la de Git, aquí no son extensiones.
        if (needed.toLowerCase().startsWith('vscode.')) continue;
        const dependency = this.get(needed);
        if (!dependency) throw new Error(`Missing extension: ${needed}`);
        await this.activate(dependency);
      }
      if (manifest.main) {
        const module = await loadMain(folder, manifest);
        extension.exports = await module.activate?.(this.contextOf(extension));
        extension.deactivate = module.deactivate;
      }
      tell('active', { ms: Math.round(performance.now() - startedAt) });
      return extension.exports;
    } catch (error) {
      this.log(error, extension);
      tell('failed', { error: String(error?.message ?? error) });
      throw error;
    }
  }

  contextOf(extension) {
    const { id, folder } = extension;
    const file = (...parts) => path.join(this.storage, ...parts);
    const project = Buffer.from(this.workspace.folders?.[0].uri.fsPath ?? '').toString('base64url').slice(-80) || 'none';
    const [globalStorage, projectStorage, logs] = [file('data', id), file('projects', project, id), file('logs', id)];
    extension.subscriptions = [];
    return {
      subscriptions: extension.subscriptions,
      extension: extension.handle,
      extensionPath: folder,
      extensionUri: Uri.file(folder),
      extensionMode: 1,
      asAbsolutePath: (inside) => path.join(folder, inside),
      globalState: new Memento(file('state', `${id}.json`)),
      workspaceState: new Memento(file('state', project, `${id}.json`)),
      secrets: createSecrets(file('secrets', `${id}.json`)),
      globalStorageUri: Uri.file(globalStorage),
      globalStoragePath: globalStorage,
      storageUri: Uri.file(projectStorage),
      storagePath: projectStorage,
      logUri: Uri.file(logs),
      logPath: logs,
      environmentVariableCollection: nothing,
      languageModelAccessInformation: nothing,
    };
  }

  async stop() {
    const active = [...this.all.values()].filter(({ state }) => state === 'active');
    await Promise.allSettled(
      active.map(async ({ deactivate, subscriptions }) => {
        await deactivate?.();
        for (const each of subscriptions) each?.dispose?.();
      }),
    );
  }
}

module.exports = { Extensions, Memento };
