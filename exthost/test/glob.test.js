'use strict';
const assert = require('node:assert/strict');
const { test } = require('node:test');
const { matches } = require('../src/glob');
const { RelativePattern } = require('../src/types');

test('patterns choose the same files as in VS Code', () => {
  const cases = [
    ['**/*.js', '/w/a/b.js', true],
    ['**/*.js', '/w/a/b.jsx', false],
    ['*.js', '/w/a/b.js', false],
    ['**/*.{ts,tsx}', '/w/x.tsx', true],
    ['**/{package,bower}.json', '/w/bower.json', true],
    ['**/node_modules/**', '/w/node_modules/a/b.js', true],
    ['**/test?.[jt]s', '/w/test1.ts', true],
    ['**/[!a]*.md', '/w/abc.md', false],
    ['/w/*.js', '/w/a/b.js', false],
    ['**/.eslintrc', '/w/.eslintrc', true],
    ['a.b', '/w/aXb', false],
  ];
  for (const [pattern, file, expected] of cases) assert.equal(matches(pattern, file), expected, `${pattern} ${file}`);
});

test('a relative pattern only looks under its folder', () => {
  const pattern = new RelativePattern('/w/src', '**/*.ts');
  assert.deepEqual(['/w/src/a.ts', '/w/src/x/y.ts', '/w/a.ts', '/w/src2/a.ts'].map((file) => matches(pattern, file)), [true, true, false, false]);
});
