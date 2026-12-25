'use strict';
const { Disposable, EventEmitter } = require('./events');
const { Uri } = require('./uri');

/** Las direcciones que ven las páginas son las de VS Code: hay extensiones que las llevan escritas. */
const RESOURCES = 'vscode-resource.vscode-cdn.net';
const CSP_SOURCE = "'self' https://*.vscode-cdn.net";

const encodeAuthority = (authority) => authority.replace(/[^a-z0-9]/gi, (char) => `-${char.charCodeAt(0).toString(16).padStart(4, '0')}`);

/** Cómo pide una página un archivo; solo le llegan los de `localResourceRoots`. */
const asWebviewUri = (uri) => (/^https?$/.test(uri.scheme) ? uri : uri.with({ scheme: 'https', authority: `${uri.scheme}+${encodeAuthority(uri.authority)}.${RESOURCES}` }));

const shownIcon = (icon) => {
  if (!icon) return undefined;
  if (icon.id) return { name: icon.id };
  const { light = icon, dark = icon } = icon;
  return { light: light.fsPath, dark: dark.fsPath };
};

/** Las pestañas que una extensión dibuja con una página web. */
class Webviews {
  constructor(peer, workspace) {
    this.peer = peer;
    this.workspace = workspace;
    this.panels = new Map();
    // Distinto en cada arranque: una pestaña que quedó de antes no debe pasar por una nueva.
    this.nextId = Date.now();
    peer.onNotification('valcode/webviewEvent', ({ id, ...event }) => this.panels.get(id)?.(event));
  }

  create(extension, viewType, title, where, options = {}) {
    const { peer, panels } = this;
    const id = this.nextId++;
    const { viewColumn = 1, preserveFocus = false } = typeof where === 'object' && where ? where : { viewColumn: where };
    const on = { message: new EventEmitter(), state: new EventEmitter(), dispose: new EventEmitter() };
    const state = { title, icon: undefined, html: '', options, visible: true, active: !preserveFocus, viewColumn: viewColumn > 0 ? viewColumn : 1 };
    let isClosed = false;
    const tell = (change) => {
      if (!isClosed) peer.notify('valcode/webview', { id, ...change });
    };
    const shownOptions = ({ enableScripts, enableCommandUris, localResourceRoots } = {}) => ({
      scripts: Boolean(enableScripts),
      keeps: Boolean(options.retainContextWhenHidden),
      commands: enableCommandUris ?? false,
      roots: (localResourceRoots ?? [Uri.file(extension.folder), ...(this.workspace.folders ?? []).map((folder) => folder.uri)]).map((root) => root.fsPath),
    });
    const close = () => {
      if (isClosed) return;
      isClosed = true;
      panels.delete(id);
      state.visible = false;
      state.active = false;
      on.dispose.fire();
    };

    const webview = {
      get html() {
        return state.html;
      },
      set html(html) {
        if (state.html === html) return;
        state.html = String(html);
        tell({ html: state.html });
      },
      get options() {
        return state.options;
      },
      set options(next) {
        state.options = next;
        tell({ options: shownOptions(next) });
      },
      cspSource: CSP_SOURCE,
      asWebviewUri,
      onDidReceiveMessage: on.message.event,
      // Sin estar a la vista solo la recibe la que sigue viva escondida.
      postMessage: async (message) => {
        const isHeard = !isClosed && (state.visible || Boolean(options.retainContextWhenHidden));
        if (isHeard) tell({ message: message ?? null });
        return isHeard;
      },
    };
    const panel = {
      viewType,
      webview,
      options,
      get title() {
        return state.title;
      },
      set title(next) {
        if (state.title === next) return;
        state.title = String(next);
        tell({ title: state.title });
      },
      get iconPath() {
        return state.icon;
      },
      set iconPath(icon) {
        state.icon = icon;
        tell({ icon: shownIcon(icon) ?? {} });
      },
      get visible() {
        return state.visible;
      },
      get active() {
        return state.active;
      },
      get viewColumn() {
        return state.viewColumn;
      },
      reveal: (column, keepsFocus = false) => tell({ reveal: { column: column ?? 0, preserveFocus: Boolean(keepsFocus) } }),
      dispose() {
        tell({ close: true });
        close();
      },
      onDidDispose: on.dispose.event,
      onDidChangeViewState: on.state.event,
    };
    panels.set(id, (event) => {
      if ('message' in event) on.message.fire(event.message);
      if (event.closed) close();
      if (!event.shown) return;
      const { visible, active, viewColumn: column } = event.shown;
      const isSame = visible === state.visible && active === state.active && column === state.viewColumn;
      Object.assign(state, { visible, active, viewColumn: column });
      if (!isSame) on.state.fire({ webviewPanel: panel });
    });
    tell({ create: { owner: extension.id, viewType, title: String(title), column: viewColumn, preserveFocus, options: shownOptions(options) } });
    return panel;
  }

  /** Lo que `vscode.window` tiene para [extension], además de lo de todas. */
  apiFor(extension) {
    return {
      createWebviewPanel: (...args) => this.create(extension, ...args),
      // Al volver a abrir ValCode no quedan paneles que rehacer.
      registerWebviewPanelSerializer: () => new Disposable(() => {}),
    };
  }
}

module.exports = { Webviews, shownIcon };
