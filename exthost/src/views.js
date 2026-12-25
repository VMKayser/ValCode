'use strict';
const path = require('node:path');
const { Disposable, EventEmitter } = require('./events');
const { shownIcon } = require('./webviews');

/** La orden que ejecuta la de una fila, que puede llevar argumentos que no salen de aquí. */
const OPEN_ITEM = '_valcode.openItem';

const nameOf = ({ label, resourceUri }) => (typeof label === 'object' && label ? (label.label ?? label.value) : label) ?? (resourceUri ? path.posix.basename(resourceUri.path) : '');

const checkOf = ({ checkboxState: state }) => (state === undefined || state === null ? undefined : (state.state ?? state) === 1);

/** `File` y `Folder` no son dibujos: piden el del tema de iconos para ese nombre. */
function iconOf(item) {
  const { iconPath: icon, resourceUri, collapsibleState } = item;
  const kind = icon ? icon.id : resourceUri && (collapsibleState ? 'folder' : 'file');
  if (kind === 'file' || kind === 'folder') return { kind, of: resourceUri ? path.posix.basename(resourceUri.path) : nameOf(item) };
  const shown = shownIcon(icon);
  return shown?.name && icon.color ? { ...shown, color: icon.color.id } : shown;
}

/** Una vista en árbol. Aquí se sabe qué hay desplegado; fuera solo se ven las filas que salen de ello. */
class Tree {
  constructor(views, extension, id, { treeDataProvider, manageCheckboxStateManually = false, showCollapseAll = false }) {
    Object.assign(this, { views, extension, id, provider: treeDataProvider, isManual: manageCheckboxStateManually });
    this.root = { handle: '', isOpen: true, turn: 0 };
    this.selection = [];
    this.isVisible = views.visible.has(id);
    this.on = Object.fromEntries(['Expand', 'Collapse', 'Selection', 'Visibility', 'Checkbox', 'Active'].map((name) => [name, new EventEmitter()]));
    this.listening = treeDataProvider.onDidChangeTreeData?.((changed) => this.refresh(changed));
    this.tell({ create: { collapses: showCollapseAll } });
    if (this.isVisible) this.load(this.root);
  }

  tell(change) {
    if (!this.isClosed) this.views.peer.notify('valcode/view', { id: this.id, ...change });
  }

  close() {
    if (this.isClosed) return;
    this.tell({ close: true });
    this.isClosed = true;
    this.listening?.dispose();
  }

  // Los elementos.

  /** Vuelve a pedir lo que cuelga de [node]. Lo que ya se veía sigue a la vista hasta que llega lo nuevo. */
  load(node) {
    node.loading = this.fetch(node);
    return node.loading;
  }

  async fetch(node) {
    const turn = ++node.turn;
    node.isStale = false;
    const { provider } = this;
    let elements = [];
    let items = [];
    try {
      const found = [...((await provider.getChildren(node.element)) ?? [])];
      items = await Promise.all(found.map((element) => provider.getTreeItem(element)));
      elements = found;
    } catch (error) {
      this.views.log(error, this.extension);
    }
    if (this.isClosed) return undefined;
    if (node.turn !== turn) return node.loading;
    if (!this.has(node)) return undefined;
    this.adopt(node, elements, items);
    this.show();
    for (const child of node.children) if (child.isOpen) this.load(child);
    return undefined;
  }

  adopt(parent, elements, items) {
    const before = new Map((parent.children ?? []).map((child) => [child.handle, child]));
    const used = new Set();
    parent.children = elements.map((element, index) => {
      const item = items[index];
      const base = handleOf(parent, item);
      let handle = base;
      for (let copy = 1; used.has(handle); copy++) handle = `${base}#${copy}`;
      used.add(handle);
      const known = before.get(handle);
      const node = known ?? { handle, parent, turn: 0 };
      // Lo que la persona abrió o cerró se respeta mientras siga siendo el mismo.
      if (!known?.item.collapsibleState) node.isOpen = item.collapsibleState === 2;
      if (!item.collapsibleState) node.isOpen = false;
      return Object.assign(node, { element, item, check: checkOf(item), isStale: true });
    });
    this.index = undefined;
  }

  has(node) {
    return node === this.root || (Boolean(node.parent.children?.includes(node)) && this.has(node.parent));
  }

  indexed() {
    if (this.index) return this.index;
    this.index = { byHandle: new Map(), byElement: new Map() };
    const note = (node) => {
      this.index.byHandle.set(node.handle, node);
      this.index.byElement.set(node.element, node);
      node.children?.forEach(note);
    };
    this.root.children?.forEach(note);
    return this.index;
  }

  find(handle) {
    return this.indexed().byHandle.get(handle);
  }

  refresh(changed) {
    if (!this.isVisible) {
      this.root.isStale = true;
      return;
    }
    const nodes = [changed].flat().map((element) => (element === undefined || element === null ? this.root : this.indexed().byElement.get(element)));
    if (nodes.includes(this.root)) this.load(this.root);
    else for (const node of new Set(nodes.filter(Boolean))) this.renew(node);
  }

  /** Cambió uno: su fila y lo que cuelga de ella. */
  async renew(node) {
    try {
      const item = await this.provider.getTreeItem(node.element);
      if (this.isClosed || !this.has(node)) return;
      if (!node.item.collapsibleState) node.isOpen = item.collapsibleState === 2;
      if (!item.collapsibleState) node.isOpen = false;
      Object.assign(node, { item, check: checkOf(item), isStale: true });
    } catch (error) {
      this.views.log(error, this.extension);
    }
    this.show();
    if (node.isOpen) this.load(node);
  }

  // Lo que se ve.

  show() {
    if (this.sending) return;
    this.sending = setImmediate(() => {
      this.sending = undefined;
      const rows = [];
      const walk = (nodes, depth) => {
        for (const node of nodes) {
          rows.push(this.row(node, depth));
          if (node.isOpen && node.children) walk(node.children, depth + 1);
        }
      };
      walk(this.root.children ?? [], 0);
      // Muchas avisan de que todo cambió sin que cambie nada.
      const told = JSON.stringify(rows);
      if (told === this.told) return;
      this.told = told;
      this.tell({ rows });
    });
  }

  row({ handle, item, isOpen, check }, depth) {
    const { label, description, resourceUri, contextValue, command, accessibilityInformation } = item;
    const inProject = () => this.views.workspace.api.asRelativePath(path.posix.dirname(resourceUri.path), false);
    return {
      handle,
      depth,
      label: String(nameOf(item)),
      highlights: label?.highlights?.flat(),
      description: description === true ? (resourceUri ? inProject() : undefined) : description || undefined,
      icon: iconOf(item),
      uri: resourceUri?.toString(),
      isOpen: item.collapsibleState ? isOpen : undefined,
      runs: Boolean(command),
      context: contextValue,
      check,
      spoken: accessibilityInformation?.label,
    };
  }

  // Lo que hace la persona.

  happened({ visible, open, close, selected, check, collapseAll }) {
    if (visible !== undefined && visible !== this.isVisible) {
      this.isVisible = visible;
      if (visible && (!this.root.children || this.root.isStale)) this.load(this.root);
      this.on.Visibility.fire({ visible });
    }
    const node = this.find(open ?? close ?? check?.handle);
    if (node && check) this.check(node, check.isOn);
    else if (node) this.fold(node, open !== undefined);
    if (selected) {
      this.selection = selected.map((handle) => this.find(handle)?.element).filter((element) => element !== undefined);
      this.on.Selection.fire({ selection: this.selection });
      this.on.Active.fire({ activeItem: this.selection[0] });
    }
    if (collapseAll) {
      for (const each of this.indexed().byHandle.values()) each.isOpen = false;
      this.show();
    }
  }

  fold(node, isOpen) {
    if (node.isOpen === isOpen || !node.item.collapsibleState) return;
    node.isOpen = isOpen;
    this.show();
    if (isOpen && (!node.children || node.isStale)) this.load(node);
    this.on[isOpen ? 'Expand' : 'Collapse'].fire({ element: node.element });
  }

  /** Marcar una fila marca las que cuelgan de ella, y las de arriba según queden todas. */
  check(node, isOn) {
    const changed = new Map();
    const mark = (each, value) => {
      if (each.check === undefined || each.check === value) return;
      each.check = value;
      changed.set(each.element, value ? 1 : 0);
    };
    const markDown = (each) => {
      mark(each, isOn);
      each.children?.forEach(markDown);
    };
    if (this.isManual) mark(node, isOn);
    else {
      markDown(node);
      for (let up = node.parent; up !== this.root; up = up.parent) mark(up, up.children.every(({ check }) => check !== false));
    }
    this.show();
    if (changed.size) this.on.Checkbox.fire({ items: [...changed] });
  }

  /** El sitio de un elemento que quizá no se ha cargado: se llega a él desde sus padres. */
  async locate(element) {
    const { root, provider } = this;
    if (!root.children || root.isStale) await this.load(root);
    const known = this.indexed().byElement.get(element);
    if (known) return known;
    if (!provider.getParent) throw new Error("Required registered TreeDataProvider to implement 'getParent' method to access 'reveal' method");
    const above = await provider.getParent(element);
    const parent = above === undefined || above === null ? root : await this.locate(above);
    if (!parent) return undefined;
    if (!parent.children || parent.isStale) await this.load(parent);
    const item = await provider.getTreeItem(element);
    return this.indexed().byElement.get(element) ?? this.find(handleOf(parent, item));
  }

  async reveal(element, { select = true, focus = false, expand = false } = {}) {
    if (element === undefined) return this.tell({ reveal: { focus } });
    const node = await this.locate(element);
    if (!node) throw new Error(`Could not find the element in the view '${this.id}'`);
    for (let up = node.parent; up !== this.root; up = up.parent) up.isOpen = true;
    const unfold = async (each, levels) => {
      if (!levels || !each.item.collapsibleState) return;
      each.isOpen = true;
      if (!each.children || each.isStale) await this.load(each);
      await Promise.all(each.children.map((child) => unfold(child, levels - 1)));
    };
    await unfold(node, Math.min(Number(expand), 3));
    this.show();
    // Detrás de las filas, que salen en el próximo turno.
    setImmediate(() => this.tell({ reveal: { handle: node.handle, select, focus } }));
    return undefined;
  }

  /** Lo que recibe la extensión. */
  createApi(name) {
    const tree = this;
    const { on } = tree;
    const state = { title: name, description: undefined, message: undefined, badge: undefined };
    const api = {
      get visible() {
        return tree.isVisible;
      },
      get selection() {
        return tree.selection;
      },
      get activeItem() {
        return tree.selection[0];
      },
      reveal: (element, options) => tree.reveal(element, options),
      dispose: () => tree.close(),
      onDidExpandElement: on.Expand.event,
      onDidCollapseElement: on.Collapse.event,
      onDidChangeSelection: on.Selection.event,
      onDidChangeActiveItem: on.Active.event,
      onDidChangeVisibility: on.Visibility.event,
      onDidChangeCheckboxState: on.Checkbox.event,
    };
    const shown = (value) => (value && typeof value === 'object' ? (value.badge ?? value.value) : value);
    for (const key of Object.keys(state)) {
      Object.defineProperty(api, key, {
        enumerable: true,
        get: () => state[key],
        set: (value) => {
          state[key] = value;
          tree.tell({ [key]: (key === 'badge' ? value : shown(value)) ?? null });
        },
      });
    }
    return api;
  }
}

/** Con `id` es siempre el mismo elemento, esté donde esté; sin él, el que se llame igual en el mismo sitio. */
const handleOf = (parent, item) => (item.id ? `1/${item.id}` : `${parent.handle || 0}/${nameOf(item)}`);

/** Las vistas de la barra lateral. */
class Views {
  constructor(peer, commands, workspace, log) {
    Object.assign(this, { peer, workspace, log });
    this.trees = new Map();
    /** Las que se ven, también si su extensión no ha arrancado todavía. */
    this.visible = new Set();
    /** Arranca a quien haga falta para que la vista tenga algo. */
    this.beforeShow = async () => {};
    peer.onNotification('valcode/viewEvent', ({ id, ...event }) => {
      if (event.visible) this.visible.add(id);
      else if (event.visible === false) this.visible.delete(id);
      this.trees.get(id)?.happened(event);
      if (event.visible) this.beforeShow(id);
    });
    commands.elementOf = (id, handle) => this.trees.get(id)?.find(handle)?.element;
    commands.register(OPEN_ITEM, (id, handle) => {
      const command = this.trees.get(id)?.find(handle)?.item.command;
      return command && commands.run(command.command, command.arguments ?? []);
    });
  }

  create(extension, id, options) {
    if (!options?.treeDataProvider) throw new Error('Options with treeDataProvider is mandatory');
    this.trees.get(id)?.close();
    const tree = new Tree(this, extension, id, options);
    this.trees.set(id, tree);
    return tree;
  }

  /** Lo que `vscode.window` tiene para [extension], además de lo de todas. */
  apiFor(extension) {
    const named = Object.values(extension.manifest.contributes?.views ?? {}).flat();
    return {
      createTreeView: (id, options) => this.create(extension, id, options).createApi(named.find((view) => view.id === id)?.name),
      registerTreeDataProvider: (id, treeDataProvider) => {
        const tree = this.create(extension, id, { treeDataProvider });
        return new Disposable(() => tree.close());
      },
    };
  }
}

module.exports = { Views };
