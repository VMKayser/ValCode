(() => {
  const bridge = globalThis.valcodeBridge;
  const key = $KEY;
  let state = $STATE;
  let isAcquired = false;
  const tell = (what, value) => bridge.post(key, what, JSON.stringify(value) ?? '');
  globalThis.acquireVsCodeApi = () => {
    if (isAcquired) throw new Error('An instance of the VS Code API has already been acquired');
    isAcquired = true;
    return Object.freeze({
      postMessage: (message) => tell('message', message ?? null),
      setState: (next) => {
        state = next;
        tell('state', next);
        return next;
      },
      getState: () => state,
    });
  };
  // La página ya escucha: se le puede dar lo que esperaba.
  let isReady = false;
  const ready = () => {
    if (!isReady) tell('ready', null);
    isReady = true;
  };
  addEventListener('load', () => setTimeout(ready), { once: true });
  // Una imagen lenta no debe retrasarlo.
  addEventListener('DOMContentLoaded', () => setTimeout(ready, 200), { once: true });
  // Cambió el tema del editor. Una página puede prohibir `style="…"`, pero esto no.
  Object.defineProperty(globalThis, 'valcodeLook', {
    value: (variables, kind, theme) => {
      const { style } = document.documentElement;
      for (const name of [...style]) if (name.startsWith('--vscode-')) style.removeProperty(name);
      for (const [name, value] of Object.entries(variables)) style.setProperty(name, value);
      const { body } = document;
      if (!body) return;
      body.classList.remove('vscode-light', 'vscode-dark', 'vscode-high-contrast', 'vscode-high-contrast-light');
      body.classList.add(kind);
      if (kind === 'vscode-high-contrast-light') body.classList.add('vscode-high-contrast');
      Object.assign(body.dataset, { vscodeThemeKind: kind, vscodeThemeName: theme, vscodeThemeId: theme });
    },
  });
})();
