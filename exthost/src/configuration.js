'use strict';
const { EventEmitter } = require('./events');

const isPlain = (value) => value !== null && typeof value === 'object' && !Array.isArray(value);
const clone = (value) => (value !== null && typeof value === 'object' ? structuredClone(value) : value);

/** Pasa `{ "a.b": 1 }` a `{ a: { b: 1 } }`. */
function treeOf(flat) {
  const tree = {};
  for (const [key, value] of Object.entries(flat ?? {})) {
    const parts = key.startsWith('[') ? [key] : key.split('.');
    let at = tree;
    for (const part of parts.slice(0, -1)) at = isPlain(at[part]) ? at[part] : (at[part] = {});
    const last = parts.at(-1);
    at[last] = isPlain(at[last]) && isPlain(value) ? { ...at[last], ...value } : clone(value);
  }
  return tree;
}

const lookUp = (tree, path) => (path ? path.split('.') : []).reduce((at, part) => (isPlain(at) && Object.hasOwn(at, part) ? at[part] : undefined), tree);

/** Los objetos de dos ámbitos se suman; lo demás se sustituye. */
function merge(below, above) {
  if (above === undefined) return below;
  if (!isPlain(below) || !isPlain(above)) return above;
  const both = { ...below };
  for (const [key, value] of Object.entries(above)) both[key] = merge(below[key], value);
  return both;
}

const SCOPES = ['defaults', 'user', 'workspace'];

/** Los ajustes: los de fábrica de ValCode y de cada extensión, los de la persona y los del proyecto. */
class Configuration {
  constructor(peer) {
    this.peer = peer;
    this.extensionDefaults = {};
    this.set({});
    this.onDidChange = new EventEmitter();
    peer.onNotification('workspace/didChangeConfiguration', ({ settings }) => this.change(settings));
  }

  /** `{ defaults, user, workspace }`, cada uno con sus claves tal como están escritas. */
  set(settings) {
    this.flat = settings;
    this.trees = Object.fromEntries(SCOPES.map((scope) => [scope, treeOf(scope === 'defaults' ? { ...this.extensionDefaults, ...settings.defaults } : settings[scope])]));
    this.merged = SCOPES.reduce((all, scope) => merge(all, this.trees[scope]), {});
  }

  addDefaults(manifest) {
    for (const group of [manifest.contributes?.configuration ?? []].flat()) {
      for (const [key, setting] of Object.entries(group?.properties ?? {})) {
        const ofItsType = { string: '', boolean: false, array: [], object: {}, number: 0, integer: 0 }[setting.type] ?? null;
        this.extensionDefaults[key] = setting.default === undefined ? ofItsType : setting.default;
      }
    }
    Object.assign(this.extensionDefaults, manifest.contributes?.configurationDefaults);
    this.set(this.flat);
  }

  change(settings) {
    const before = this.merged;
    this.set(settings);
    const isSame = (path) => JSON.stringify(lookUp(before, path)) === JSON.stringify(lookUp(this.merged, path));
    if (isSame('')) return;
    this.onDidChange.fire({ affectsConfiguration: (section) => !isSame(section) });
  }

  /** Lo que vale para un lenguaje, si se sabe cuál. */
  valueOf(path, language) {
    const general = lookUp(this.merged, path);
    const own = language && this.merged[`[${language}]`];
    return own && Object.hasOwn(own, path) ? merge(general, own[path]) : general;
  }

  get(section, scope) {
    const language = scope?.languageId;
    const prefix = section ? `${section}.` : '';
    const change = async (key, value, target) => {
      await this.peer.request('valcode/updateConfiguration', { key: prefix + key, value: value ?? null, toWorkspace: !(target === true || target === 1) });
    };
    const methods = {
      get: (key, fallback) => clone(this.valueOf(prefix + key, language)) ?? fallback,
      has: (key) => this.valueOf(prefix + key, language) !== undefined,
      inspect: (key) => {
        const [defaultValue, globalValue, workspaceValue] = SCOPES.map((scope) => clone(lookUp(this.trees[scope], prefix + key)));
        return defaultValue === undefined && globalValue === undefined && workspaceValue === undefined ? undefined : { key: prefix + key, defaultValue, globalValue, workspaceValue };
      },
      update: change,
    };
    // Los ajustes se leen también como propiedades.
    const values = section ? this.valueOf(section, language) : this.merged;
    return Object.freeze({ ...(isPlain(values) ? clone(values) : {}), ...methods });
  }
}

module.exports = { Configuration, treeOf };
