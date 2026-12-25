'use strict';
const fs = require('node:fs');
const path = require('node:path');
const { randomUUID } = require('node:crypto');
const { Disposable, EventEmitter, CancellationTokenSource, NEVER } = require('./events');
const enums = require('./enums');
const types = require('./types');
const { stub } = require('./unsupported');
const { Uri } = require('./uri');

/** La versión de la API que se imita, para las extensiones que lo preguntan. */
const API_VERSION = '1.150.0';

const sessionId = randomUUID();

const noTelemetry = { logUsage() {}, logError() {}, dispose() {}, isUsageEnabled: false, isErrorsEnabled: false, onDidChangeEnableStates: NEVER };

/** Los textos de la extensión en el idioma en uso; sin traducción, los del código. */
function readTexts({ folder, manifest }, language) {
  if (!manifest.l10n) return {};
  try {
    return JSON.parse(fs.readFileSync(path.join(folder, manifest.l10n, `bundle.l10n.${language}.json`), 'utf8'));
  } catch {
    return {};
  }
}

const createL10n = (extension, language) => {
  const bundle = readTexts(extension, language);
  const fill = (text, values) => text.replace(/\{(\w+)\}/g, (hole, key) => values[key] ?? hole);
  return {
    bundle,
    uri: undefined,
    t(first, ...args) {
      const { message, args: values = args, comment = [] } = typeof first === 'string' ? { message: first } : first;
      const key = comment.length ? `${message}/${[comment].flat().join('')}` : message;
      const found = bundle[key]?.message ?? bundle[key] ?? message;
      const isNamed = values.length === 1 && values[0] !== null && typeof values[0] === 'object';
      return fill(found, isNamed ? values[0] : values);
    },
  };
};

/** El módulo `vscode` de una extensión. */
function createApi(extension, host) {
  const { peer, language, commands, languages, workspace, window, webviews, views, extensions } = host;
  const ownWindow = Object.assign(Object.create(window.api), webviews.apiFor(extension), views.apiFor(extension));
  const report = (what) => {
    if (extension.unsupported.has(what)) return;
    extension.unsupported.add(what);
    peer.notify('valcode/unsupported', { id: extension.id, what });
  };
  const env = {
    appName: 'ValCode',
    appHost: 'desktop',
    appRoot: host.root,
    uriScheme: 'vscode',
    language,
    // ValCode no recoge nada de quien lo usa, y esto no identifica al dispositivo.
    machineId: 'valcode',
    sessionId,
    isNewAppInstall: false,
    isAppPortable: false,
    isTelemetryEnabled: false,
    uiKind: 1,
    remoteName: undefined,
    shell: process.env.SHELL ?? 'sh',
    logLevel: 3,
    onDidChangeTelemetryEnabled: NEVER,
    onDidChangeShell: NEVER,
    onDidChangeLogLevel: NEVER,
    createTelemetryLogger: () => noTelemetry,
    clipboard: { readText: async () => (await peer.request('valcode/clipboard', {})) ?? '', writeText: async (text) => void (await peer.request('valcode/clipboard', { text: String(text) })) },
    openExternal: async (uri) => Boolean(await peer.request('valcode/openExternal', { uri: uri.toString() })),
    asExternalUri: async (uri) => uri,
  };
  return {
    version: API_VERSION,
    ...enums,
    ...types,
    Uri,
    Disposable,
    EventEmitter,
    CancellationTokenSource,
    commands: commands.api,
    languages: languages.api,
    workspace: stub('workspace', workspace.api, report),
    window: stub('window', ownWindow, report),
    env,
    l10n: createL10n(extension, language),
    extensions: {
      getExtension: (id) => extensions.get(id)?.handle,
      get all() {
        return extensions.handles();
      },
      get allAcrossExtensionHosts() {
        return this.all;
      },
      onDidChange: extensions.onDidChange.event,
    },
    debug: stub('debug', { activeDebugSession: undefined, activeDebugConsole: { append() {}, appendLine() {} }, activeStackItem: undefined, breakpoints: [] }, report),
    tasks: stub('tasks', { taskExecutions: [], fetchTasks: async () => [] }, report),
    scm: stub('scm', { inputBox: { value: '', placeholder: '', enabled: false, visible: false } }, report),
    tests: stub('tests', {}, report),
    comments: stub('comments', {}, report),
    notebooks: stub('notebooks', {}, report),
    authentication: stub('authentication', { getAccounts: async () => [], getSession: async () => undefined }, report),
    chat: stub('chat', {}, report),
    lm: stub('lm', { tools: [], selectChatModels: async () => [] }, report),
  };
}

module.exports = { createApi };
