'use strict';
const vscode = require('vscode');

const LEGEND = new vscode.SemanticTokensLegend(['amount', 'ingredient'], ['raw', 'expensive']);

function ingredients(document) {
  const builder = new vscode.SemanticTokensBuilder(LEGEND);
  const at = (index, length) => new vscode.Range(document.positionAt(index), document.positionAt(index + length));
  for (const { index } of document.getText().matchAll(/sal/g)) builder.push(at(index, 3), 'ingredient', ['expensive']);
  for (const { index } of document.getText().matchAll(/\d/g)) {
    const { line, character } = document.positionAt(index);
    builder.push(line, character, 1, 0);
  }
  return builder.build();
}

exports.activate = (context) => {
  const problems = vscode.languages.createDiagnosticCollection('sample');
  const output = vscode.window.createOutputChannel('Sample');
  const tasksChanged = new vscode.EventEmitter();
  let isDone = false;
  const look = (document) => {
    const at = document.getText().indexOf('TODO');
    problems.set(document.uri, at < 0 ? [] : [new vscode.Diagnostic(new vscode.Range(document.positionAt(at), document.positionAt(at + 4)), 'left to do', vscode.DiagnosticSeverity.Warning)]);
  };
  context.subscriptions.push(
    problems,
    output,
    vscode.workspace.onDidChangeTextDocument(({ document }) => look(document)),
    vscode.commands.registerCommand('sample.greet', async (extra) => {
      const name = vscode.workspace.getConfiguration('sample').get('name');
      const answer = await vscode.window.showInformationMessage(`Hello ${name}`, { title: 'Yes', value: 1 }, 'No');
      output.appendLine(`answer: ${answer?.value ?? answer} ${extra ?? ''}`.trim());
      await context.globalState.update('times', context.globalState.get('times', 0) + 1);
      return context.globalState.get('times');
    }),
    vscode.commands.registerCommand('sample.name', () =>
      vscode.window.showInputBox({ prompt: 'Name', value: 'a', validateInput: (text) => (text.includes(' ') ? 'no spaces' : text.length < 3 ? { message: 'short', severity: 1 } : undefined) }),
    ),
    vscode.commands.registerCommand('sample.mark', async (uri, all) => {
      await vscode.commands.executeCommand('setContext', 'sample.marked', { [uri.toString()]: all?.length ?? 0 });
      return uri.fsPath;
    }),
    vscode.commands.registerTextEditorCommand('sample.upper', (editor, edit) => {
      edit.replace(editor.selection, editor.document.getText(editor.selection).toUpperCase());
    }),
    vscode.commands.registerCommand('sample.comment', async (id) => {
      for (const { packageJSON, extensionPath } of vscode.extensions.all) {
        const known = packageJSON.contributes?.languages?.find((language) => language.id === id);
        if (known) return JSON.parse(Buffer.from(await vscode.workspace.fs.readFile(vscode.Uri.file(`${extensionPath}/${known.configuration}`))).toString()).comments;
      }
    }),
    vscode.commands.registerTextEditorCommand('sample.paint', (editor) => {
      const box = vscode.window.createTextEditorDecorationType({ backgroundColor: 'rgba(255, 0, 0, 0.5)', isWholeLine: false, fontWeight: 700, before: { contentText: '→', margin: '0 1ch 0 0' } });
      const note = vscode.window.createTextEditorDecorationType({ after: { margin: '0 0 0 1ch', color: new vscode.ThemeColor('sample.note') }, rangeBehavior: 1, gutterIconPath: vscode.Uri.parse(`data:image/svg+xml,${encodeURIComponent('<svg fill="#f00"/>')}`), dark: { gutterIconPath: '/w/dark.png' }, gutterIconSize: 'contain' });
      const word = new vscode.Range(0, 4, 0, 7);
      for (let time = 0; time < 2; time++) {
        editor.setDecorations(box, [word]);
        editor.setDecorations(note, [{ range: word, renderOptions: { after: { contentText: 'nota' } } }]);
      }
    }),
    vscode.languages.registerCompletionItemProvider(
      { language: 'plaintext', scheme: 'file' },
      {
        provideCompletionItems(document, position) {
          const item = new vscode.CompletionItem('hello', vscode.CompletionItemKind.Snippet);
          item.insertText = new vscode.SnippetString('hello ${1:you}');
          item.command = { title: 'again', command: 'sample.greet', arguments: [new Map([['a', 1]])] };
          return [item, new vscode.CompletionItem(`line ${position.line}`)];
        },
        resolveCompletionItem(item) {
          item.documentation = new vscode.MarkdownString('**more**');
          return item;
        },
      },
      '.',
    ),
    vscode.languages.registerCompletionItemProvider('*', { provideCompletionItems: () => [new vscode.CompletionItem('anywhere')] }),
    vscode.languages.registerHoverProvider('*', { provideHover: (document, position) => new vscode.Hover(document.getText(document.getWordRangeAtPosition(position))) }),
    vscode.languages.registerHoverProvider('plaintext', {
      provideHover() {
        throw new Error('this one always fails');
      },
    }),
    vscode.languages.registerDocumentHighlightProvider('plaintext', {
      provideDocumentHighlights(document, position) {
        if (document.getText(document.getWordRangeAtPosition(position)) !== 'TODO') return undefined;
        const found = [...document.getText().matchAll(/TODO/g)].map(({ index }) => new vscode.Range(document.positionAt(index), document.positionAt(index + 4)));
        return found.map((range, at) => new vscode.DocumentHighlight(range, at === 0 ? vscode.DocumentHighlightKind.Write : undefined));
      },
    }),
    vscode.languages.registerDocumentFormattingEditProvider('plaintext', {
      provideDocumentFormattingEdits: (document, { tabSize }) => [vscode.TextEdit.insert(new vscode.Position(0, 0), ' '.repeat(tabSize))],
    }),
    vscode.commands.registerCommand('sample.panel', () => {
      const panel = vscode.window.createWebviewPanel('sample.view', 'One', { viewColumn: vscode.ViewColumn.Beside, preserveFocus: true }, { enableScripts: true, enableCommandUris: ['sample.greet'] });
      const { webview } = panel;
      const said = (text) => output.appendLine(`panel: ${text}`);
      webview.onDidReceiveMessage(async (message) => said(`${message.text} ${await webview.postMessage({ again: message.text })}`));
      panel.onDidChangeViewState(({ webviewPanel }) => said(`visible ${webviewPanel.visible} active ${webviewPanel.active} in ${webviewPanel.viewColumn}`));
      panel.onDidDispose(() => said('gone'));
      panel.iconPath = vscode.Uri.joinPath(context.extensionUri, 'icon.svg');
      webview.html = `<head><link rel="stylesheet" href="${webview.asWebviewUri(vscode.Uri.joinPath(context.extensionUri, 'package.json'))}"></head><body>${webview.cspSource}</body>`;
      panel.title = 'Two';
      return [panel.viewType, panel.visible, panel.active];
    }),
    vscode.commands.registerCommand('sample.done', (line) => {
      isDone = true;
      tasksChanged.fire();
      return line;
    }),
    vscode.languages.registerCodeLensProvider('plaintext', {
      onDidChangeCodeLenses: tasksChanged.event,
      provideCodeLenses(document) {
        const lines = document.getText().split('\n').flatMap((text, line) => (text.includes('TODO') ? [line] : []));
        const whole = (line) => document.lineAt(line).range;
        return [...lines.map((line) => new vscode.CodeLens(whole(line))), ...lines.slice(0, 1).map((line) => new vscode.CodeLens(whole(line), { title: `${lines.length} tasks`, command: 'editor.action.showReferences', arguments: [document.uri, whole(line).start, lines.map((at) => new vscode.Location(document.uri, whole(at)))] }))];
      },
      resolveCodeLens(lens) {
        lens.command = { title: isDone ? 'Undo' : '$(check) Done', command: 'sample.done', arguments: [lens.range.start.line] };
        return lens;
      },
    }),
    vscode.languages.registerColorProvider('plaintext', {
      provideDocumentColors(document) {
        const colorOf = { rojo: new vscode.Color(1, 0, 0, 1), cielo: new vscode.Color(0, 0.5, 1, 0.5) };
        return [...document.getText().matchAll(/rojo|cielo/g)].map(({ 0: name, index }) => new vscode.ColorInformation(new vscode.Range(document.positionAt(index), document.positionAt(index + name.length)), colorOf[name]));
      },
      provideColorPresentations: ({ red, blue }, { document, range }) => [
        { label: `${document.getText(range)} no`, additionalTextEdits: [vscode.TextEdit.insert(new vscode.Position(0, 0), 'x')] },
        { label: 'por su nombre', textEdit: vscode.TextEdit.replace(range, red > blue ? 'rojo' : 'cielo') },
      ],
    }),
    vscode.languages.registerDocumentSemanticTokensProvider('plaintext', { provideDocumentSemanticTokens: ingredients }, LEGEND),
    vscode.languages.registerInlayHintsProvider('plaintext', {
      onDidChangeInlayHints: tasksChanged.event,
      provideInlayHints(document, range) {
        const start = document.offsetAt(range.start);
        return [...document.getText(range).matchAll(/TODO/g)].map(({ index }) => {
          const hint = new vscode.InlayHint(document.positionAt(start + index + 4), [new vscode.InlayHintLabelPart(':'), new vscode.InlayHintLabelPart(isDone ? ' done' : ' left')], vscode.InlayHintKind.Type);
          hint.paddingLeft = true;
          return hint;
        });
      },
    }),
    vscode.window.registerCustomEditorProvider('sample.editor', {}),
  );
  vscode.workspace.textDocuments.forEach(look);
  const item = vscode.window.createStatusBarItem(vscode.StatusBarAlignment.Right, 10);
  item.text = '$(check) sample';
  item.command = 'sample.greet';
  item.show();
  console.log('ready');
  return { api: 1 };
};
