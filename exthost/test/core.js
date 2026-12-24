'use strict';
// Hace de núcleo de ValCode en las pruebas.
const { spawn } = require('node:child_process');
const { once } = require('node:events');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { Peer } = require('../src/rpc');

const PATIENCE_MS = 5000;

class Core {
  constructor(t) {
    this.storage = fs.mkdtempSync(path.join(os.tmpdir(), 'exthost-'));
    this.child = spawn(process.execPath, [path.join(__dirname, '../src/main.js')], { stdio: ['pipe', 'pipe', 'inherit'] });
    this.peer = new Peer(this.child.stdout, this.child.stdin);
    this.heard = [];
    this.waiting = [];
    this.answers = { 'valcode/languageOf': () => 'plaintext' };
    const { notifications, requests } = this.peer;
    // Lo que no tiene respuesta preparada se anota igual.
    notifications.get = (method) => (params) => this.hear(method, params);
    requests.get = (method) => async (params) => {
      this.hear(method, params);
      return this.answers[method]?.(params);
    };
    t.after(() => {
      this.child.kill();
      fs.rmSync(this.storage, { recursive: true, force: true });
    });
  }

  hear(method, params) {
    this.heard.push({ method, params });
    this.waiting = this.waiting.filter((check) => !check());
  }

  /** El primer aviso o petición de ese tipo que cumpla `is`, haya llegado ya o no. */
  next(method, is = () => true) {
    return new Promise((resolve, reject) => {
      const check = () => {
        const index = this.heard.findIndex((each) => each.method === method && is(each.params));
        if (index < 0) return false;
        clearTimeout(timer);
        resolve(this.heard.splice(index, 1)[0].params);
        return true;
      };
      const timer = setTimeout(() => reject(new Error(`No ${method} in ${JSON.stringify(this.heard, null, 1).slice(0, 3000)}`)), PATIENCE_MS);
      if (!check()) this.waiting.push(check);
    });
  }

  async start(folders, { root, settings, languages, language = 'en' } = {}) {
    await this.peer.request('initialize', { initializationOptions: { root, settings, languages, language, storage: this.storage } });
    const extensions = folders.map((folder) => (typeof folder === 'string' ? { id: folder, folder: path.join(__dirname, folder) } : folder));
    const problems = await this.peer.request('valcode/load', { extensions });
    this.peer.notify('valcode/start');
    return problems;
  }

  open(uri, text, languageId = 'plaintext') {
    this.peer.notify('textDocument/didOpen', { textDocument: { uri, languageId, version: 1, text } });
  }

  show(uri, [line, character, endLine = line, endCharacter = character] = [0, 0]) {
    const selection = { anchor: { line, character }, active: { line: endLine, character: endCharacter } };
    const visibleRange = { start: { line: 0, character: 0 }, end: { line: 40, character: 0 } };
    this.peer.notify('valcode/editors', { visible: [{ uri, selections: [selection], visibleRange, tabSize: 4, insertSpaces: true }], active: 0 });
  }

  ask(method, uri, position, more) {
    return this.peer.request(method, { textDocument: { uri }, position, ...more });
  }

  async stop() {
    this.peer.notify('exit');
    return (await once(this.child, 'exit'))[0];
  }
}

module.exports = { Core };
