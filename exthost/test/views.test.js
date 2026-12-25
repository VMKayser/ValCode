'use strict';
const assert = require('node:assert/strict');
const path = require('node:path');
const { test } = require('node:test');
const { Core } = require('./core');

const BEDS = 'garden.beds';

async function garden(t) {
  const core = new Core(t);
  await core.start(['garden'], { root: '/w' });
  const shown = {
    core,
    event: (what, id = BEDS) => core.peer.notify('valcode/viewEvent', { id, ...what }),
    next: (key, id = BEDS) => core.next('valcode/view', (params) => params.id === id && key in params),
    rows: async (is = () => true) => (await core.next('valcode/view', ({ id, rows }) => id === BEDS && rows && is(rows))).rows,
    said: async () => (await core.next('valcode/output', ({ channel }) => channel === 'Garden')).text.trimEnd(),
    run: (command, ...args) => core.peer.request('workspace/executeCommand', { command, arguments: args }),
  };
  return shown;
}

const outline = (rows) => rows.map(({ depth, label, isOpen }) => `${'-'.repeat(depth)}${label}${isOpen === undefined ? '' : isOpen ? ' v' : ' >'}`);
const OPEN = ['roses v', '-red', '-white', 'herbs >', 'a.txt'];

test('a view starts its extension when it is seen, and tells what to draw', async (t) => {
  const { core, event, next, rows } = await garden(t);
  assert.equal(core.heard.some(({ method }) => method === 'valcode/extension'), false);
  event({ visible: true });
  assert.deepEqual((await next('create')).create, { collapses: true });
  assert.deepEqual((await next('badge')).badge, { value: 2, tooltip: 'thirsty' });
  assert.equal((await next('message')).message, 'see Beds');
  const all = await rows(({ length }) => length === 5);
  assert.deepEqual(outline(all), OPEN);
  const icon = path.join(__dirname, 'garden/icon.svg');
  assert.deepEqual(all[0], { handle: '0/roses', depth: 0, label: 'roses', highlights: [], icon: { light: icon, dark: icon }, isOpen: true, runs: false, context: 'bed', check: false });
  assert.deepEqual(all[1], { handle: '0/roses/red', depth: 1, label: 'red', highlights: [0, 1], icon: { name: 'heart', color: 'charts.red' }, runs: false, context: 'flower', check: false });
  assert.deepEqual(all[4], { handle: '0/a.txt', depth: 0, label: 'a.txt', description: 'src', icon: { kind: 'file', of: 'a.txt' }, uri: 'file:///w/src/a.txt', runs: true });
});

test('what opens, closes and changes in a tree keeps the rest as it was', async (t) => {
  const { event, rows, said, run } = await garden(t);
  event({ visible: true });
  await rows(({ length }) => length === 5);
  event({ close: '0/roses' });
  assert.deepEqual(outline(await rows()), ['roses >', 'herbs >', 'a.txt']);
  event({ open: '0/herbs' });
  assert.deepEqual(outline(await rows(({ length }) => length === 4)), ['roses >', 'herbs v', '-mint', 'a.txt']);
  assert.deepEqual([await said(), await said()], ['close roses', 'open herbs']);

  await run('garden.sow');
  const grown = await rows(({ length }) => length === 5);
  assert.deepEqual(outline(grown), ['roses >', 'herbs v', '-mint', '-sage', 'a.txt']);
  assert.equal(grown[1].description, '3 €');

  // Escondida no trabaja: se entera de todo al volver.
  event({ visible: false });
  assert.equal(await said(), 'visible false');
  await run('garden.pull');
  event({ visible: true });
  assert.deepEqual(outline(await rows()), ['herbs v', '-mint', '-sage', 'a.txt']);
  event({ collapseAll: true });
  assert.deepEqual(outline(await rows()), ['herbs >', 'a.txt']);
});

test('a row runs its command and gives itself to the ones in its menu', async (t) => {
  const { core, event, rows, said, run } = await garden(t);
  event({ visible: true });
  await rows(({ length }) => length === 5);
  await run('garden.water', { $item: [BEDS, '0/roses/white'] });
  assert.equal(await said(), 'water white');
  await run('_valcode.openItem', BEDS, '0/a.txt');
  const { command, arguments: args } = await core.next('valcode/executeCommand');
  assert.deepEqual([command, args[0].path], ['vscode.open', '/w/src/a.txt']);
  event({ selected: ['0/roses/red'] });
  assert.equal(await said(), 'selected red');
});

test('checking a row checks what hangs from it, and what it hangs from', async (t) => {
  const { event, rows, said } = await garden(t);
  event({ visible: true });
  await rows(({ length }) => length === 5);
  const checked = async () => (await rows()).filter(({ check }) => check).map(({ label }) => label);
  event({ check: { handle: '0/roses', isOn: true } });
  assert.deepEqual(await checked(), ['roses', 'red', 'white']);
  assert.equal(await said(), 'checked roses=1,red=1,white=1');
  event({ check: { handle: '0/roses/red', isOn: false } });
  assert.deepEqual(await checked(), ['white']);
  assert.equal(await said(), 'checked red=0,roses=0');
});

test('an element can be shown before anybody has seen the view', async (t) => {
  const { next, rows, run } = await garden(t);
  await run('garden.show');
  assert.deepEqual((await next('reveal')).reveal, { handle: '0/herbs/mint', select: true, focus: true });
  assert.deepEqual(outline(await rows()), ['roses v', '-red', '-white', 'herbs v', '-mint', 'a.txt']);
});

test('a view can be a web page, drawn when it is first seen', async (t) => {
  const { core, event, next, said } = await garden(t);
  const PAGE = 'garden.page';
  event({ visible: true }, PAGE);
  const { page } = (await next('create', PAGE)).create;
  const created = await core.next('valcode/webview', ({ id, create }) => id === page && create);
  const { roots, ...options } = created.create.options;
  assert.deepEqual([created.create.owner, created.create.viewType, created.create.inView, options], ['test.garden', PAGE, true, { scripts: false, keeps: false, commands: false }]);
  assert.equal((await core.next('valcode/webview', ({ options: next }) => next)).options.scripts, true);
  assert.equal((await core.next('valcode/webview', ({ html }) => html)).html, '<p>almanac</p>');
  assert.equal((await next('description', PAGE)).description, 'today');

  const tell = (message) => core.peer.notify('valcode/webviewEvent', { id: page, message });
  tell('hi');
  assert.equal((await core.next('valcode/webview', (params) => 'message' in params)).message, 'hi');
  assert.equal(await said(), 'garden.page hi true');
  event({ visible: false }, PAGE);
  assert.equal(await said(), 'page false');
  tell('late');
  assert.equal(await said(), 'garden.page late false');
  event({ visible: true }, PAGE);
  assert.equal(await said(), 'page true');
});
