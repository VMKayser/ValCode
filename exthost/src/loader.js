'use strict';
const Module = require('node:module');
const { fileURLToPath, pathToFileURL } = require('node:url');
const path = require('node:path');
const fs = require('node:fs');

const SCHEME = 'valcode-api:';
const LOOKUP = Symbol.for('valcode.api');

/** Le da a cada extensión su módulo `vscode`, lo pida con `require` o con `import`. */
function provideApi(ownerOf) {
  const apiFor = (file) => {
    const extension = ownerOf(file);
    if (!extension) throw new Error('Only an extension can use the vscode module');
    return extension.api;
  };

  const load = Module._load;
  Module._load = function loadWithApi(request, parent, ...rest) {
    return request === 'vscode' ? apiFor(parent?.filename) : load.call(this, request, parent, ...rest);
  };

  globalThis[LOOKUP] = apiFor;
  Module.registerHooks?.({
    resolve(specifier, context, next) {
      const isAsked = specifier === 'vscode' && context.parentURL?.startsWith('file:') && !context.conditions?.includes('require');
      return isAsked ? { url: SCHEME + context.parentURL, format: 'module', shortCircuit: true } : next(specifier, context);
    },
    load(url, context, next) {
      if (!url.startsWith(SCHEME)) return next(url, context);
      const file = fileURLToPath(url.slice(SCHEME.length));
      const names = Object.keys(apiFor(file)).join(', ');
      const source = `const api = globalThis[Symbol.for('valcode.api')](${JSON.stringify(file)}); export default api; export const { ${names} } = api;`;
      return { format: 'module', source, shortCircuit: true };
    },
  });
}

/** El módulo de entrada de una extensión, en cualquiera de los dos formatos. */
async function loadMain(folder, manifest) {
  const asked = path.join(folder, manifest.main);
  const file = [asked, `${asked}.js`, `${asked}.cjs`, `${asked}.mjs`, path.join(asked, 'index.js')].find((each) => fs.statSync(each, { throwIfNoEntry: false })?.isFile());
  if (!file) throw new Error(`Cannot find ${manifest.main}`);
  const isModule = file.endsWith('.mjs') || (manifest.type === 'module' && !file.endsWith('.cjs'));
  return isModule ? import(pathToFileURL(file).href) : require(file);
}

module.exports = { provideApi, loadMain };
