'use strict';
const assert = require('node:assert/strict');
const { test } = require('node:test');
const { Document } = require('../src/documents');
const { Position, Range } = require('../src/types');
const { Uri } = require('../src/uri');

const open = (text) => new Document(Uri.file('/w/a.txt'), 'plaintext', 1, text);

test('offsets and positions agree on every character, whatever the line ending', () => {
  for (const text of ['', 'a', 'uno\ndos\n', 'uno\r\ndos\r\n\r\ntres', '🦀 ñ\n\n']) {
    const document = open(text);
    assert.equal(document.getText(), text);
    for (let line = 0; line < document.lines.length; line++) {
      for (let character = 0; character <= document.lines[line].length; character++) {
        const at = new Position(line, character);
        assert.deepEqual(document.positionAt(document.offsetAt(at)), at);
      }
    }
  }
});

test('incremental changes leave the same text as editing the string', () => {
  let text = 'const a = 1;\nlet b = 2;\n\nreturn a + b;\n';
  const document = open(text);
  const edits = [
    [new Range(0, 6, 0, 7), 'total'],
    [new Range(1, 0, 3, 0), ''],
    [new Range(0, 0, 0, 0), '// uno\n// dos\n'],
    [new Range(2, 5, 2, 5), '\n'],
    [new Range(9, 0, 99, 99), 'fin'],
  ];
  edits.forEach(([range, inserted], index) => {
    const [from, to] = [document.offsetAt(range.start), document.offsetAt(range.end)];
    text = text.slice(0, from) + inserted + text.slice(to);
    const [change] = document.change([{ range, text: inserted }], index + 2);
    assert.equal(document.getText(), text);
    assert.deepEqual([change.rangeOffset, change.rangeLength], [from, to - from]);
  });
  document.change([{ text: 'nuevo\r\n' }], 9);
  assert.deepEqual([document.getText(), document.version, document.api.eol], ['nuevo\r\n', 9, 2]);
});

test('finds the word around a position, with any pattern', () => {
  const { api } = open('foo.bar-baz  $x_1');
  const wordAt = (character, pattern) => {
    const range = api.getWordRangeAtPosition(new Position(0, character), pattern);
    return range && api.getText(range);
  };
  assert.deepEqual([wordAt(0), wordAt(3), wordAt(5), wordAt(12), wordAt(14)], ['foo', 'foo', 'bar', undefined, '$x_1']);
  assert.equal(wordAt(5, /[\w-]+/), 'bar-baz');
});

test('describes each line', () => {
  const { api } = open('  a\n   ');
  assert.deepEqual([api.lineAt(0).firstNonWhitespaceCharacterIndex, api.lineAt(0).isEmptyOrWhitespace], [2, false]);
  assert.equal(api.lineAt(new Position(1, 0)).isEmptyOrWhitespace, true);
  assert.deepEqual(api.lineAt(0).rangeIncludingLineBreak, new Range(0, 0, 1, 0));
  assert.throws(() => api.lineAt(2));
});

test('a whole new text is told as just what was typed', () => {
  const document = new Document(Uri.file('/w/a.html'), 'html', 1, '<b>\r\n😀 hi\r\n', () => undefined);
  const [typed] = document.change([{ text: '<b></b>\r\n😀 hi\r\n' }], 2);
  assert.deepEqual([typed.rangeOffset, typed.rangeLength, typed.text], [3, 0, '</b>']);
  // Ni las parejas ni los finales de línea se parten por la mitad.
  const [smile] = document.change([{ text: '<b></b>\r\n😁 hi\r\n' }], 3);
  assert.deepEqual([smile.range.start.character, smile.range.end.character, smile.text], [0, 2, '😁']);
  assert.equal(document.getText(), '<b></b>\r\n😁 hi\r\n');
  assert.deepEqual(document.change([{ text: document.getText() }], 4), []);
  const [all] = document.change([{ text: 'a\nb' }], 5);
  assert.deepEqual([all.rangeOffset, all.text, document.getText(), document.eol], [0, 'a\nb', 'a\nb', '\n']);
});
