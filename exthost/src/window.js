'use strict';
const { to, from, list } = require('./convert');
const { CancellationTokenSource, Disposable, EventEmitter, NEVER } = require('./events');
const { iconFile } = require('./icons');
const types = require('./types');
const { Uri } = require('./uri');

const SEVERITIES = { showErrorMessage: 1, showWarningMessage: 2, showInformationMessage: 3 };
const LOG_LEVELS = ['trace', 'debug', 'info', 'warn', 'error'];

class Window {
  constructor(peer, documents, commands, workspace) {
    this.peer = peer;
    this.documents = documents;
    this.commands = commands;
    this.workspace = workspace;
    this.editors = [];
    this.active = undefined;
    this.nextId = 1;
    this.picks = new Map();
    this.terminals = [];
    this.events = Object.fromEntries(
      ['ActiveTextEditor', 'VisibleTextEditors', 'TextEditorSelection', 'TextEditorVisibleRanges', 'TextEditorOptions', 'Tabs', 'TabGroups', 'ActiveTerminal', 'ColorTheme'].map((name) => [name, new EventEmitter()]),
    );
    this.onDidOpenTerminal = new EventEmitter();
    this.onDidCloseTerminal = new EventEmitter();
    this.theme = { kind: 2 };
    commands.activeEditor = () => this.active;
    peer.onNotification('valcode/editors', (params) => this.setEditors(params));
    peer.onNotification('valcode/theme', ({ kind }) => {
      this.theme = { kind };
      this.events.ColorTheme.fire(this.theme);
    });
    peer.onNotification('valcode/pickEvent', ({ id, ...event }) => this.picks.get(id)?.(event));
    peer.onNotification('valcode/terminalClosed', ({ id }) => this.terminalClosed(id));
    this.api = this.createApi();
  }

  /** Los editores a la vista y cuál tiene el foco; cada uno sigue siendo el mismo objeto mientras exista. */
  setEditors({ visible, active }) {
    const before = { editors: this.editors, active: this.active };
    const moved = [];
    this.editors = visible.flatMap((state, index) => {
      const document = this.documents.get(state.uri);
      if (!document) return [];
      const known = before.editors.find((editor) => editor.document === document.api && editor.viewColumn === index + 1);
      const editor = known ?? this.createEditor(document, index + 1);
      if (known && !sameSelections(known, state)) moved.push(known);
      editor.update(state);
      return [editor];
    });
    this.active = this.editors.find((editor) => editor.viewColumn === active + 1);
    const isSame = this.editors.length === before.editors.length && this.editors.every((editor, index) => editor === before.editors[index]);
    if (!isSame) {
      this.events.VisibleTextEditors.fire(this.api.visibleTextEditors);
      this.events.Tabs.fire({ opened: [], closed: [], changed: this.tabs() });
    }
    if (this.active !== before.active) this.events.ActiveTextEditor.fire(this.active);
    for (const textEditor of moved) {
      this.events.TextEditorSelection.fire({ textEditor, selections: textEditor.selections, kind: undefined });
      this.events.TextEditorVisibleRanges.fire({ textEditor, visibleRanges: textEditor.visibleRanges });
    }
  }

  createEditor(document, viewColumn) {
    const { peer } = this;
    const uri = document.uri.toString();
    let selections = [new types.Selection(0, 0, 0, 0)];
    let visibleRanges = [new types.Range(0, 0, 0, 0)];
    let options = {};
    const painted = new Map();
    const select = (next) => {
      selections = next;
      peer.notify('valcode/select', { uri, selections: next.map(({ anchor, active }) => ({ anchor: to.position(anchor), active: to.position(active) })) });
    };
    return {
      document: document.api,
      viewColumn,
      update(state) {
        selections = state.selections.map(({ anchor, active }) => new types.Selection(from.position(anchor), from.position(active)));
        visibleRanges = [from.range(state.visibleRange)];
        options = { tabSize: state.tabSize, indentSize: state.tabSize, insertSpaces: state.insertSpaces, cursorStyle: 1, lineNumbers: 1 };
      },
      get selection() {
        return selections[0];
      },
      set selection(value) {
        select([value]);
      },
      get selections() {
        return selections;
      },
      set selections(value) {
        select(value);
      },
      get visibleRanges() {
        return visibleRanges;
      },
      get options() {
        return options;
      },
      set options({ tabSize = options.tabSize, insertSpaces = options.insertSpaces, ...others }) {
        options = { ...options, ...others, tabSize, insertSpaces };
        // «auto» deja la que ya se dedujo del archivo.
        if (typeof tabSize === 'number' && typeof insertSpaces === 'boolean') peer.notify('valcode/indentation', { uri, tabSize, insertSpaces });
      },
      edit: async (callback) => {
        const edits = [];
        const result = await callback({
          replace: (where, text) => edits.push({ range: to.range(where.start ? where : new types.Range(where, where)), newText: text }),
          insert: (at, text) => edits.push({ range: to.range(new types.Range(at, at)), newText: text }),
          delete: (where) => edits.push({ range: to.range(where), newText: '' }),
          setEndOfLine: () => {},
        });
        if (!edits.length) return result === undefined ? true : Boolean(result);
        const answer = await peer.request('workspace/applyEdit', { edit: { documentChanges: [{ textDocument: { uri, version: document.version }, edits }] } });
        return Boolean(answer?.applied);
      },
      insertSnippet: async (snippet, where) => {
        const ranges = where ? list(where).map((each) => (each.start ? each : new types.Range(each, each))) : selections;
        return Boolean(await peer.request('valcode/insertSnippet', { uri, snippet: snippet.value, ranges: ranges.map(to.range) }));
      },
      setDecorations: (type, found) => {
        const ranges = [];
        const own = {};
        found.forEach((each, index) => {
          const { start, end } = each.range ?? each;
          ranges.push(start.line, start.character, end.line, end.character);
          if (each.renderOptions) own[index] = shownDecoration(each.renderOptions);
        });
        const painting = { uri, type: Number(type.key), ranges, own };
        // Muchas lo repiten todo con cada movimiento del cursor.
        const told = JSON.stringify([document.version, painting]);
        if (painted.get(type.key) === told) return;
        painted.set(type.key, told);
        peer.notify('valcode/decorations', painting);
      },
      revealRange: (range, how = 0) => peer.notify('valcode/reveal', { uri, range: to.range(range), how }),
      show: () => {},
      hide: () => {},
    };
  }

  tabs() {
    const group = { isActive: true, viewColumn: 1, tabs: [] };
    for (const editor of this.editors) {
      const { uri, isDirty } = editor.document;
      group.tabs.push({ label: uri.path.split('/').at(-1), group, input: new types.TabInputText(uri), isActive: editor === this.active, isDirty, isPinned: false, isPreview: false });
    }
    return group.tabs;
  }

  async showDocument(what, columnOrOptions, preserveFocus) {
    const document = Uri.isUri(what) ? await this.workspace.openDocument(what) : what;
    const options = typeof columnOrOptions === 'object' && columnOrOptions ? columnOrOptions : { viewColumn: columnOrOptions, preserveFocus };
    const uri = document.uri.toString();
    const isOurs = document.uri.scheme !== 'file';
    await this.peer.request('valcode/showDocument', {
      uri,
      beside: options.viewColumn === -2 || options.viewColumn > 1,
      ...(options.selection && { selection: to.range(options.selection) }),
      // Lo que no está en el disco solo lo conoce este lado.
      ...(isOurs && { text: document.getText(), languageId: document.languageId }),
    });
    return this.editors.find((editor) => editor.document.uri.toString() === uri) ?? this.active ?? this.createEditor(this.documents.get(uri), 1);
  }

  async showMessage(severity, message, rest) {
    const hasOptions = rest[0] && typeof rest[0] === 'object' && !rest[0].title;
    const { modal = false, detail } = hasOptions ? rest[0] : {};
    const items = (hasOptions ? rest.slice(1) : rest).filter((item) => item !== undefined && item !== null);
    const chosen = await this.peer.request('valcode/showMessage', { severity, message: String(message), modal, detail, items: items.map((item) => item.title ?? String(item)) });
    return items[chosen ?? -1];
  }

  async quickPick(itemsOrPromise, options = {}, token) {
    const items = [...((await itemsOrPromise) ?? [])];
    if (token?.isCancellationRequested) return undefined;
    const chosen = await this.peer.request('valcode/quickPick', {
      title: options.title,
      placeholder: options.placeHolder,
      many: Boolean(options.canPickMany),
      byDescription: Boolean(options.matchOnDescription),
      byDetail: Boolean(options.matchOnDetail),
      items: items.map(shownItem),
    });
    if (!chosen) return undefined;
    const picked = chosen.map((index) => items[index]);
    if (!options.canPickMany) options.onDidSelectItem?.(picked[0]);
    return options.canPickMany ? picked : picked[0];
  }

  /** Pregunta un texto. Si la extensión lo comprueba, dice por qué no vale mientras se escribe. */
  async inputBox(options = {}) {
    const { title, prompt, placeHolder: placeholder, password = false, value = '' } = options;
    if (!options.validateInput) return (await this.peer.request('valcode/inputBox', { title, prompt, placeholder, password, value })) ?? undefined;
    const box = Object.assign(this.createPick(false), { title, prompt, placeholder, password, value });
    let turn = 0;
    const check = async () => {
      const mine = ++turn;
      const answer = (await Promise.resolve(box.value).then((text) => options.validateInput(text)).catch(() => undefined)) || undefined;
      // Lo de antes puede contestar después.
      if (mine === turn) box.validationMessage = answer;
      return answer;
    };
    return new Promise((resolve) => {
      box.onDidChangeValue(check);
      box.onDidHide(() => resolve(undefined));
      box.onDidAccept(async () => {
        const text = box.value;
        const answer = await check();
        if (answer && !isOnlyAdvice(answer)) return;
        resolve(text);
        box.dispose();
      });
      box.show();
      check();
    });
  }

  /** Una lista o un texto que la extensión maneja por su cuenta mientras está a la vista. */
  createPick(isList) {
    const id = this.nextId++;
    const { peer, picks } = this;
    const on = Object.fromEntries(['Accept', 'ChangeValue', 'Hide', 'ChangeActive', 'ChangeSelection', 'TriggerButton', 'TriggerItemButton'].map((name) => [name, new EventEmitter()]));
    const state = { value: '', items: [], placeholder: undefined, title: undefined, prompt: undefined, busy: false, enabled: true, canSelectMany: false, password: false, validationMessage: undefined, step: undefined, totalSteps: undefined, buttons: [], ignoreFocusOut: false, matchOnDescription: false, matchOnDetail: false, activeItems: [], selectedItems: [], keepScrollPosition: false };
    let isShown = false;
    let sending;
    const send = () => {
      if (!isShown || sending) return;
      sending = setImmediate(() => {
        sending = undefined;
        if (!isShown) return;
        const answer = state.validationMessage;
        const said = answer?.message ?? answer;
        const isAdvice = isOnlyAdvice(answer);
        peer.notify('valcode/pick', {
          id,
          isList,
          title: state.title,
          placeholder: state.placeholder,
          prompt: isAdvice ? said : state.prompt,
          value: state.value,
          password: state.password,
          busy: state.busy,
          many: state.canSelectMany,
          byDescription: state.matchOnDescription,
          byDetail: state.matchOnDetail,
          problem: isAdvice ? undefined : said,
          items: state.items.map(shownItem),
        });
      });
    };
    const hide = () => {
      if (!isShown) return;
      isShown = false;
      picks.delete(id);
      peer.notify('valcode/pickClosed', { id });
      on.Hide.fire({ reason: 3 });
    };
    const pick = {
      show() {
        isShown = true;
        picks.set(id, (event) => {
          if (event.value !== undefined && event.value !== state.value) {
            state.value = event.value;
            on.ChangeValue.fire(state.value);
          }
          if (event.accepted) {
            state.selectedItems = event.accepted.map((index) => state.items[index]).filter(Boolean);
            state.activeItems = state.selectedItems;
            if (isList) on.ChangeSelection.fire(state.selectedItems);
            on.Accept.fire({ inBackground: false });
          }
          if (event.hidden) {
            isShown = false;
            picks.delete(id);
            on.Hide.fire({ reason: 3 });
          }
        });
        send();
      },
      hide,
      dispose() {
        hide();
        Object.values(on).forEach((emitter) => emitter.dispose());
      },
      onDidAccept: on.Accept.event,
      onDidChangeValue: on.ChangeValue.event,
      onDidHide: on.Hide.event,
      onDidChangeActive: on.ChangeActive.event,
      onDidChangeSelection: on.ChangeSelection.event,
      onDidTriggerButton: on.TriggerButton.event,
      onDidTriggerItemButton: on.TriggerItemButton.event,
    };
    for (const key of Object.keys(state)) {
      Object.defineProperty(pick, key, {
        enumerable: true,
        get: () => state[key],
        set: (value) => {
          state[key] = value;
          send();
        },
      });
    }
    return pick;
  }

  outputChannel(name, options) {
    const { peer } = this;
    const write = (text) => peer.notify('valcode/output', { channel: name, text });
    const channel = {
      name,
      append: (text) => write(String(text)),
      appendLine: (text) => write(`${text}\n`),
      replace(text) {
        this.clear();
        write(String(text));
      },
      clear: () => peer.notify('valcode/output', { channel: name, clear: true }),
      show: () => peer.notify('valcode/output', { channel: name, show: true }),
      hide: () => {},
      dispose: () => peer.notify('valcode/output', { channel: name, close: true }),
    };
    if (!options?.log) return channel;
    const levels = LOG_LEVELS.map((level) => [level, (message, ...args) => channel.appendLine(`[${level}] ${[message?.stack ?? message, ...args].join(' ')}`)]);
    return { ...channel, ...Object.fromEntries(levels), logLevel: 3, onDidChangeLogLevel: NEVER };
  }

  statusBarItem(id, alignment = 1, priority) {
    const { peer, commands } = this;
    const number = this.nextId++;
    const state = { text: '', tooltip: undefined, command: undefined, color: undefined, backgroundColor: undefined, name: undefined, accessibilityInformation: undefined };
    let isShown = false;
    let sending;
    const send = () => {
      if (sending) return;
      // Varios cambios seguidos son un solo aviso.
      sending = setImmediate(() => {
        sending = undefined;
        if (!isShown) return;
        peer.notify('valcode/statusBar', {
          id: number,
          text: state.text,
          tooltip: to.markdown(state.tooltip),
          command: commands.remember(state.command),
          alignment,
          priority: priority ?? 0,
          color: state.color?.id ?? state.color,
          background: state.backgroundColor?.id,
        });
      });
    };
    const hide = () => {
      if (isShown) peer.notify('valcode/statusBar', { id: number, hidden: true });
      isShown = false;
    };
    const item = {
      id: id ?? String(number),
      alignment,
      priority,
      show() {
        isShown = true;
        send();
      },
      hide,
      dispose: hide,
    };
    for (const key of Object.keys(state)) {
      Object.defineProperty(item, key, {
        enumerable: true,
        get: () => state[key],
        set: (value) => {
          state[key] = value;
          if (isShown) send();
        },
      });
    }
    return item;
  }

  async withProgress(options, task) {
    const id = this.nextId++;
    const cancellation = new CancellationTokenSource();
    const { title = '', cancellable = false } = options;
    let percent;
    const report = ({ message, increment } = {}) => {
      if (increment !== undefined) percent = Math.min(100, (percent ?? 0) + increment);
      this.peer.notify('valcode/progress', { id, title, message, percent, cancellable, isLoud: options.location === 15 });
    };
    this.picks.set(id, (event) => event.cancelled && cancellation.cancel());
    report();
    try {
      return await task({ report }, cancellation.token);
    } finally {
      this.picks.delete(id);
      this.peer.notify('valcode/progress', { id, done: true });
    }
  }

  createTerminal(first, shellPath, shellArgs) {
    const options = typeof first === 'object' && first ? first : { name: first, shellPath, shellArgs };
    const id = this.nextId++;
    const { peer } = this;
    const cwd = typeof options.cwd === 'string' ? options.cwd : options.cwd?.fsPath;
    peer.notify('valcode/terminal', { id, create: { name: options.name, cwd, shell: options.shellPath, args: list(options.shellArgs), env: options.env ?? {} } });
    const terminal = {
      id,
      name: options.name ?? 'sh',
      processId: Promise.resolve(undefined),
      creationOptions: options,
      exitStatus: undefined,
      state: { isInteractedWith: false, shell: undefined },
      shellIntegration: undefined,
      sendText: (text, shouldExecute = true) => peer.notify('valcode/terminal', { id, text: shouldExecute ? `${text}\r` : text }),
      show: () => peer.notify('valcode/terminal', { id, show: true }),
      hide: () => {},
      dispose: () => peer.notify('valcode/terminal', { id, close: true }),
    };
    this.terminals.push(terminal);
    setImmediate(() => this.onDidOpenTerminal.fire(terminal));
    return terminal;
  }

  terminalClosed(id) {
    const terminal = this.terminals.find((each) => each.id === id);
    if (!terminal) return;
    this.terminals = this.terminals.filter((each) => each !== terminal);
    terminal.exitStatus = { code: undefined, reason: 0 };
    this.onDidCloseTerminal.fire(terminal);
  }

  createApi() {
    const self = this;
    const { peer } = this;
    const messages = Object.entries(SEVERITIES).map(([name, severity]) => [name, (message, ...rest) => this.showMessage(severity, message, rest)]);
    const askPath = async ({ title, defaultUri, openLabel, saveLabel } = {}) => {
      const file = await this.inputBox({ title: title ?? openLabel ?? saveLabel, value: defaultUri?.fsPath ?? this.workspace.api.rootPath ?? '' });
      return file ? Uri.file(file) : undefined;
    };
    return {
      get activeTextEditor() {
        return self.active;
      },
      get visibleTextEditors() {
        return [...self.editors];
      },
      get terminals() {
        return [...self.terminals];
      },
      get activeTerminal() {
        return self.terminals.at(-1);
      },
      get activeColorTheme() {
        return self.theme;
      },
      visibleNotebookEditors: [],
      activeNotebookEditor: undefined,
      state: Object.freeze({ focused: true, active: true }),
      tabGroups: {
        get all() {
          const tabs = self.tabs();
          return tabs.length ? [tabs[0].group] : [{ isActive: true, viewColumn: 1, activeTab: undefined, tabs: [] }];
        },
        get activeTabGroup() {
          const [group] = this.all;
          return { ...group, activeTab: group.tabs.find((tab) => tab.isActive) };
        },
        onDidChangeTabs: this.events.Tabs.event,
        onDidChangeTabGroups: this.events.TabGroups.event,
        close: async () => false,
      },
      ...Object.fromEntries(messages),
      showQuickPick: (items, options, token) => this.quickPick(items, options, token),
      showInputBox: (options) => this.inputBox(options),
      showOpenDialog: async (options) => {
        const uri = await askPath(options);
        return uri && [uri];
      },
      showSaveDialog: askPath,
      showWorkspaceFolderPick: async () => this.workspace.folders?.[0],
      showTextDocument: (what, columnOrOptions, preserveFocus) => this.showDocument(what, columnOrOptions, preserveFocus),
      createQuickPick: () => this.createPick(true),
      createInputBox: () => this.createPick(false),
      createOutputChannel: (name, options) => this.outputChannel(name, options),
      createStatusBarItem: (first, second, third) => (typeof first === 'string' ? this.statusBarItem(first, second, third) : this.statusBarItem(undefined, first, second)),
      setStatusBarMessage: (text, until) => {
        const item = this.statusBarItem(undefined, 1, -1000);
        item.text = text;
        item.show();
        if (typeof until === 'number') setTimeout(item.hide, until).unref();
        else until?.then?.(item.hide, item.hide);
        return new Disposable(item.hide);
      },
      withProgress: (options, task) => this.withProgress(options, task),
      withScmProgress: (task) => this.withProgress({}, task),
      createTextEditorDecorationType: (options) => {
        const type = this.nextId++;
        peer.notify('valcode/decorationType', { type, options: { ...shownDecoration(options), wholeLine: Boolean(options.isWholeLine), rulerLane: options.overviewRulerLane ?? 0, rangeBehavior: options.rangeBehavior ?? 0 } });
        return { key: String(type), dispose: () => peer.notify('valcode/decorationType', { type }) };
      },
      createTerminal: (...args) => this.createTerminal(...args),
      onDidChangeActiveTextEditor: this.events.ActiveTextEditor.event,
      onDidChangeVisibleTextEditors: this.events.VisibleTextEditors.event,
      onDidChangeTextEditorSelection: this.events.TextEditorSelection.event,
      onDidChangeTextEditorVisibleRanges: this.events.TextEditorVisibleRanges.event,
      onDidChangeTextEditorOptions: this.events.TextEditorOptions.event,
      onDidChangeTextEditorViewColumn: NEVER,
      onDidChangeActiveColorTheme: this.events.ColorTheme.event,
      onDidChangeWindowState: NEVER,
      onDidOpenTerminal: this.onDidOpenTerminal.event,
      onDidCloseTerminal: this.onDidCloseTerminal.event,
      onDidChangeActiveTerminal: this.events.ActiveTerminal.event,
      onDidChangeTerminalState: NEVER,
      onDidChangeTerminalShellIntegration: NEVER,
      onDidStartTerminalShellExecution: NEVER,
      onDidEndTerminalShellExecution: NEVER,
      onDidChangeActiveNotebookEditor: NEVER,
      onDidChangeVisibleNotebookEditors: NEVER,
      onDidChangeNotebookEditorSelection: NEVER,
      onDidChangeNotebookEditorVisibleRanges: NEVER,
    };
  }
}

/** Una observación, que no impide aceptar lo escrito. */
const isOnlyAdvice = (answer) => typeof answer === 'object' && answer?.severity < 3;

const shownItem = (item) =>
  typeof item === 'string' ? { label: item } : { label: item.label, description: item.description, detail: item.detail, picked: Boolean(item.picked), isSeparator: item.kind === -1 };

/** Lo que se sabe pintar de una decoración, siempre con textos: hay quien escribe `fontWeight: 700`. */
function shownDecoration({ dark = {}, light = {}, ...common }) {
  const text = (value) => (value === undefined || value === null || value === '' ? undefined : String(value));
  // Un color puede ser del tema o escrito a mano.
  const color = (value) => text(value?.id ?? value);
  const look = (options) => ({
    background: color(options.backgroundColor),
    foreground: color(options.color),
    border: text(options.border ?? options.borderStyle),
    borderColor: color(options.borderColor),
    borderWidth: text(options.borderWidth),
    textDecoration: text(options.textDecoration),
    fontStyle: text(options.fontStyle),
    fontWeight: text(options.fontWeight),
    opacity: text(options.opacity),
    text: text(options.contentText),
    margin: text(options.margin),
    before: options.before && look(options.before),
    after: options.after && look(options.after),
    borderRadius: text(options.borderRadius),
    icon: iconFile(options.gutterIconPath),
    iconSize: text(options.gutterIconSize),
    rulerColor: color(options.overviewRulerColor),
  });
  return { ...look(common), dark: look(dark), light: look(light) };
}

function sameSelections(editor, { selections }) {
  return (
    editor.selections.length === selections.length &&
    editor.selections.every(({ anchor, active }, index) => anchor.isEqual(from.position(selections[index].anchor)) && active.isEqual(from.position(selections[index].active)))
  );
}

module.exports = { Window };
