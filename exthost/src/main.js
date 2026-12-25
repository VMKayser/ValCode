'use strict';
// El anfitrión de extensiones: corre en Termux y le da a cada extensión su módulo `vscode`.
const fs = require('node:fs');
const path = require('node:path');
const { format, inspect } = require('node:util');
const { createApi } = require('./api');
const { Commands } = require('./commands');
const { Configuration } = require('./configuration');
const { Documents } = require('./documents');
const { CancellationTokenSource, onListenerError } = require('./events');
const { Extensions } = require('./extensions');
const { Languages } = require('./languages');
const { provideApi } = require('./loader');
const { Peer } = require('./rpc');
const { Views } = require('./views');
const { Webviews } = require('./webviews');
const { Window } = require('./window');
const { Workspace } = require('./workspace');
const { unpack } = require('./zip');

const LOG = 'Extension Host';
/** Lo que alguna extensión podría atender. Lo que atienden en cada documento se avisa con `valcode/features`. */
const CAPABILITIES = {
  textDocumentSync: 1,
  completionProvider: { resolveProvider: true },
  hoverProvider: true,
  definitionProvider: true,
  referencesProvider: true,
  documentHighlightProvider: true,
  documentSymbolProvider: true,
  documentFormattingProvider: true,
  renameProvider: { prepareProvider: true },
  codeActionProvider: { resolveProvider: true },
  signatureHelpProvider: {},
  codeLensProvider: { resolveProvider: true },
  inlayHintProvider: true,
  colorProvider: true,
  semanticTokensProvider: { full: true },
};

function start(input, output, quit) {
  const peer = new Peer(input, output);
  peer.newCancellation = () => new CancellationTokenSource();
  const write = (text) => peer.notify('valcode/output', { channel: LOG, text: `${text}\n` });
  const log = (error, extension) => write(`${extension ? `[${extension.id}] ` : ''}${inspect(error, { depth: 1 })}`);
  peer.onError = log;
  onListenerError(log);

  const documents = new Documents(peer);
  const configuration = new Configuration(peer);
  const commands = new Commands(peer);
  const languages = new Languages(peer, documents, commands, log);
  const workspace = new Workspace(peer, documents, configuration);
  const window = new Window(peer, documents, commands, workspace);
  const webviews = new Webviews(peer, workspace);
  const views = new Views(peer, commands, workspace, webviews, log);
  const host = { peer, commands, languages, workspace, window, webviews, views, language: 'en', root: path.dirname(__dirname) };

  peer.onRequest('initialize', ({ initializationOptions: options }) => {
    host.language = options.language;
    // De aquí sacan el idioma las extensiones de antes de `vscode.l10n`.
    process.env.VSCODE_NLS_CONFIG = JSON.stringify({ locale: options.language, availableLanguages: {} });
    host.extensions = new Extensions({ peer, configuration, workspace, documents, log, storage: options.storage, createApi: (extension) => createApi(extension, host) });
    if (options.languages) host.extensions.addLanguages(options.languages);
    configuration.set(options.settings ?? {});
    workspace.open(options.root);
    window.theme = { kind: options.themeKind ?? 2 };
    commands.beforeRun = (id) => host.extensions.activateBy(`onCommand:${id}`);
    views.beforeShow = (id) => host.extensions.activateBy(`onView:${id}`);
    return { capabilities: CAPABILITIES };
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
          forgetOthers(folder);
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

  provideApi((file) => host.extensions?.ownerOf(file));
  return { host, log, write };
}

/** Junto a una versión solo quedan las anteriores y los trozos de los que salió. */
function forgetOthers(folder) {
  const all = path.dirname(folder);
  for (const name of fs.readdirSync(all)) {
    if (/^v.+-\d+(\.new|\.part\d+)?$/.test(name) && name !== path.basename(folder)) fs.rmSync(path.join(all, name), { recursive: true, force: true });
  }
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
