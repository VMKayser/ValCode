'use strict';
// El anfitrión de extensiones: corre en Termux y le da a cada extensión su módulo `vscode`.
const fs = require('node:fs');
const Module = require('node:module');
const path = require('node:path');
const { format } = require('node:util');
const { createApi } = require('./api');
const { Commands } = require('./commands');
const { Configuration } = require('./configuration');
const { Documents } = require('./documents');
const { CancellationTokenSource, onListenerError } = require('./events');
const { Extensions } = require('./extensions');
const { Languages } = require('./languages');
const { Peer } = require('./rpc');
const { Window } = require('./window');
const { Workspace } = require('./workspace');
const { unpack } = require('./zip');

const LOG = 'Extension Host';

function start(input, output, quit) {
  const peer = new Peer(input, output);
  peer.newCancellation = () => new CancellationTokenSource();
  const write = (text) => peer.notify('valcode/output', { channel: LOG, text: `${text}\n` });
  const log = (error, extension) => write(`${extension ? `[${extension.id}] ` : ''}${error?.stack ?? error}`);
  peer.onError = log;
  onListenerError(log);

  const documents = new Documents(peer);
  const configuration = new Configuration(peer);
  const commands = new Commands(peer);
  const languages = new Languages(peer, documents, commands, log);
  const workspace = new Workspace(peer, documents, configuration);
  const window = new Window(peer, documents, commands, workspace);
  const host = { peer, commands, languages, workspace, window, language: 'en', root: path.dirname(__dirname) };

  peer.onRequest('initialize', ({ initializationOptions: options }) => {
    host.language = options.language;
    host.extensions = new Extensions({ peer, configuration, workspace, documents, log, storage: options.storage, createApi: (extension) => createApi(extension, host) });
    configuration.set(options.settings ?? {});
    workspace.open(options.root);
    window.theme = { kind: options.themeKind ?? 2 };
    commands.beforeRun = (id) => host.extensions.activateBy(`onCommand:${id}`);
    return { capabilities: { textDocumentSync: 2 } };
  });

  /** Prepara las extensiones que falten de su `.vsix`, que llega en trozos, y las da por conocidas. */
  peer.onRequest('valcode/load', async ({ extensions }) => {
    const answers = [];
    for (const { id, folder, parts } of extensions) {
      try {
        if (parts?.length) {
          const draft = `${folder}.new`;
          fs.rmSync(draft, { recursive: true, force: true });
          await unpack(Buffer.concat(parts.map((part) => fs.readFileSync(part))), draft);
          fs.rmSync(folder, { recursive: true, force: true });
          fs.renameSync(draft, folder);
          for (const part of parts) fs.rmSync(part, { force: true });
        }
        if (!fs.existsSync(path.join(folder, 'package.json'))) answers.push({ id, isMissing: true });
        else if (!host.extensions.get(id)) host.extensions.add(folder);
      } catch (error) {
        log(error);
        answers.push({ id, error: String(error.message ?? error) });
      }
    }
    return answers;
  });
  peer.onNotification('valcode/start', () => host.extensions.start());
  peer.onRequest('shutdown', () => host.extensions?.stop());
  peer.onNotification('exit', quit);

  const load = Module._load;
  Module._load = function loadWithApi(request, parent, ...rest) {
    if (request !== 'vscode') return load.call(this, request, parent, ...rest);
    const extension = host.extensions?.ownerOf(parent?.filename);
    if (!extension) throw new Error('Only an extension can use the vscode module');
    return extension.api;
  };
  return { host, log, write };
}

/** En el proceso de verdad, por la salida estándar solo pueden ir mensajes. */
function takeOver() {
  const output = fs.createWriteStream('', { fd: 1 });
  Object.defineProperty(process, 'stdout', { value: process.stderr });
  const quit = process.exit.bind(process, 0);
  const { log, write } = start(process.stdin, output, quit);
  for (const level of ['log', 'info', 'warn', 'error', 'debug', 'trace']) console[level] = (...args) => write(format(...args));
  process.stdin.on('end', quit);
  // Una extensión que falla, o que quiere cerrar el proceso, no se lleva a las demás.
  process.on('uncaughtException', (error) => log(error));
  process.on('unhandledRejection', (error) => log(error));
  process.exit = (code) => log(new Error(`An extension tried to exit with code ${code}`));
}

if (require.main === module) takeOver();

module.exports = { start };
