'use strict';
const assert = require('node:assert/strict');
const { test } = require('node:test');
const { Configuration } = require('../src/configuration');

const fakePeer = () => ({ handlers: {}, sent: [], onNotification(method, handler) { this.handlers[method] = handler; }, async request(...call) { this.sent.push(call); } });

test('the project wins over the person, and both over the defaults', () => {
  const configuration = new Configuration(fakePeer());
  configuration.addDefaults({ contributes: { configuration: { properties: { 'x.level': { default: 1 }, 'x.list': { type: 'array' }, 'x.deep': { default: { a: 1, b: 1 } } } } } });
  configuration.set({ defaults: { 'editor.tabSize': 4 }, user: { 'x.level': 2, 'x.deep': { b: 2 }, '[python]': { 'editor.tabSize': 8 } }, workspace: { 'x.level': 3 } });
  const x = configuration.get('x');
  assert.deepEqual([x.get('level'), x.level, x.get('list'), x.get('deep'), x.get('nope', 'z'), x.has('nope')], [3, 3, [], { a: 1, b: 2 }, 'z', false]);
  assert.deepEqual(x.inspect('level'), { key: 'x.level', defaultValue: 1, globalValue: 2, workspaceValue: 3 });
  assert.equal(configuration.get('editor', { languageId: 'python' }).get('tabSize'), 8);
  assert.equal(configuration.get('editor').get('tabSize'), 4);
  assert.equal(configuration.get().get('x.level'), 3);
});

test('what an extension does to a value does not reach the others', () => {
  const configuration = new Configuration(fakePeer());
  configuration.set({ user: { 'x.list': [1] } });
  configuration.get('x').get('list').push(2);
  configuration.get('x').list.push(3);
  assert.deepEqual(configuration.get('x').get('list'), [1]);
});

test('says which settings changed, and only if something did', () => {
  const peer = fakePeer();
  const configuration = new Configuration(peer);
  configuration.set({ user: { 'x.a': 1, 'y.b': 1 } });
  const heard = [];
  configuration.onDidChange.event((event) => heard.push(['x', 'x.a', 'y', 'editor'].map((section) => event.affectsConfiguration(section))));
  peer.handlers['workspace/didChangeConfiguration']({ settings: { user: { 'x.a': 1, 'y.b': 1 } } });
  peer.handlers['workspace/didChangeConfiguration']({ settings: { user: { 'x.a': 2, 'y.b': 1 } } });
  assert.deepEqual(heard, [[true, true, false, false]]);
});
