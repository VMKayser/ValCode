'use strict';
// Mensajes JSON-RPC con cabecera `Content-Length`, los mismos que usan los servidores de lenguaje.

const HEADER_END = Buffer.from('\r\n\r\n');

class Peer {
  constructor(input, output) {
    this.output = output;
    this.nextId = 1;
    this.waiting = new Map();
    this.requests = new Map();
    this.notifications = new Map();
    this.running = new Map();
    this.pending = Buffer.alloc(0);
    input.on('data', (chunk) => this.read(chunk));
  }

  onRequest(method, handler) {
    this.requests.set(method, handler);
  }

  onNotification(method, handler) {
    this.notifications.set(method, handler);
  }

  notify(method, params) {
    this.send({ jsonrpc: '2.0', method, params });
  }

  request(method, params) {
    const id = this.nextId++;
    return new Promise((resolve, reject) => {
      this.waiting.set(id, { resolve, reject });
      this.send({ jsonrpc: '2.0', id, method, params });
    });
  }

  send(message) {
    let text = JSON.stringify(message);
    // Media letra suelta, de un texto cortado por donde no era, no es JSON para el núcleo.
    if (text.includes('\\ud')) text = JSON.stringify(message, (key, value) => (typeof value === 'string' ? value.toWellFormed() : value));
    const body = Buffer.from(text);
    this.output.write(`Content-Length: ${body.length}\r\n\r\n`);
    this.output.write(body);
  }

  read(chunk) {
    this.pending = this.pending.length ? Buffer.concat([this.pending, chunk]) : chunk;
    for (;;) {
      const headerEnd = this.pending.indexOf(HEADER_END);
      if (headerEnd < 0) return;
      const length = Number(/content-length:\s*(\d+)/i.exec(this.pending.toString('latin1', 0, headerEnd))?.[1]);
      const start = headerEnd + HEADER_END.length;
      if (!Number.isFinite(length)) {
        this.pending = this.pending.subarray(start);
        continue;
      }
      if (this.pending.length < start + length) return;
      const body = this.pending.toString('utf8', start, start + length);
      this.pending = this.pending.subarray(start + length);
      this.handle(JSON.parse(body));
    }
  }

  handle(message) {
    if (message.method === '$/cancelRequest') {
      this.running.get(message.params?.id)?.cancel();
    } else if (message.method && message.id !== undefined && message.id !== null) {
      this.answer(message);
    } else if (message.method) {
      this.takeNote(message);
    } else {
      const waiting = this.waiting.get(message.id);
      this.waiting.delete(message.id);
      if (message.error) waiting?.reject(new Error(message.error.message));
      else waiting?.resolve(message.result);
    }
  }

  /** En cuanto llega: lo que se pregunte a continuación ya cuenta con ello. */
  async takeNote({ method, params }) {
    try {
      await this.notifications.get(method)?.(params);
    } catch (error) {
      this.onError?.(error);
    }
  }

  async answer({ id, method, params }) {
    const handler = this.requests.get(method);
    if (!handler) {
      this.send({ jsonrpc: '2.0', id, error: { code: -32601, message: `Unknown method: ${method}` } });
      return;
    }
    const cancellation = this.newCancellation?.();
    if (cancellation) this.running.set(id, cancellation);
    try {
      const result = await handler(params, cancellation?.token);
      this.send({ jsonrpc: '2.0', id, result: result ?? null });
    } catch (error) {
      this.onError?.(error);
      this.send({ jsonrpc: '2.0', id, error: { code: -32603, message: String(error?.message ?? error) } });
    } finally {
      this.running.delete(id);
    }
  }
}

module.exports = { Peer };
