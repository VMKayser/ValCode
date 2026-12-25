'use strict';
const { list, to, from } = require('./convert');
const { CancellationTokenSource, Disposable, EventEmitter } = require('./events');
const { matches } = require('./glob');
const types = require('./types');
const { Uri } = require('./uri');

/** Las listas de sugerencias que todavía se pueden detallar. */
const LISTS_KEPT = 4;

/** Cuánto encaja un documento con lo que pide un proveedor; 0 es que no. */
function score(selector, document) {
  if (Array.isArray(selector)) return Math.max(0, ...selector.map((each) => score(each, document)));
  if (typeof selector === 'string') return selector === '*' ? 5 : selector === document.languageId ? 10 : 0;
  if (!selector) return 0;
  const { language, scheme, pattern, notebookType } = selector;
  if (notebookType) return 0;
  const parts = [
    [scheme, document.uri.scheme],
    [language, document.languageId],
  ];
  let best = 0;
  for (const [wanted, actual] of parts) {
    if (!wanted) continue;
    if (wanted !== '*' && wanted !== actual) return 0;
    best = Math.max(best, wanted === '*' ? 5 : 10);
  }
  if (pattern) {
    if (!matches(pattern, document.uri.fsPath)) return 0;
    best = 10;
  }
  return best;
}

class Languages {
  constructor(peer, documents, commands, log) {
    this.peer = peer;
    this.documents = documents;
    this.commands = commands;
    this.log = log;
    this.providers = [];
    this.lists = new Map();
    this.nextList = 1;
    /** Los CodeLens que se enseñan en cada documento, para detallarlos cuando se vean. */
    this.lenses = new Map();
    this.diagnostics = new Map();
    /** Los errores de los servidores de lenguaje de ValCode, para las extensiones que los enseñan a su manera. */
    this.outside = new Map();
    this.onDidChangeDiagnostics = new EventEmitter();
    this.announced = new Map();
    documents.onDidOpen.event((document) => this.announce(document));
    documents.onDidClose.event(({ uri }) => this.lenses.delete(uri.toString()));
    this.answerRequests();
    this.api = this.createApi();
  }

  register(feature, selector, provider, options = {}) {
    const entry = { feature, selector, provider, options };
    this.providers.push(entry);
    this.announceAll();
    return new Disposable(() => {
      this.providers = this.providers.filter((each) => each !== entry);
      this.announceAll();
    });
  }

  /** Quién atiende `feature` en ese documento: primero el más concreto y, a igualdad, el último en llegar. */
  serving(feature, document) {
    return this.providers
      .map((entry, order) => ({ ...entry, order, score: entry.feature === feature ? score(entry.selector, document) : 0 }))
      .filter((entry) => entry.score > 0)
      .sort((a, b) => b.score - a.score || b.order - a.order);
  }

  /** El que falla no deja sin respuesta a los demás. */
  ask(feature, document, call) {
    return this.askThese(this.serving(feature, document), call);
  }

  async askThese(entries, call) {
    const answers = await Promise.all(
      entries.map(async (entry) => {
        try {
          return await call(entry.provider, entry);
        } catch (error) {
          if (!(error instanceof types.CancellationError)) this.log(error);
          return undefined;
        }
      }),
    );
    return answers.filter((answer) => answer !== undefined && answer !== null);
  }

  /** Lo del primero que tenga algo que decir. */
  async askFirst(feature, document, call) {
    for (const { provider } of this.serving(feature, document)) {
      try {
        const answer = await call(provider);
        if (answer && !(Array.isArray(answer) && !answer.length)) return answer;
      } catch (error) {
        if (!(error instanceof types.CancellationError)) this.log(error);
      }
    }
    return undefined;
  }

  /** El núcleo solo pregunta por lo que alguien atiende en cada documento. */
  announce(document) {
    const features = [...new Set(this.providers.map(({ feature }) => feature))].filter((feature) => this.serving(feature, document).length);
    const letters = (feature) => [...new Set(this.serving(feature, document).flatMap(({ options }) => options.triggers ?? []))];
    const params = { uri: document.uri.toString(), features, completionTriggers: letters('completion'), signatureTriggers: letters('signatureHelp') };
    const news = JSON.stringify(params);
    if (this.announced.get(params.uri) === news) return;
    this.announced.set(params.uri, news);
    this.peer.notify('valcode/features', params);
  }

  announceAll() {
    if (this.announcing) return;
    // Al activarse, una extensión registra muchos seguidos.
    this.announcing = setImmediate(() => {
      this.announcing = undefined;
      this.documents.list().forEach((document) => this.announce(document));
    });
  }

  answerRequests() {
    const { peer } = this;
    peer.onNotification('valcode/diagnostics', ({ uri, diagnostics }) => {
      const parsed = Uri.parse(uri);
      if (diagnostics.length) this.outside.set(parsed.toString(), diagnostics.map(from.diagnostic));
      else this.outside.delete(parsed.toString());
      this.onDidChangeDiagnostics.fire({ uris: [parsed] });
    });
    /** La mayoría recibe el documento, una posición y la señal de que ya no hace falta. */
    const on = (method, answer) =>
      peer.onRequest(method, (params, token = new CancellationTokenSource().token) => {
        const document = this.documents.get(params.textDocument.uri)?.api;
        if (!document) return null;
        return answer(document, { ...params, token, at: params.position && from.position(params.position) });
      });

    on('textDocument/completion', (document, { at, context, token }) => this.complete(document, at, context, token));
    peer.onRequest('completionItem/resolve', (item, token) => this.resolveCompletion(item, token));

    on('textDocument/hover', async (document, { at, token }) => {
      const hovers = await this.ask('hover', document, (provider) => provider.provideHover(document, at, token));
      const parts = hovers.flatMap((hover) => list(hover.contents).map(to.markdown)).filter((text) => text?.trim());
      return parts.length ? { contents: { kind: 'markdown', value: parts.join('\n\n---\n\n') } } : null;
    });

    for (const [feature, method, name] of [
      ['definition', 'textDocument/definition', 'provideDefinition'],
      ['declaration', 'textDocument/declaration', 'provideDeclaration'],
      ['typeDefinition', 'textDocument/typeDefinition', 'provideTypeDefinition'],
      ['implementation', 'textDocument/implementation', 'provideImplementation'],
    ]) {
      on(method, async (document, { at, token }) => (await this.ask(feature, document, (provider) => provider[name](document, at, token))).flat().map(to.location));
    }

    on('textDocument/references', async (document, { at, context, token }) =>
      (await this.ask('references', document, (provider) => provider.provideReferences(document, at, context ?? { includeDeclaration: true }, token))).flat().map(to.location),
    );

    on('textDocument/documentHighlight', async (document, { at, token }) => {
      const found = await this.askFirst('documentHighlight', document, (provider) => provider.provideDocumentHighlights(document, at, token));
      return found?.map(({ range, kind = 0 }) => ({ range: to.range(range), kind: kind + 1 }));
    });

    on('textDocument/documentSymbol', async (document, { token }) => (await this.askFirst('documentSymbol', document, (provider) => provider.provideDocumentSymbols(document, token)))?.map(to.symbol));

    on('textDocument/signatureHelp', async (document, { at, context, token }) => {
      const asked = { triggerKind: 1, isRetrigger: false, ...context };
      const help = await this.askFirst('signatureHelp', document, (provider) => provider.provideSignatureHelp(document, at, token, asked));
      return help && to.signatureHelp(help);
    });

    on('textDocument/formatting', async (document, { options, token }) => {
      const whole = document.validateRange(new types.Range(0, 0, document.lineCount, 0));
      const edits =
        (await this.askFirst('formatting', document, (provider) => provider.provideDocumentFormattingEdits(document, options, token))) ??
        (await this.askFirst('rangeFormatting', document, (provider) => provider.provideDocumentRangeFormattingEdits(document, whole, options, token)));
      return edits?.map(to.edit);
    });

    on('textDocument/rangeFormatting', async (document, { range, options, token }) =>
      (await this.askFirst('rangeFormatting', document, (provider) => provider.provideDocumentRangeFormattingEdits(document, from.range(range), options, token)))?.map(to.edit),
    );

    on('textDocument/prepareRename', async (document, { at, token }) => {
      const [first] = this.serving('rename', document);
      if (!first) return null;
      if (!first.provider.prepareRename) {
        const range = document.getWordRangeAtPosition(at);
        return range ? { range: to.range(range), placeholder: document.getText(range) } : null;
      }
      const answer = await first.provider.prepareRename(document, at, token);
      if (!answer) return null;
      const range = answer.range ?? answer;
      return { range: to.range(range), placeholder: answer.placeholder ?? document.getText(range) };
    });

    on('textDocument/rename', async (document, { at, newName, token }) => {
      const [first] = this.serving('rename', document);
      const edit = await first?.provider.provideRenameEdits(document, at, newName, token);
      return edit ? to.workspaceEdit(edit) : null;
    });

    on('textDocument/codeAction', (document, { range, context, token }) => this.codeActions(document, from.range(range), context, token));
    peer.onRequest('codeAction/resolve', (action, token) => this.resolveCodeAction(action, token));

    on('textDocument/codeLens', (document, { token }) => this.codeLenses(document, token));
    on('textDocument/documentColor', async (document, { token }) =>
      (await this.ask('documentColor', document, async (provider) => (await provider.provideDocumentColors(document, token)) ?? [])).flat().map(to.colorIn),
    );
    on('textDocument/colorPresentation', async (document, { color: { red, green, blue, alpha }, range, token }) => {
      const color = new types.Color(red, green, blue, alpha);
      const found = await this.askFirst('documentColor', document, (provider) => provider.provideColorPresentations(color, { document, range: from.range(range) }, token));
      return found?.map(to.colorForm);
    });
    // Cada extensión tiene sus propios nombres para las clases, así que van con lo que contesta.
    on('textDocument/semanticTokens/full', (document, { token }) =>
      this.askFirst('semanticTokens', document, async ({ legend, provide }) => {
        const tokens = await provide(document, token);
        return tokens?.data && { legend, data: Array.from(tokens.data) };
      }),
    );
    on('textDocument/inlayHint', (document, { range, token }) => this.inlayHints(document, document.validateRange(from.range(range)), token));
    peer.onRequest('codeLens/resolve', (lens, token) => this.resolveCodeLens(lens, token));
  }

  async complete(document, at, context = {}, token) {
    const asked = { triggerKind: (context.triggerKind ?? 1) - 1, triggerCharacter: context.triggerCharacter };
    const id = this.nextList++;
    const kept = [];
    const items = [];
    let isIncomplete = false;
    const add = async (provider) => {
      const answer = await provider.provideCompletionItems(document, at, token, asked);
      isIncomplete ||= Boolean(answer?.isIncomplete);
      for (const item of Array.isArray(answer) ? answer : (answer?.items ?? [])) {
        items.push(this.completionItem(item, document, at, { list: id, index: kept.length }));
        kept.push({ item, provider });
      }
    };
    const { triggerCharacter } = asked;
    const entries = this.serving('completion', document).filter(({ options }) => !triggerCharacter || options.triggers?.includes(triggerCharacter));
    // Si el más concreto propone algo, no se pregunta a los generales: repetirían lo mismo.
    for (const wanted of new Set(entries.map((entry) => entry.score))) {
      await this.askThese(entries.filter((entry) => entry.score === wanted), add);
      if (items.length) break;
    }
    this.lists.set(id, kept);
    if (this.lists.size > LISTS_KEPT) this.lists.delete(this.lists.keys().next().value);
    return { isIncomplete, items };
  }

  completionItem(item, document, at, data) {
    const label = item.label?.label ?? item.label;
    const isSnippet = types.SnippetString.isSnippetString(item.insertText);
    // `textEdit` es la forma antigua de decir lo mismo que `range` e `insertText`.
    const text = item.textEdit?.newText ?? (isSnippet ? item.insertText.value : (item.insertText ?? label));
    const where = item.textEdit?.range ?? item.range?.replacing ?? item.range ?? document.getWordRangeAtPosition(at)?.with({ end: at }) ?? new types.Range(at, at);
    return {
      label,
      ...(item.label?.label && { labelDetails: { detail: item.label.detail, description: item.label.description } }),
      ...(item.kind !== undefined && { kind: item.kind + 1 }),
      detail: item.detail,
      documentation: to.documentation(item.documentation),
      sortText: item.sortText,
      filterText: item.filterText,
      preselect: item.preselect,
      insertTextFormat: isSnippet ? 2 : 1,
      insertTextMode: item.keepWhitespace ? 1 : 2,
      textEdit: { range: to.range(where), newText: text },
      additionalTextEdits: item.additionalTextEdits?.map(to.edit),
      command: this.commands.remember(item.command),
      data,
    };
  }

  async resolveCompletion(sent, token) {
    const kept = this.lists.get(sent.data?.list)?.[sent.data?.index];
    if (!kept?.provider.resolveCompletionItem) return sent;
    const item = (await kept.provider.resolveCompletionItem(kept.item, token)) ?? kept.item;
    return {
      ...sent,
      detail: item.detail ?? sent.detail,
      documentation: to.documentation(item.documentation) ?? sent.documentation,
      additionalTextEdits: item.additionalTextEdits?.map(to.edit) ?? sent.additionalTextEdits,
    };
  }

  async codeActions(document, range, context = {}, token) {
    const only = context.only?.[0] && new types.CodeActionKind(context.only[0]);
    const known = this.api.getDiagnostics(document.uri).filter((diagnostic) => diagnostic.range.intersection(range));
    const asked = { diagnostics: known.length ? known : (context.diagnostics ?? []).map(from.diagnostic), only, triggerKind: context.triggerKind ?? 1 };
    const found = await this.ask('codeAction', document, async (provider) =>
      ((await provider.provideCodeActions(document, range, asked, token)) ?? []).filter(Boolean).map((action) => ({ action, provider })),
    );
    const kept = found.flat().filter(({ action }) => !only || typeof action.command === 'string' || !action.kind || only.contains(action.kind));
    this.actions = kept;
    return kept.map(({ action }, index) => {
      if (typeof action.command === 'string') return this.commands.remember(action);
      return {
        title: action.title,
        kind: action.kind?.value,
        isPreferred: action.isPreferred,
        ...(action.disabled && { disabled: action.disabled }),
        ...(action.edit && { edit: to.workspaceEdit(action.edit) }),
        command: this.commands.remember(action.command),
        data: { action: index },
      };
    });
  }

  async resolveCodeAction(sent, token) {
    const kept = this.actions?.[sent.data?.action];
    if (sent.edit || !kept?.provider.resolveCodeAction) return sent;
    const action = (await kept.provider.resolveCodeAction(kept.action, token)) ?? kept.action;
    return { ...sent, ...(action.edit && { edit: to.workspaceEdit(action.edit) }), command: this.commands.remember(action.command) };
  }

  async codeLenses(document, token) {
    const found = await this.ask('codeLens', document, async (provider) =>
      ((await provider.provideCodeLenses(document, token)) ?? []).filter(Boolean).map((lens) => ({ lens, provider })),
    );
    const kept = found.flat().sort((a, b) => a.lens.range.start.line - b.lens.range.start.line);
    const uri = document.uri.toString();
    this.lenses.set(uri, kept);
    return kept.map(({ lens }, index) => ({ range: to.range(lens.range), command: this.commands.remember(lens.command), data: { uri, index } }));
  }

  async resolveCodeLens(sent, token) {
    const kept = this.lenses.get(sent.data?.uri)?.[sent.data?.index];
    if (sent.command || !kept?.provider.resolveCodeLens) return sent;
    const lens = (await kept.provider.resolveCodeLens(kept.lens, token)) ?? kept.lens;
    return { ...sent, command: this.commands.remember(lens.command) };
  }

  async inlayHints(document, range, token) {
    const found = await this.ask('inlayHint', document, async (provider) => (await provider.provideInlayHints(document, range, token)) ?? []);
    return found.flat().filter((hint) => hint?.position && hint.label).map(to.inlayHint);
  }

  /** Lo que se ve sin pedirlo, y que la extensión puede cambiar: `changed` avisa de que hay que preguntar otra vez. */
  registerShown(feature, selector, provider, changed) {
    const askAgain = () => this.peer.notify(`workspace/${feature}/refresh`);
    const listening = changed?.call(provider, askAgain);
    const registered = this.register(feature, selector, provider);
    // Detrás del aviso de qué se atiende en cada documento, que sale en la próxima vuelta.
    setImmediate(askAgain);
    return new Disposable(() => {
      listening?.dispose();
      registered.dispose();
      setImmediate(askAgain);
    });
  }

  diagnosticsOf(uri) {
    const key = uri.toString();
    return [...this.diagnostics.values()].flatMap((collection) => collection.get(key)?.found ?? []);
  }

  diagnosticCollection(name) {
    const owner = Symbol(name);
    const mine = new Map();
    this.diagnostics.set(owner, mine);
    const publish = (uris) => {
      for (const uri of uris) this.peer.notify('textDocument/publishDiagnostics', { uri: uri.toString(), diagnostics: this.diagnosticsOf(uri).map(to.diagnostic) });
      if (uris.length) this.onDidChangeDiagnostics.fire({ uris });
    };
    const put = (uri, found) => {
      if (found?.length) mine.set(uri.toString(), { uri, found: [...found] });
      else mine.delete(uri.toString());
    };
    const collection = {
      name,
      set(first, found) {
        if (!Array.isArray(first)) {
          put(first, found);
          publish([first]);
          return;
        }
        // Varios archivos a la vez; el que se repite suma, y sin lista se vacía.
        const together = new Map();
        for (const [uri, some] of first) {
          const before = together.get(uri.toString())?.found ?? [];
          together.set(uri.toString(), { uri, found: some ? [...before, ...some] : [] });
        }
        for (const { uri, found: all } of together.values()) put(uri, all);
        publish([...together.values()].map(({ uri }) => uri));
      },
      delete(uri) {
        put(uri);
        publish([uri]);
      },
      clear() {
        const uris = [...mine.values()].map(({ uri }) => uri);
        mine.clear();
        publish(uris);
      },
      get: (uri) => mine.get(uri.toString())?.found,
      has: (uri) => mine.has(uri.toString()),
      forEach: (callback, thisArg) => mine.forEach(({ uri, found }) => callback.call(thisArg, uri, found, collection)),
      *[Symbol.iterator]() {
        for (const { uri, found } of mine.values()) yield [uri, found];
      },
      dispose: () => {
        collection.clear();
        this.diagnostics.delete(owner);
      },
    };
    return collection;
  }

  createApi() {
    const simple = (feature) => (selector, provider) => this.register(feature, selector, provider);
    return {
      match: (selector, document) => score(selector, document),
      getLanguages: () => this.peer.request('valcode/languages'),
      setTextDocumentLanguage: async (document, languageId) => {
        await this.peer.request('valcode/setLanguage', { uri: document.uri.toString(), languageId });
        return this.documents.get(document.uri)?.api ?? document;
      },
      setLanguageConfiguration: (language, { wordPattern }) => {
        if (wordPattern) this.documents.wordPatterns.set(language, wordPattern);
        return new Disposable(() => this.documents.wordPatterns.delete(language));
      },
      createDiagnosticCollection: (name) => this.diagnosticCollection(name ?? ''),
      getDiagnostics: (uri) => {
        const of = (key) => [...this.diagnosticsOf(key), ...(this.outside.get(key) ?? [])];
        if (uri) return of(uri.toString());
        const all = new Set([...this.outside.keys(), ...[...this.diagnostics.values()].flatMap((collection) => [...collection.keys()])]);
        return [...all].map((key) => [Uri.parse(key), of(key)]);
      },
      onDidChangeDiagnostics: this.onDidChangeDiagnostics.event,
      createLanguageStatusItem: (id, selector) => ({ id, selector, severity: 0, text: '', busy: false, dispose() {} }),
      registerCompletionItemProvider: (selector, provider, ...triggers) => this.register('completion', selector, provider, { triggers }),
      registerSignatureHelpProvider: (selector, provider, ...rest) =>
        this.register('signatureHelp', selector, provider, { triggers: typeof rest[0] === 'object' ? rest[0].triggerCharacters : rest }),
      registerHoverProvider: simple('hover'),
      registerDefinitionProvider: simple('definition'),
      registerDeclarationProvider: simple('declaration'),
      registerTypeDefinitionProvider: simple('typeDefinition'),
      registerImplementationProvider: simple('implementation'),
      registerReferenceProvider: simple('references'),
      registerDocumentHighlightProvider: simple('documentHighlight'),
      registerDocumentSymbolProvider: simple('documentSymbol'),
      registerCodeActionsProvider: simple('codeAction'),
      registerDocumentFormattingEditProvider: simple('formatting'),
      registerDocumentRangeFormattingEditProvider: simple('rangeFormatting'),
      registerRenameProvider: simple('rename'),
      registerColorProvider: simple('documentColor'),
      registerCodeLensProvider: (selector, provider) => this.registerShown('codeLens', selector, provider, provider.onDidChangeCodeLenses),
      registerInlayHintsProvider: (selector, provider) => this.registerShown('inlayHint', selector, provider, provider.onDidChangeInlayHints),
      registerDocumentSemanticTokensProvider: (selector, provider, legend) =>
        this.registerShown('semanticTokens', selector, { legend, provide: provider.provideDocumentSemanticTokens.bind(provider) }, provider.onDidChangeSemanticTokens?.bind(provider)),
      registerDocumentRangeSemanticTokensProvider: (selector, provider, legend) => {
        const whole = (document) => document.validateRange(new types.Range(0, 0, document.lineCount, 0));
        const provide = (document, token) => provider.provideDocumentRangeSemanticTokens(document, whole(document), token);
        return this.registerShown('semanticTokens', selector, { legend, provide }, provider.onDidChangeSemanticTokens?.bind(provider));
      },
      // Lo que la interfaz aún no enseña se acepta, para que la extensión arranque.
      ...Object.fromEntries(
        [
          'registerDocumentLinkProvider',
          'registerFoldingRangeProvider',
          'registerSelectionRangeProvider',
          'registerWorkspaceSymbolProvider',
          'registerOnTypeFormattingEditProvider',
          'registerCallHierarchyProvider',
          'registerTypeHierarchyProvider',
          'registerLinkedEditingRangeProvider',
          'registerInlineValuesProvider',
          'registerInlineCompletionItemProvider',
          'registerEvaluatableExpressionProvider',
          'registerDocumentDropEditProvider',
          'registerDocumentPasteEditProvider',
        ].map((name) => [name, () => new Disposable(() => {})]),
      ),
    };
  }
}

module.exports = { Languages, score };
