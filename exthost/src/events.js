'use strict';

class Disposable {
  static from(...disposables) {
    return new Disposable(() => disposables.forEach((disposable) => disposable?.dispose?.()));
  }

  constructor(callOnDispose) {
    this.callOnDispose = callOnDispose;
  }

  dispose() {
    const call = this.callOnDispose;
    this.callOnDispose = undefined;
    call?.();
  }
}

/** Quien falla al atender un aviso no impide que los demás lo reciban. */
let reportError = () => {};

class EventEmitter {
  constructor() {
    this.listeners = new Set();
    this.event = (listener, thisArg, disposables) => {
      const entry = { call: (value) => listener.call(thisArg, value) };
      this.listeners.add(entry);
      const disposable = new Disposable(() => this.listeners.delete(entry));
      disposables?.push?.(disposable);
      return disposable;
    };
  }

  fire(value) {
    for (const entry of [...this.listeners]) {
      try {
        const done = entry.call(value);
        done?.catch?.((error) => reportError(error));
      } catch (error) {
        reportError(error);
      }
    }
  }

  dispose() {
    this.listeners.clear();
  }
}

const NEVER = () => new Disposable(() => {});

class CancellationTokenSource {
  constructor(parent) {
    const emitter = new EventEmitter();
    this.token = { isCancellationRequested: false, onCancellationRequested: emitter.event };
    this.emitter = emitter;
    parent?.onCancellationRequested?.(() => this.cancel());
  }

  cancel() {
    if (this.token.isCancellationRequested) return;
    this.token.isCancellationRequested = true;
    this.emitter.fire();
  }

  dispose() {
    this.emitter.dispose();
  }
}

module.exports = {
  Disposable,
  EventEmitter,
  CancellationTokenSource,
  NEVER,
  onListenerError: (report) => {
    reportError = report;
  },
};
