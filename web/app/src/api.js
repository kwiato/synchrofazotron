// Thin wrappers over the panel's JSON API. This is the entire contract between
// the UI and the device — the same module works unchanged when the bundle runs
// in a WebView / Capacitor shell pointed at the Pi. apiUrl() (host.js) resolves
// the path against the selected device: same-origin on the web, http://<ip>:8787
// in the app.
import { apiUrl } from './host.js';

// Every request has a deadline: with the Pi off the network a fetch otherwise
// hangs for the browser's TCP timeout (tens of seconds, minutes on Android),
// polls stack up behind it and buttons stay "busy" forever.
async function timed(path, init, ms) {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), ms);
  try {
    return await fetch(apiUrl(path), { ...init, signal: ctrl.signal });
  } finally {
    clearTimeout(timer);
  }
}

export async function apiGet(path, ms = 10000) {
  const r = await timed(path, { cache: 'no-store' }, ms);
  if (!r.ok) throw new Error(`${path} -> ${r.status}`);
  return r.json();
}

// 40 s: a Bluetooth connect legitimately takes up to ~25 s on the device.
export async function apiPost(path, body, ms = 40000) {
  const r = await timed(path, {
    method: 'POST',
    headers: body ? { 'Content-Type': 'application/json' } : undefined,
    body: body ? JSON.stringify(body) : undefined,
  }, ms);
  let data = null;
  try { data = await r.json(); } catch { /* not JSON */ }
  // The panel answers failures as JSON ({ok:false, message}); an error status
  // with no JSON body is a real failure the caller must not read as success.
  if (!r.ok && !data) throw new Error(`${path} -> ${r.status}`);
  return data || {};
}
