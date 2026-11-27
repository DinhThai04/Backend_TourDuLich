/**
 * Zero-dependency Engine.IO v4 / Socket.IO v4 client over Node 22 native WebSocket.
 */

export function encodeEventPacket(eventName, payload) {
  return `42${JSON.stringify([eventName, payload])}`;
}

export function decodeSocketPacket(raw) {
  const text = typeof raw === 'string' ? raw : Buffer.from(raw).toString('utf8');
  if (!text) return { eioType: null, sioType: null, data: null, raw: text };
  const eioType = text[0];
  if (eioType === '0') {
    return { eioType: 'open', sioType: null, data: JSON.parse(text.slice(1)), raw: text };
  }
  if (eioType === '2') {
    return { eioType: 'ping', sioType: null, data: null, raw: text };
  }
  if (eioType === '3') {
    return { eioType: 'pong', sioType: null, data: null, raw: text };
  }
  if (eioType === '4') {
    const sioType = text[1] ?? '';
    const rest = text.slice(2);
    if (sioType === '0') {
      return {
        eioType: 'message',
        sioType: 'connect',
        data: rest ? JSON.parse(rest) : {},
        raw: text,
      };
    }
    if (sioType === '2') {
      const parsed = JSON.parse(rest);
      return {
        eioType: 'message',
        sioType: 'event',
        eventName: parsed[0],
        payload: parsed[1],
        data: parsed,
        raw: text,
      };
    }
    if (sioType === '4') {
      return {
        eioType: 'message',
        sioType: 'connect_error',
        data: rest ? JSON.parse(rest) : {},
        raw: text,
      };
    }
    return { eioType: 'message', sioType, data: rest, raw: text };
  }
  return { eioType, sioType: null, data: text.slice(1), raw: text };
}

export class SocketIoClient {
  constructor(baseUrl, options = {}) {
    const parsed = new URL(baseUrl);
    parsed.protocol = parsed.protocol === 'https:' ? 'wss:' : 'ws:';
    const basePath = (options.path || '/socket.io/').replace(/\/?$/, '/');
    parsed.pathname = basePath;
    parsed.search = '?EIO=4&transport=websocket';
    this.url = parsed.toString();
    this.options = options;
    this.ws = null;
    this.connected = false;
    this.eventBuffer = [];
    this.waiters = [];
  }

  async connect(timeoutMs = 5000) {
    if (typeof WebSocket !== 'function') {
      throw new Error('Node 22 native global WebSocket is required');
    }

    return new Promise((resolve, reject) => {
      let settled = false;
      const timer = setTimeout(() => {
        if (!settled) {
          settled = true;
          try {
            this.ws?.close();
          } catch {}
          reject(new Error(`Socket.IO connect timed out after ${timeoutMs}ms (${this.url})`));
        }
      }, timeoutMs);

      const wsOptions = this.options.headers ? { headers: this.options.headers } : undefined;
      this.ws = wsOptions ? new WebSocket(this.url, wsOptions) : new WebSocket(this.url);

      this.ws.addEventListener('message', (evt) => {
        const packet = decodeSocketPacket(evt.data);
        if (packet.eioType === 'ping') {
          this.ws.send('3');
          return;
        }
        if (packet.eioType === 'open') {
          this.ws.send('40');
          return;
        }
        if (packet.eioType === 'message' && packet.sioType === 'connect') {
          this.connected = true;
          if (!settled) {
            settled = true;
            clearTimeout(timer);
            resolve(packet.data);
          }
          return;
        }
        if (packet.eioType === 'message' && packet.sioType === 'connect_error') {
          if (!settled) {
            settled = true;
            clearTimeout(timer);
            reject(new Error(`Socket.IO connect_error: ${JSON.stringify(packet.data)}`));
          }
          return;
        }
        if (packet.eioType === 'message' && packet.sioType === 'event') {
          this.#dispatchEvent(packet.eventName, packet.payload);
        }
      });

      this.ws.addEventListener('error', (err) => {
        if (!settled) {
          settled = true;
          clearTimeout(timer);
          reject(new Error(`Socket.IO WebSocket error: ${err?.message || 'connection failed'}`));
        }
      });

      this.ws.addEventListener('close', (evt) => {
        this.connected = false;
        if (!settled) {
          settled = true;
          clearTimeout(timer);
          reject(new Error(`Socket.IO closed before connect (code=${evt.code}, reason=${evt.reason || ''})`));
        }
      });
    });
  }

  #dispatchEvent(eventName, payload) {
    const idx = this.waiters.findIndex((w) => w.eventName === eventName && (!w.predicate || w.predicate(payload)));
    if (idx >= 0) {
      const waiter = this.waiters.splice(idx, 1)[0];
      clearTimeout(waiter.timer);
      waiter.resolve(payload);
      return;
    }
    this.eventBuffer.push({ eventName, payload });
  }

  emit(eventName, payload) {
    if (!this.ws || this.ws.readyState !== WebSocket.OPEN) {
      throw new Error(`Socket.IO not open when emitting "${eventName}"`);
    }
    this.ws.send(encodeEventPacket(eventName, payload));
  }

  waitForEvent(eventName, timeoutMs = 5000, predicate = null) {
    const bufIdx = this.eventBuffer.findIndex(
      (e) => e.eventName === eventName && (!predicate || predicate(e.payload)),
    );
    if (bufIdx >= 0) {
      return Promise.resolve(this.eventBuffer.splice(bufIdx, 1)[0].payload);
    }

    return new Promise((resolve, reject) => {
      const waiter = { eventName, predicate, resolve, timer: null };
      waiter.timer = setTimeout(() => {
        const idx = this.waiters.indexOf(waiter);
        if (idx >= 0) this.waiters.splice(idx, 1);
        reject(new Error(`Timed out after ${timeoutMs}ms waiting for Socket.IO event "${eventName}"`));
      }, timeoutMs);
      this.waiters.push(waiter);
    });
  }

  async close() {
    for (const waiter of this.waiters.splice(0)) {
      clearTimeout(waiter.timer);
    }
    if (!this.ws) return;
    if (this.ws.readyState === WebSocket.CLOSED) return;
    await new Promise((resolve) => {
      const timer = setTimeout(resolve, 500);
      this.ws.addEventListener(
        'close',
        () => {
          clearTimeout(timer);
          resolve();
        },
        { once: true },
      );
      try {
        this.ws.close();
      } catch {
        clearTimeout(timer);
        resolve();
      }
    });
    this.connected = false;
  }
}
