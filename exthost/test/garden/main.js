'use strict';
const vscode = require('vscode');

exports.activate = (context) => {
  const output = vscode.window.createOutputChannel('Garden');
  const said = (text) => output.appendLine(text);
  const changed = new vscode.EventEmitter();
  const beds = [
    { name: 'roses', grows: [{ name: 'red' }, { name: 'white' }] },
    { name: 'herbs', grows: [{ name: 'mint' }] },
    { name: 'a.txt', file: vscode.Uri.file('/w/src/a.txt') },
  ];
  const provider = {
    onDidChangeTreeData: changed.event,
    getChildren: async (bed) => (bed ? bed.grows : beds),
    getParent: (flower) => beds.find((bed) => bed.grows?.includes(flower)),
    getTreeItem(what) {
      if (what.file) {
        const item = new vscode.TreeItem(what.file);
        item.description = true;
        item.command = { title: 'Open', command: 'vscode.open', arguments: [what.file] };
        return item;
      }
      const isBed = Boolean(what.grows);
      const item = new vscode.TreeItem({ label: what.name, highlights: isBed ? [] : [[0, 1]] }, isBed ? (what.name === 'roses' ? 2 : 1) : 0);
      item.contextValue = isBed ? 'bed' : 'flower';
      item.iconPath = isBed ? vscode.Uri.joinPath(context.extensionUri, 'icon.svg') : new vscode.ThemeIcon('heart', new vscode.ThemeColor('charts.red'));
      item.checkboxState = what.isWatered ? 1 : 0;
      if (what.price) item.description = what.price;
      return item;
    },
  };
  const view = vscode.window.createTreeView('garden.beds', { treeDataProvider: provider, showCollapseAll: true });
  view.badge = { value: 2, tooltip: 'thirsty' };
  view.message = `see ${view.title}`;
  view.onDidChangeVisibility(({ visible }) => said(`visible ${visible}`));
  view.onDidExpandElement(({ element }) => said(`open ${element.name}`));
  view.onDidCollapseElement(({ element }) => said(`close ${element.name}`));
  view.onDidChangeSelection(({ selection }) => said(`selected ${selection.map(({ name }) => name)}`));
  view.onDidChangeCheckboxState(({ items }) => said(`checked ${items.map(([{ name }, state]) => `${name}=${state}`)}`));
  context.subscriptions.push(
    view,
    vscode.window.registerWebviewViewProvider('garden.page', {
      resolveWebviewView(page) {
        page.webview.options = { enableScripts: true };
        page.webview.html = '<p>almanac</p>';
        page.description = 'today';
        page.onDidChangeVisibility(() => said(`page ${page.visible}`));
        page.webview.onDidReceiveMessage(async (message) => said(`${page.viewType} ${message} ${await page.webview.postMessage(message)}`));
      },
    }),
    vscode.window.registerTreeDataProvider('garden.weeds', { getChildren: () => [], getTreeItem: () => undefined }),
    vscode.commands.registerCommand('garden.water', (flower) => said(`water ${flower.name}`)),
    vscode.commands.registerCommand('garden.dig', (what) => said(`dig ${what?.name ?? what}`)),
    vscode.commands.registerCommand('garden.sow', () => {
      beds[1].grows.push({ name: 'sage' });
      beds[1].price = '3 €';
      changed.fire(beds[1]);
    }),
    vscode.commands.registerCommand('garden.show', () => view.reveal(beds[1].grows[0], { focus: true })),
    vscode.commands.registerCommand('garden.pull', () => {
      beds.shift();
      changed.fire();
    }),
  );
};
