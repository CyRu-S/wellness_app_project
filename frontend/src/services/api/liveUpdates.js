import { API_URL } from './client';
import { invalidateCachedResponses } from './responseCache';

const KNOWN_TAGS = new Set(['today', 'meals', 'history', 'plan', 'activity', 'profile', 'notifications', 'directory',
  'access', 'shared', 'journal', 'attention', 'leaderboard', 'hydration', 'products']);

export function parseLiveChange(data) {
  try {
    const value = JSON.parse(data);
    if (value && typeof value === 'object' && value.revision != null) {
      const tags = Array.isArray(value.tags) && value.tags.length && value.tags.every((tag) => KNOWN_TAGS.has(tag)) ? value.tags : null;
      return { revision: String(value.revision), tags };
    }
  } catch { /* Older servers send a plain revision. */ }
  return { revision: data, tags: null };
}

// One shared authenticated stream per focused account. XMLHttpRequest supports
// incremental text on both React Native and browsers without a native plugin.
let session = null;

function start(token) {
  const state = { token, listeners: new Set(), xhr: null, timer: null, stopped: false, revision: null, failures: 0 };
  const connect = () => {
    if (state.stopped) return;
    const xhr = new XMLHttpRequest();
    state.xhr = xhr;
    let offset = 0, buffer = '', finished = false;
    const finish = () => {
      if (finished || state.stopped) return;
      finished = true;
      // Invalid sessions must sign in again; do not hammer an unauthorized endpoint.
      if ([401, 403].includes(xhr.status)) {
        invalidateCachedResponses();
        state.listeners.forEach((listener) => listener(null, xhr.status));
        return;
      }
      state.failures += 1;
      state.timer = setTimeout(connect, Math.min(60000, 1000 * (2 ** Math.min(state.failures, 6))));
    };
    const consume = () => {
      if (state.stopped || xhr.status !== 200) return;
      const text = xhr.responseText || '';
      buffer = (buffer + text.slice(offset)).replace(/\r\n/g, '\n'); offset = text.length;
      let end;
      while ((end = buffer.indexOf('\n\n')) >= 0) {
        const frame = buffer.slice(0, end); buffer = buffer.slice(end + 2);
        const event = frame.match(/^event:\s*(.+)$/m)?.[1];
        const data = frame.match(/^data:\s*(.+)$/m)?.[1];
        if (!['ready', 'changed'].includes(event) || !data) continue;
        const { revision, tags } = parseLiveChange(data);
        state.failures = 0;
        if (state.revision !== revision) {
          const initialReady = event === 'ready' && state.revision === null;
          state.revision = revision;
          if (!initialReady) {
            // Reconnection has no replay log, so reconcile all domains on ready.
            const affected = event === 'ready' ? null : tags;
            invalidateCachedResponses(affected);
            state.listeners.forEach((listener) => listener(affected));
          }
        }
      }
      // Server rotates streams after five minutes. Also bound retained XHR text
      // if many check-ins arrive before that timeout.
      if (offset > 262144) { finish(); xhr.abort(); }
    };
    xhr.open('GET', `${API_URL}/live/updates`, true);
    xhr.setRequestHeader('Authorization', `Bearer ${token}`);
    xhr.setRequestHeader('Accept', 'text/event-stream');
    xhr.timeout = 330000;
    xhr.onprogress = consume;
    xhr.onreadystatechange = () => { if (xhr.readyState === 3 || xhr.readyState === 4) consume(); };
    xhr.onload = finish; xhr.onerror = finish; xhr.ontimeout = finish;
    try { xhr.send(); } catch { finish(); }
  };
  state.connect = connect;
  return state;
}

export function subscribeLiveUpdates(token, listener) {
  if (!token || typeof XMLHttpRequest === 'undefined') return () => {};
  if (session && session.token !== token) stop(session);
  const fresh = !session;
  if (fresh) session = start(token);
  const current = session;
  current.listeners.add(listener);
  if (fresh) current.connect();
  return () => {
    current.listeners.delete(listener);
    if (!current.listeners.size) stop(current);
  };
}

function stop(current) {
  current.stopped = true;
  clearTimeout(current.timer);
  current.xhr?.abort();
  current.listeners.clear();
  if (session === current) session = null;
}
