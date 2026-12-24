'use strict';
const { NEVER } = require('./events');

/**
 * Un objeto que acepta cualquier uso y no hace nada. Una extensión que además de lo suyo crea, por
 * ejemplo, un árbol lateral sigue adelante sin él.
 */
const nothing = new Proxy(function nothing() {}, {
  get(target, key) {
    if (key === 'then') return undefined;
    if (key === Symbol.iterator) return [][Symbol.iterator].bind([]);
    if (key === Symbol.toPrimitive) return () => '';
    if (typeof key === 'string' && key.startsWith('on')) return NEVER;
    return nothing;
  },
  apply: () => nothing,
  construct: () => nothing,
  set: () => true,
});

/** Lo que ValCode aún no tiene; `report` se entera la primera vez que se usa cada cosa. */
function stub(area, values, report) {
  return new Proxy(values, {
    get(target, key) {
      if (key in target || typeof key !== 'string') return target[key];
      if (key.startsWith('on')) return NEVER;
      return () => {
        report(`${area}.${key}`);
        // Una orden que se espera contesta sin nada; lo que se crea o se registra devuelve algo que usar.
        return /^(create|register|get)/.test(key) ? nothing : Promise.resolve(undefined);
      };
    },
  });
}

module.exports = { nothing, stub };
