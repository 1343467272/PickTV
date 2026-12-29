// API 与 SSE 连接

export async function api(path, { method = 'GET', body, timeout = 45000 } = {}) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeout);
  let res;
  try {
    const url = path.startsWith('/api/') ? path : '/api' + path;
    res = await fetch(url, {
      method,
      headers: body === undefined ? {} : { 'Content-Type': 'application/json' },
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: controller.signal,
    });
  } catch (error) {
    clearTimeout(timer);
    if (error && error.name === 'AbortError') throw new Error('请求超时，请稍后重试');
    throw new Error('无法连接到 PickTV WebUI 服务，请确认服务仍在运行');
  }
  try {
    const text = await res.text();
    let data = null;
    if (text) {
      try { data = JSON.parse(text); } catch (e) { data = null; }
    }
    if (!res.ok) {
      const message = (data && (data.error || data.message)) || `请求失败（HTTP ${res.status}）`;
      const error = new Error(message);
      error.status = res.status;
      error.data = data;
      throw error;
    }
    return data;
  } finally {
    clearTimeout(timer);
  }
}

export const get = (path, opts) => api(path, Object.assign({ method: 'GET' }, opts || {}));
export const post = (path, body, opts) => api(path, Object.assign({ method: 'POST', body: body === undefined ? {} : body }, opts || {}));
export const put = (path, body, opts) => api(path, Object.assign({ method: 'PUT', body: body === undefined ? {} : body }, opts || {}));

/**
 * POST 并逐行读取 NDJSON 流式响应（用于聚合搜索渐进式返回）。
 * onEvent 会在每解析出一条 JSON 事件时同步调用。
 */
export async function postStream(path, body, { onEvent, signal } = {}) {
  const url = path.startsWith('/api/') ? path : '/api' + path;
  let res;
  try {
    res = await fetch(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body === undefined ? {} : body),
      signal,
    });
  } catch (error) {
    if (error && (error.name === 'AbortError' || (signal && signal.aborted))) {
      const aborted = new Error('已取消');
      aborted.name = 'AbortError';
      throw aborted;
    }
    throw new Error('无法连接到 PickTV WebUI 服务，请确认服务仍在运行');
  }
  if (!res.ok) {
    let text = '';
    try { text = await res.text(); } catch (e) { text = ''; }
    let data = null;
    try { data = JSON.parse(text); } catch (e) { data = null; }
    const message = (data && (data.error || data.message)) || `请求失败（HTTP ${res.status}）`;
    const error = new Error(message);
    error.status = res.status;
    throw error;
  }
  const emit = (line) => {
    const trimmed = line.trim();
    if (!trimmed) return;
    let payload;
    try { payload = JSON.parse(trimmed); } catch (e) { return; }
    if (typeof onEvent === 'function') onEvent(payload);
  };
  if (!res.body || typeof res.body.getReader !== 'function') {
    const text = await res.text();
    text.split('\n').forEach(emit);
    return res;
  }
  const reader = res.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      let index;
      while ((index = buffer.indexOf('\n')) >= 0) {
        emit(buffer.slice(0, index));
        buffer = buffer.slice(index + 1);
      }
    }
    buffer += decoder.decode();
    if (buffer.trim()) emit(buffer);
  } catch (error) {
    try { reader.cancel(); } catch (e) { /* ignore */ }
    if ((error && error.name === 'AbortError') || (signal && signal.aborted)) {
      const aborted = new Error('已取消');
      aborted.name = 'AbortError';
      throw aborted;
    }
    throw new Error('搜索连接中断，请重试');
  }
  return res;
}

/**
 * 跟踪 WebUI 窗口连接：页面打开期间保持 /api/window SSE，窗口/标签页关闭或离开页面时断开。
 * 仅切换页面可见性（最小化/切到后台）不会触发，因此配合 --exit-on-window-close
 * 时最小化不会关闭后端。
 */
export function watchWindow() {
  let source = null;
  const connect = () => {
    try {
      source = new EventSource('/api/window');
    } catch (e) {
      source = null;
    }
  };
  connect();
  return {
    close() {
      if (!source) return;
      const s = source;
      source = null;
      try { s.close(); } catch (e) { /* ignore */ }
    },
    reconnect() {
      if (source) return;
      connect();
    },
  };
}

export function connectEvents(handlers) {
  let source = null;
  let retry = 0;
  const connect = () => {
    try {
      source = new EventSource('/api/events');
    } catch (e) {
      schedule();
      return;
    }
    source.onopen = () => {
      retry = 0;
      handlers.connection && handlers.connection(true);
    };
    source.onmessage = (event) => {
      let payload;
      try { payload = JSON.parse(event.data); } catch (e) { return; }
      if (!payload || !payload.type) return;
      const fn = handlers[payload.type];
      if (typeof fn === 'function') {
        try { fn(payload.data); } catch (error) { console.error('event handler error', error); }
      }
    };
    source.onerror = () => {
      handlers.connection && handlers.connection(false);
      try { source.close(); } catch (e) { /* ignore */ }
      schedule();
    };
  };
  const schedule = () => {
    const delay = Math.min(5000, 500 * Math.pow(1.6, retry++));
    setTimeout(connect, delay);
  };
  connect();
  return { close: () => { try { source && source.close(); } catch (e) { /* ignore */ } } };
}
