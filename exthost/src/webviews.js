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

/** Las páginas web que dibujan las extensiones, en una pestaña o en una vista. */
class Webviews {
  constructor(peer, workspace) {
    this.peer = peer;
    this.workspace = workspace;
    this.pages = new Map();
    // Distinto en cada arranque: una pestaña que quedó de antes no debe pasar por una nueva.
    this.nextId = Date.now();
    peer.onNotification('valcode/webviewEvent', ({ id, ...event }) => this.pages.get(id)?.happened(event));
  }

  /** Una página nueva. Sigue viva escondida si [keeps]; `happened` atiende lo que le pasa. */
  open(extension, options, keeps, create) {
    const { peer, pages, workspace } = this;
    const id = this.nextId++;
    const onMessage = new EventEmitter();
    const state = { html: '', options };
    const shownOptions = ({ enableScripts, enableCommandUris, localResourceRoots } = {}) => ({
      scripts: Boolean(enableScripts),
      keeps,
      commands: enableCommandUris ?? false,
      roots: (localResourceRoots ?? [Uri.file(extension.folder), ...(workspace.folders ?? []).map((folder) => folder.uri)]).map((root) => root.fsPath),
    });
    const page = {
      id,
      isVisible: true,
      isClosed: false,
      tell(change) {
        if (!page.isClosed) peer.notify('valcode/webview', { id, ...change });
      },
      close() {
        page.isClosed = true;
        page.isVisible = false;
        pages.delete(id);
      },
      happened(event) {
        if ('message' in event) onMessage.fire(event.message);
      },
      webview: {
        get html() {
          return state.html;
        },
        set html(html) {
          if (state.html === html) return;
          state.html = String(html);
          page.tell({ html: state.html });
        },
        get options() {
          return state.options;
        },
        set options(next) {
          state.options = next;
          page.tell({ options: shownOptions(next) });
        },
        cspSource: CSP_SOURCE,
        asWebviewUri,
        onDidReceiveMessage: onMessage.event,
        // Sin estar a la vista solo la recibe la que sigue viva escondida.
        postMessage: async (message) => {
          const isHeard = !page.isClosed && (page.isVisible || keeps);
          if (isHeard) page.tell({ message: message ?? null });
          return isHeard;
        },
      },
    };
    pages.set(id, page);
    page.tell({ create: { owner: extension.id, ...create, options: shownOptions(options) } });
    return page;
  }

  createPanel(extension, viewType, title, where, options = {}) {
    const { viewColumn = 1, preserveFocus = false } = typeof where === 'object' && where ? where : { viewColumn: where };
    const on = { state: new EventEmitter(), dispose: new EventEmitter() };
    const state = { title, icon: undefined, active: !preserveFocus, viewColumn: viewColumn > 0 ? viewColumn : 1 };
    const page = this.open(extension, options, Boolean(options.retainContextWhenHidden), { viewType, title: String(title), column: viewColumn, preserveFocus });
    const close = () => {
      if (page.isClosed) return;
      page.close();
      state.active = false;
      on.dispose.fire();
    };
    const panel = {
      viewType,
      webview: page.webview,
      options,
      get title() {
        return state.title;
      },
      set title(next) {
        if (state.title === next) return;
        state.title = String(next);
        page.tell({ title: state.title });
      },
      get iconPath() {
        return state.icon;
      },
      set iconPath(icon) {
        state.icon = icon;
        page.tell({ icon: shownIcon(icon) ?? {} });
      },
      get visible() {
        return page.isVisible;
      },
      get active() {
        return state.active;
      },
      get viewColumn() {
        return state.viewColumn;
      },
      reveal: (column, keepsFocus = false) => page.tell({ reveal: { column: column ?? 0, preserveFocus: Boolean(keepsFocus) } }),
      dispose() {
        page.tell({ close: true });
        close();
      },
      onDidDispose: on.dispose.event,
      onDidChangeViewState: on.state.event,
    };
    const { happened } = page;
    page.happened = (event) => {
      happened(event);
      if (event.closed) close();
      if (!event.shown) return;
      const { visible, active, viewColumn: column } = event.shown;
      const isSame = visible === page.isVisible && active === state.active && column === state.viewColumn;
      page.isVisible = visible;
      Object.assign(state, { active, viewColumn: column });
      if (!isSame) on.state.fire({ webviewPanel: panel });
    };
    return panel;
  }

  /** Lo que `vscode.window` tiene para [extension], además de lo de todas. */
  apiFor(extension) {
    return {
      createWebviewPanel: (...args) => this.createPanel(extension, ...args),
      // Al volver a abrir ValCode no quedan paneles que rehacer.
      registerWebviewPanelSerializer: () => new Disposable(() => {}),
    };
  }
}

module.exports = { Webviews, shownIcon };
