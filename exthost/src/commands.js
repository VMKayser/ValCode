'use strict';
const { Disposable } = require('./events');

/** Con más pendientes que estas ya nadie va a pulsar las primeras. */
const MAX_REMEMBERED = 2000;
/** La orden con que el núcleo devuelve una de las que recibió con sus argumentos guardados aquí. */
const REMEMBERED = '_valcode.remembered';

class Commands {
  constructor(peer) {
    this.peer = peer;
    this.registered = new Map();
    /** Órdenes con argumentos que no caben en un mensaje: el núcleo solo ve su número. */
    this.remembered = new Map();
    this.nextId = 1;
    /** Arranca lo que haga falta para que la orden exista. */
    this.beforeRun = async () => {};
    peer.onRequest('workspace/executeCommand', ({ command, arguments: args }) => this.run(command, args ?? []));

    this.api = {
      registerCommand: (id, handler, thisArg) => this.register(id, handler, thisArg),
      registerTextEditorCommand: (id, handler, thisArg) =>
        this.register(id, (...args) => {
          const editor = this.activeEditor?.();
          if (!editor) return undefined;
          // Lo que escriba con ese `edit` se aplica junto, cuando la orden termina.
          return editor.edit((edit) => handler.call(thisArg, editor, edit, ...args));
        }),
      executeCommand: (id, ...args) => this.run(id, args),
      getCommands: async (filterInternal) => {
        const all = [...this.registered.keys(), ...((await this.peer.request('valcode/commands')) ?? [])];
        return [...new Set(all)].filter((id) => !filterInternal || !id.startsWith('_'));
      },
    };
  }

  register(id, handler, thisArg) {
    if (this.registered.has(id)) throw new Error(`command '${id}' already exists`);
    this.registered.set(id, (...args) => handler.apply(thisArg, args));
    return new Disposable(() => this.registered.delete(id));
  }

  async run(id, args) {
    // Para mostrar u ocultar menús según el caso; de eso no hay nada que esperar.
    if (id === 'setContext') return undefined;
    if (id === REMEMBERED) {
      const command = this.remembered.get(args[0]);
      return command && this.run(command.command, command.arguments ?? []);
    }
    if (!this.registered.has(id)) await this.beforeRun(id);
    const handler = this.registered.get(id);
    if (handler) return handler(...args);
    return this.peer.request('valcode/executeCommand', { command: id, arguments: args });
  }

  /** Una orden que se enseña en la interfaz, sin sacar de aquí sus argumentos. */
  remember(command) {
    if (!command) return undefined;
    if (typeof command === 'string') return { title: '', command };
    if (!command.arguments?.length) return { title: command.title ?? '', command: command.command };
    const id = this.nextId++;
    this.remembered.set(id, command);
    if (this.remembered.size > MAX_REMEMBERED) this.remembered.delete(this.remembered.keys().next().value);
    return { title: command.title ?? '', command: REMEMBERED, arguments: [id] };
  }
}

module.exports = { Commands, REMEMBERED };
