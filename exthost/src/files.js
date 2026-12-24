'use strict';
const fs = require('node:fs/promises');
const path = require('node:path');
const { matches, toRegExp } = require('./glob');
const { FileSystemError } = require('./types');

const ERRORS = {
  ENOENT: 'FileNotFound',
  EEXIST: 'FileExists',
  ENOTEMPTY: 'FileExists',
  ENOTDIR: 'FileNotADirectory',
  EISDIR: 'FileIsADirectory',
  EACCES: 'NoPermissions',
  EPERM: 'NoPermissions',
};

const typeOf = (entry) => (entry.isFile() ? 1 : entry.isDirectory() ? 2 : 0);

/** Como `vscode.workspace.fs`, sobre los archivos que ve Termux. */
const guarded =
  (action) =>
  async (uri, ...rest) => {
    if (uri.scheme !== 'file') throw FileSystemError.Unavailable(uri);
    try {
      return await action(uri.fsPath, ...rest);
    } catch (error) {
      throw ERRORS[error.code] ? FileSystemError[ERRORS[error.code]](uri) : error;
    }
  };

const writeInto = async (file, bytes) => {
  await fs.mkdir(path.dirname(file), { recursive: true });
  await fs.writeFile(file, bytes);
};

const refuseIfTaken = async (target, overwrite) => {
  if (overwrite) return;
  const isTaken = await fs.stat(target).then(
    () => true,
    () => false,
  );
  if (isTaken) throw Object.assign(new Error(target), { code: 'EEXIST' });
};

const fileSystem = {
  stat: guarded(async (file) => {
    const [stat, link] = await Promise.all([fs.stat(file), fs.lstat(file)]);
    return { type: typeOf(stat) | (link.isSymbolicLink() ? 64 : 0), ctime: stat.birthtimeMs, mtime: stat.mtimeMs, size: stat.size };
  }),
  readDirectory: guarded(async (dir) => {
    const entries = await fs.readdir(dir, { withFileTypes: true });
    return Promise.all(
      entries.map(async (entry) => {
        if (!entry.isSymbolicLink()) return [entry.name, typeOf(entry)];
        const target = await fs.stat(path.join(dir, entry.name)).catch(() => undefined);
        return [entry.name, 64 | (target ? typeOf(target) : 0)];
      }),
    );
  }),
  createDirectory: guarded(async (dir) => void (await fs.mkdir(dir, { recursive: true }))),
  readFile: guarded(async (file) => new Uint8Array(await fs.readFile(file))),
  writeFile: guarded(writeInto),
  delete: guarded((file, { recursive = false } = {}) => fs.rm(file, { recursive })),
  rename: guarded(async (from, to, { overwrite = false } = {}) => {
    await refuseIfTaken(to.fsPath, overwrite);
    await fs.rename(from, to.fsPath);
  }),
  copy: guarded(async (from, to, { overwrite = false } = {}) => {
    await refuseIfTaken(to.fsPath, overwrite);
    await fs.cp(from, to.fsPath, { recursive: true });
  }),
  isWritableFileSystem: (scheme) => (scheme === 'file' ? true : undefined),
};

/** Los archivos bajo `root` que entran en `include` y no en `exclude`, sin seguir enlaces. */
async function findFiles(root, include, excludes, limit, token) {
  const wanted = toRegExp(include);
  const found = [];
  const pending = [''];
  while (pending.length && found.length < limit && !token?.isCancellationRequested) {
    const dir = pending.shift();
    const entries = await fs.readdir(path.join(root, dir), { withFileTypes: true }).catch(() => []);
    for (const entry of entries) {
      const inside = dir ? `${dir}/${entry.name}` : entry.name;
      // Una carpeta queda fuera por su nombre o por lo que lleva dentro.
      const isOut = excludes.some((pattern) => toRegExp(pattern).test(inside) || (entry.isDirectory() && toRegExp(pattern).test(`${inside}/x`) && pattern.endsWith('**')));
      if (isOut) continue;
      if (entry.isDirectory()) pending.push(inside);
      else if (wanted.test(inside) && found.push(path.join(root, inside)) >= limit) break;
    }
  }
  return found;
}

module.exports = { fileSystem, findFiles, matches };
