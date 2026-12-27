/**
 * Minimal STOMP 1.2 client over a native WebSocket.
 *
 * The backend (Spring `SimpleBroker`) expects the JWT in the CONNECT frame's
 * `Authorization` native header, so a plain WebSocket is enough — no SockJS.
 * Heartbeats are disabled (`heart-beat:0,0`) because the server does not
 * negotiate them.
 */

const NULL = '\u0000';

const encodeFrame = (command, headers = {}, body = '') => {
  const headerBlock = Object.entries(headers)
    .filter(([, value]) => value !== undefined && value !== null)
    .map(([key, value]) => `${key}:${value}`)
    .join('\n');
  return `${command}\n${headerBlock}\n\n${body}${NULL}`;
};

const parseFrames = (raw) =>
  raw
    .split(NULL)
    .map((chunk) => chunk.replace(/^\n+/, ''))
    .filter((chunk) => chunk.trim().length > 0)
    .map((chunk) => {
      const separator = chunk.indexOf('\n\n');
      const head = separator === -1 ? chunk : chunk.slice(0, separator);
      const body = separator === -1 ? '' : chunk.slice(separator + 2);
      const [command, ...headerLines] = head.split('\n');
      const headers = {};
      headerLines.forEach((line) => {
        const idx = line.indexOf(':');
        if (idx > 0) {
          headers[line.slice(0, idx)] = line.slice(idx + 1);
        }
      });
      return { command: command.trim(), headers, body };
    });

export class StompClient {
  constructor(url, { token, onConnect, onError, onClose } = {}) {
    this.url = url;
    this.token = token;
    this.onConnect = onConnect;
    this.onError = onError;
    this.onClose = onClose;

    this.socket = null;
    this.connected = false;
    this.closedByUser = false;
    this.subscriptions = new Map();
    this.pendingSubscriptions = [];
    this.sequence = 0;
    this.buffer = '';
    this.reconnectTimer = null;
    this.reconnectAttempts = 0;
  }

  connect() {
    if (this.socket && (this.socket.readyState === WebSocket.OPEN || this.socket.readyState === WebSocket.CONNECTING)) {
      return;
    }

    this.socket = new WebSocket(this.url);

    this.socket.onopen = () => {
      this.socket.send(
        encodeFrame('CONNECT', {
          'accept-version': '1.2',
          'heart-beat': '0,0',
          Authorization: `Bearer ${this.token}`,
        })
      );
    };

    this.socket.onmessage = (event) => {
      this.buffer += typeof event.data === 'string' ? event.data : '';
      if (!this.buffer.includes(NULL)) {
        return;
      }
      const frames = parseFrames(this.buffer);
      this.buffer = '';
      frames.forEach((frame) => this.handleFrame(frame));
    };

    this.socket.onerror = () => {
      // The close handler reports the failure; browsers give no extra detail here.
    };

    this.socket.onclose = (event) => {
      this.connected = false;
      if (this.closedByUser) {
        return;
      }
      if (this.onClose) {
        this.onClose(event);
      }
      if (this.reconnectAttempts < 5) {
        const delay = Math.min(1000 * 2 ** this.reconnectAttempts, 15000);
        this.reconnectAttempts += 1;
        this.reconnectTimer = setTimeout(() => this.connect(), delay);
      }
    };
  }

  handleFrame(frame) {
    if (frame.command === 'CONNECTED') {
      this.connected = true;
      this.reconnectAttempts = 0;
      if (this.onConnect) {
        this.onConnect();
      }
      this.pendingSubscriptions.splice(0).forEach((sub) => this.subscribe(sub.destination, sub.handler));
      return;
    }

    if (frame.command === 'MESSAGE') {
      const handler = this.subscriptions.get(frame.headers.subscription);
      if (handler) {
        let payload = frame.body;
        try {
          payload = frame.body ? JSON.parse(frame.body) : null;
        } catch {
          // Keep the raw body when it is not JSON.
        }
        handler(payload, frame.headers);
      }
      return;
    }

    if (frame.command === 'ERROR' && this.onError) {
      this.onError(frame.headers.message || frame.body || 'STOMP error');
    }
  }

  subscribe(destination, handler) {
    if (!this.connected) {
      this.pendingSubscriptions.push({ destination, handler });
      return null;
    }
    const id = `sub-${++this.sequence}`;
    this.subscriptions.set(id, handler);
    this.socket.send(encodeFrame('SUBSCRIBE', { id, destination, ack: 'auto' }));
    return id;
  }

  publish(destination, payload) {
    if (!this.connected || !this.socket || this.socket.readyState !== WebSocket.OPEN) {
      return false;
    }
    this.socket.send(
      encodeFrame('SEND', { destination, 'content-type': 'application/json' }, JSON.stringify(payload))
    );
    return true;
  }

  disconnect() {
    this.closedByUser = true;
    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
    if (this.socket && this.socket.readyState === WebSocket.OPEN && this.connected) {
      this.socket.send(encodeFrame('DISCONNECT', {}));
    }
    this.connected = false;
    this.subscriptions.clear();
    this.pendingSubscriptions = [];
    if (this.socket) {
      this.socket.onclose = null;
      this.socket.close();
      this.socket = null;
    }
  }
}
