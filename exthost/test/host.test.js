'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { test } = require('node:test');
const { Core } = require('./core');

const URI = 'file:///w/a.txt';

test('an extension starts with its language and offers its features', async (t) => {
  const core = new Core(t);
  assert.deepEqual(await core.start(['sample']), []);
  core.open(URI, 'hey TODO\nend');
  assert.equal((await core.next('valcode/extension', ({ state }) => state !== 'activating')).state, 'active');

  const features = await core.next('valcode/features', ({ features }) => features.length > 0);
  assert.deepEqual([features.uri, features.features.sort(), features.completionTriggers], [URI, ['codeLens', 'completion', 'documentColor', 'documentHighlight', 'formatting', 'hover', 'inlayHint', 'semanticTokens'], ['.']]);

  const { diagnostics } = await core.next('textDocument/publishDiagnostics');
  assert.deepEqual(diagnostics, [{ range: { start: { line: 0, character: 4 }, end: { line: 0, character: 8 } }, message: 'left to do', severity: 2 }]);
  core.peer.notify('textDocument/didChange', { textDocument: { uri: URI, version: 2 }, contentChanges: [{ range: { start: { line: 0, character: 4 }, end: { line: 0, character: 8 } }, text: 'done' }] });
  assert.deepEqual((await core.next('textDocument/publishDiagnostics')).diagnostics, []);

  const status = await core.next('valcode/statusBar');
  assert.deepEqual([status.text, status.alignment, status.command], ['$(check) sample', 2, { title: '', command: 'sample.greet' }]);
  assert.deepEqual(await core.next('valcode/unsupported'), { id: 'test.sample', what: 'window.registerCustomEditorProvider' });
  assert.equal((await core.next('valcode/output', ({ channel }) => channel === 'Extension Host')).text, 'ready\n');
});

test('what was open before the extensions counts too, and nothing overtakes it', async (t) => {
  const core = new Core(t);
  core.answers['workspace/applyEdit'] = () => ({ applied: true });
  await core.peer.request('initialize', { initializationOptions: { language: 'en', storage: core.storage } });
  core.open(URI, 'one two');
  await core.peer.request('valcode/load', { extensions: [{ id: 'sample', folder: path.join(__dirname, 'sample') }] });
  core.peer.notify('valcode/start');
  await core.next('valcode/features', ({ features }) => features.includes('hover'));

  // Seguidos, en el mismo envío: la orden ya cuenta con lo seleccionado.
  core.child.stdin.cork();
  core.show(URI, [0, 4, 0, 7]);
  const done = core.peer.request('workspace/executeCommand', { command: 'sample.upper', arguments: [] });
  core.child.stdin.uncork();
  await done;
  const { edit } = await core.next('workspace/applyEdit');
  assert.equal(edit.documentChanges[0].edits[0].newText, 'TWO');
});

test('an extension tells where a name is, or that it does not know', async (t) => {
  const core = new Core(t);
  await core.start(['sample']);
  core.open(URI, 'one TODO\nTODO');
  await core.next('valcode/features', ({ features }) => features.includes('documentHighlight'));
  const ask = (line, character) => core.peer.request('textDocument/documentHighlight', { textDocument: { uri: URI }, position: { line, character } });
  const place = (line, start, kind) => ({ range: { start: { line, character: start }, end: { line, character: start + 4 } }, kind });
  assert.deepEqual(await ask(1, 2), [place(0, 4, 3), place(1, 0, 1)]);
  assert.equal(await ask(0, 0), null);
});

test('what goes above a line is detailed when it is seen, and can change', async (t) => {
  const core = new Core(t);
  await core.start(['sample']);
  core.open(URI, 'one\nTODO a\nTODO b');
  await core.next('valcode/features', ({ features }) => features.includes('codeLens'));
  await core.next('workspace/codeLens/refresh');
  const lenses = await core.ask('textDocument/codeLens', URI);
  assert.deepEqual(lenses.map(({ range, command }) => [range.start.line, command?.title]), [[1, undefined], [1, '2 tasks'], [2, undefined]]);
  await core.peer.request('workspace/executeCommand', lenses[1].command);
  const { places } = await core.next('valcode/showPlaces');
  assert.deepEqual(places.map(({ uri, range }) => [uri, range.start.line]), [[URI, 1], [URI, 2]]);
  const { command } = await core.peer.request('codeLens/resolve', lenses[2]);
  assert.equal(command.title, '$(check) Done');
  assert.equal(await core.peer.request('workspace/executeCommand', command), 2);
  await core.next('workspace/codeLens/refresh');
  assert.equal((await core.peer.request('codeLens/resolve', (await core.ask('textDocument/codeLens', URI))[0])).command.title, 'Undo');
});

test('what goes inside a line is asked for the part that is seen, and can change', async (t) => {
  const core = new Core(t);
  await core.start(['sample']);
  core.open(URI, 'one TODO\nTODO a\nTODO b');
  await core.next('valcode/features', ({ features }) => features.includes('inlayHint'));
  await core.next('workspace/inlayHint/refresh');
  const ask = (start, end) => core.peer.request('textDocument/inlayHint', { textDocument: { uri: URI }, range: { start: { line: start, character: 0 }, end: { line: end, character: 99 } } });
  const hint = (line, character, text) => ({ position: { line, character }, label: [{ value: ':' }, { value: text }], kind: 1, paddingLeft: true, paddingRight: false });
  assert.deepEqual(await ask(0, 1), [hint(0, 8, ' left'), hint(1, 4, ' left')]);
  await core.peer.request('workspace/executeCommand', { command: 'sample.done', arguments: [1] });
  await core.next('workspace/inlayHint/refresh');
  assert.deepEqual(await ask(2, 2), [hint(2, 4, ' done')]);
});

test('an extension says what each name is, with its own words', async (t) => {
  const core = new Core(t);
  await core.start(['sample']);
  core.open(URI, 'sal y\n2 sal');
  await core.next('valcode/features', ({ features }) => features.includes('semanticTokens'));
  await core.next('workspace/semanticTokens/refresh');
  const legend = { tokenTypes: ['amount', 'ingredient'], tokenModifiers: ['raw', 'expensive'] };
  assert.deepEqual(await core.ask('textDocument/semanticTokens/full', URI), { legend, data: [0, 0, 3, 1, 2, 1, 0, 1, 0, 0, 0, 2, 3, 1, 2] });
});

test('an extension finds the colors of a text', async (t) => {
  const core = new Core(t);
  await core.start(['sample']);
  core.open(URI, 'el rojo\ny cielo');
  await core.next('valcode/features', ({ features }) => features.includes('documentColor'));
  const at = (line, start, end) => ({ start: { line, character: start }, end: { line, character: end } });
  assert.deepEqual(await core.ask('textDocument/documentColor', URI), [
    { range: at(0, 3, 7), color: { red: 1, green: 0, blue: 0, alpha: 1 } },
    { range: at(1, 2, 7), color: { red: 0, green: 0.5, blue: 1, alpha: 0.5 } },
  ]);
  const forms = await core.ask('textDocument/colorPresentation', URI, undefined, { range: at(0, 3, 7), color: { red: 0, green: 0, blue: 1, alpha: 1 } });
  assert.deepEqual(forms.map(({ label, additionalTextEdits }) => [label, additionalTextEdits.length]), [['rojo no', 1], ['por su nombre', 0]]);
  assert.deepEqual(forms[1].textEdit, { range: at(0, 3, 7), newText: 'cielo' });
});

test('a panel shows its page, talks with it, and knows when it is seen', async (t) => {
  const core = new Core(t);
  await core.start(['sample']);
  core.open(URI, '');
  await core.next('valcode/extension', ({ state }) => state === 'active');
  const about = await core.peer.request('workspace/executeCommand', { command: 'sample.panel', arguments: [] });
  assert.deepEqual(about, ['sample.view', true, false]);
  const next = (key) => core.next('valcode/webview', (params) => key in params);
  const { id, create } = await next('create');
  const folder = path.join(__dirname, 'sample');
  assert.deepEqual(create, { owner: 'test.sample', viewType: 'sample.view', title: 'One', column: -2, preserveFocus: true, options: { scripts: true, keeps: false, commands: ['sample.greet'], roots: [folder] } });
  assert.deepEqual((await next('icon')).icon, { light: path.join(folder, 'icon.svg'), dark: path.join(folder, 'icon.svg') });
  const { html } = await next('html');
  assert.ok(html.includes(`href="https://file%2B.vscode-resource.vscode-cdn.net${folder}/package.json"`) && html.includes("'self' https://*.vscode-cdn.net"), html);
  assert.deepEqual(await next('title'), { id, title: 'Two' });

  const said = async () => (await core.next('valcode/output', ({ text }) => text.startsWith('panel: '))).text;
  const event = (what) => core.peer.notify('valcode/webviewEvent', { id, ...what });
  event({ message: { text: 'hi' } });
  assert.deepEqual((await next('message')).message, { again: 'hi' });
  assert.equal(await said(), 'panel: hi true\n');
  event({ shown: { visible: true, active: false, viewColumn: 2 } });
  assert.equal(await said(), 'panel: visible true active false in 2\n');
  event({ shown: { visible: false, active: false, viewColumn: 2 } });
  assert.equal(await said(), 'panel: visible false active false in 2\n');
  // Escondida ya no existe, y no hay a quién decírselo.
  event({ message: { text: 'late' } });
  assert.equal(await said(), 'panel: late false\n');
  event({ closed: true });
  assert.equal(await said(), 'panel: gone\n');
});

test('what is painted travels once, and compact', async (t) => {
  const core = new Core(t);
  await core.start(['sample']);
  core.open(URI, 'one two');
  core.show(URI);
  await core.peer.request('workspace/executeCommand', { command: 'sample.paint', arguments: [] });
  const [box, note] = [await core.next('valcode/decorationType'), await core.next('valcode/decorationType')];
  assert.deepEqual([box.options.background, box.options.fontWeight, box.options.wholeLine, note.options.rangeBehavior], ['rgba(255, 0, 0, 0.5)', '700', false, 1]);
  assert.deepEqual(box.options.before, { text: '→', margin: '0 1ch 0 0' });
  assert.deepEqual(note.options.after, { foreground: 'sample.note', margin: '0 0 0 1ch' });
  // Un icono escrito en su dirección acaba en un archivo, que es lo que se sabe leer.
  assert.equal(fs.readFileSync(note.options.icon, 'utf8'), '<svg fill="#f00"/>');
  assert.deepEqual([note.options.dark.icon, note.options.iconSize], ['/w/dark.png', 'contain']);
  const painted = core.heard.filter(({ method }) => method === 'valcode/decorations').map(({ params }) => params);
  assert.deepEqual(painted, [
    { uri: URI, type: box.type, ranges: [0, 4, 0, 7], own: {} },
    { uri: URI, type: note.type, ranges: [0, 4, 0, 7], own: { 0: { after: { text: 'nota' }, dark: {}, light: {} } } },
  ]);
});

test('extensions find how each language is written, as if VS Code had brought it', async (t) => {
  const core = new Core(t);
  const comments = { lineComment: '//' };
  await core.start(['sample'], { languages: [{ id: '../x', configuration: {} }, { id: 'javascript', extensions: ['.js'], configuration: { comments } }] });
  core.open(URI, '');
  await core.next('valcode/extension', ({ state }) => state === 'active');
  assert.deepEqual(await core.peer.request('workspace/executeCommand', { command: 'sample.comment', arguments: ['javascript'] }), comments);
});

test('a menu gives its command the file, and a command can say what to show', async (t) => {
  const core = new Core(t);
  await core.start(['sample']);
  const file = { $uri: 'file:///w/a%20b.txt' };
  assert.equal(await core.peer.request('workspace/executeCommand', { command: 'sample.mark', arguments: [file, [file]] }), '/w/a b.txt');
  assert.deepEqual(await core.next('valcode/context'), { key: 'sample.marked', value: { 'file:///w/a%20b.txt': 1 } });
});

test('answers what a language server would, even if one provider fails', async (t) => {
  const core = new Core(t);
  await core.start(['sample']);
  core.open(URI, 'one two');
  await core.next('valcode/features', ({ features }) => features.includes('hover'));

  const hover = await core.ask('textDocument/hover', URI, { line: 0, character: 5 });
  assert.equal(hover.contents.value, 'two');
  assert.match((await core.next('valcode/output', ({ text }) => text.includes('always fails'))).text, /Error: this one always fails/);

  const { items } = await core.ask('textDocument/completion', URI, { line: 0, character: 7 });
  const [hello, line] = items;
  // El proveedor general solo se usa donde no hay otro más concreto.
  assert.equal(items.length, 2);
  core.open('file:///w/b.md', '', 'markdown');
  assert.deepEqual((await core.ask('textDocument/completion', 'file:///w/b.md', { line: 0, character: 0 })).items.map(({ label }) => label), ['anywhere']);
  assert.deepEqual([hello.label, hello.kind, hello.insertTextFormat, hello.textEdit], ['hello', 15, 2, { range: { start: { line: 0, character: 4 }, end: { line: 0, character: 7 } }, newText: 'hello ${1:you}' }]);
  assert.deepEqual([line.label, line.insertTextFormat, line.textEdit.newText], ['line 0', 1, 'line 0']);
  assert.deepEqual((await core.peer.request('completionItem/resolve', hello)).documentation, { kind: 'markdown', value: '**more**' });

  // Sus argumentos no caben en un mensaje, y aun así le llegan enteros.
  core.answers['valcode/showMessage'] = () => 0;
  await core.peer.request('workspace/executeCommand', hello.command);
  assert.equal((await core.next('valcode/output', ({ channel }) => channel === 'Sample')).text, 'answer: 1 [object Map]\n');

  const edits = await core.ask('textDocument/formatting', URI, undefined, { options: { tabSize: 3, insertSpaces: true } });
  assert.deepEqual(edits, [{ range: { start: { line: 0, character: 0 }, end: { line: 0, character: 0 } }, newText: '   ' }]);
  assert.equal(await core.ask('textDocument/hover', 'file:///w/closed.txt', { line: 0, character: 0 }), null);
});

test('a command starts its extension, asks, and remembers', async (t) => {
  const core = new Core(t);
  await core.start(['sample'], { settings: { user: { 'sample.name': 'Ana' } } });
  const asked = [];
  core.answers['valcode/showMessage'] = (params) => asked.push(params);
  assert.equal(await core.peer.request('workspace/executeCommand', { command: 'sample.greet', arguments: [7] }), 1);
  assert.deepEqual(asked, [{ severity: 3, message: 'Hello Ana', modal: false, items: ['Yes', 'No'] }]);
  assert.equal((await core.next('valcode/output', ({ channel }) => channel === 'Sample')).text, 'answer: No 7\n');
  assert.equal(await core.peer.request('workspace/executeCommand', { command: 'sample.greet' }), 2);

  core.answers['valcode/executeCommand'] = ({ command, arguments: args }) => `${command}(${args})`;
  assert.equal(await core.peer.request('workspace/executeCommand', { command: 'editor.action.x', arguments: [1] }), 'editor.action.x(1)');
});

test('what is typed is checked at once, and only what is right is accepted', async (t) => {
  const core = new Core(t);
  await core.start(['sample']);
  const answer = core.peer.request('workspace/executeCommand', { command: 'sample.name' });
  const { id } = await core.next('valcode/pick', ({ prompt, problem }) => prompt === 'short' && !problem);
  const type = (value) => core.peer.notify('valcode/pickEvent', { id, value });
  const accept = () => core.peer.notify('valcode/pickEvent', { id, accepted: [] });
  type('a b');
  assert.equal((await core.next('valcode/pick', ({ problem }) => problem)).problem, 'no spaces');
  accept();
  type('abc');
  assert.equal((await core.next('valcode/pick', ({ value, problem }) => value === 'abc' && !problem)).prompt, 'Name');
  accept();
  await core.next('valcode/pickClosed');
  assert.equal(await answer, 'abc');

  const left = core.peer.request('workspace/executeCommand', { command: 'sample.name' });
  const again = await core.next('valcode/pick', ({ id: other }) => other !== id);
  core.peer.notify('valcode/pickEvent', { id: again.id, hidden: true });
  assert.equal((await left) ?? null, null);
});

test('a text command edits what is selected', async (t) => {
  const core = new Core(t);
  await core.start(['sample']);
  core.open(URI, 'one two');
  core.show(URI, [0, 4, 0, 7]);
  await core.next('valcode/features', ({ features }) => features.length > 0);
  core.answers['workspace/applyEdit'] = () => ({ applied: true });
  await core.peer.request('workspace/executeCommand', { command: 'sample.upper' });
  const { edit } = await core.next('workspace/applyEdit');
  assert.deepEqual(edit.documentChanges, [
    { textDocument: { uri: URI, version: 1 }, edits: [{ range: { start: { line: 0, character: 4 }, end: { line: 0, character: 7 } }, newText: 'TWO' }] },
  ]);
});

test('one that fails, or wants to quit, does not take the others with it', async (t) => {
  const core = new Core(t);
  await core.start(['broken', 'sample']);
  const failed = await core.next('valcode/extension', ({ state }) => state === 'failed');
  assert.deepEqual([failed.id, failed.error], ['test.broken', 'no way']);
  assert.match((await core.next('valcode/output', ({ text }) => text.includes('exit'))).text, /tried to exit with code 3/);
  core.open(URI, '');
  assert.equal((await core.next('valcode/extension', ({ state }) => state === 'active')).id, 'test.sample');
  assert.equal(await core.stop(), 0);
});

test('says which extensions it still has to be given', async (t) => {
  const core = new Core(t);
  assert.deepEqual(await core.start([{ id: 'x.y', folder: '/nowhere' }]), [{ id: 'x.y', isMissing: true }]);
});

test('an extension can be an ES module', async (t) => {
  const core = new Core(t);
  await core.start(['modern']);
  assert.equal((await core.next('valcode/extension', ({ state }) => state !== 'activating')).state, 'active');
  assert.equal((await core.next('valcode/statusBar')).text, 'x and {name}true');
});
