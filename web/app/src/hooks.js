import { useCallback, useEffect, useRef, useState } from 'preact/hooks';
import { apiGet, apiPost } from './api.js';
import { apiUrl } from './host.js';
import { nativeAppInfo } from './appversion.js';
import { dropSpin, dropDone } from './update.js';
import { askConfirm } from './confirm.js';

// {version, build} of the installed native app (matches Google Play), or null on
// the web build / before it resolves. Read once on mount.
export function useNativeAppInfo() {
  const [info, setInfo] = useState(null);
  useEffect(() => { nativeAppInfo().then(setInfo); }, []);
  return info;
}

// Lightweight touch-swipe detector. Spread the returned handlers onto an element
// ({...useSwipe({ onLeft, onRight, onUp, onDown })}); the matching callback fires
// on a deliberate flick. Axis dominance (1.4×) + a distance threshold keep it
// from stealing vertical scrolls or firing on taps. We never preventDefault, so
// native scrolling and clicks still work.
export function useSwipe({ onLeft, onRight, onUp, onDown, threshold = 50 } = {}) {
  const start = useRef(null);
  const onTouchStart = (e) => {
    const t = e.touches[0];
    start.current = t ? { x: t.clientX, y: t.clientY, at: Date.now() } : null;
  };
  const onTouchEnd = (e) => {
    const s = start.current;
    start.current = null;
    const t = e.changedTouches[0];
    if (!s || !t || Date.now() - s.at > 700) return;   // stale or too slow to be a flick
    const dx = t.clientX - s.x, dy = t.clientY - s.y;
    const ax = Math.abs(dx), ay = Math.abs(dy);
    const fire = (fn) => { if (fn) fn(); };
    if (ax > ay * 1.4 && ax > threshold) fire(dx < 0 ? onLeft : onRight);
    else if (ay > ax * 1.4 && ay > threshold) fire(dy < 0 ? onUp : onDown);
  };
  return { onTouchStart, onTouchEnd };
}

// Fetch a JSON endpoint on mount and (optionally) on an interval. Returns the
// last payload plus a manual reload(). Last value is kept on error, matching the
// old panel's "don't blank the UI on a hiccup" behaviour.
export function useApi(path, interval) {
  const [data, setData] = useState(null);
  const inFlight = useRef(false);
  const reload = useCallback(async () => {
    if (inFlight.current) return;   // a slow device must not stack up polls
    inFlight.current = true;
    try { setData(await apiGet(path)); } catch { /* keep last */ }
    finally { inFlight.current = false; }
  }, [path]);
  useEffect(() => {
    reload();
    if (!interval) return undefined;
    const id = setInterval(reload, interval);
    return () => clearInterval(id);
  }, [reload, interval]);
  return [data, reload];
}

// Per-source volume (0-100). Fetches /api/volume (only sources controllable
// right now appear), and setVolume() updates the UI immediately while trailing-
// throttling the POST so dragging a slider doesn't flood the player APIs.
export function useVolumes() {
  const [volumes, setVolumes] = useState({});
  const timers = useRef({});
  const reload = useCallback(async () => {
    try { setVolumes((await apiGet('/api/volume')).volumes || {}); } catch { /* keep */ }
  }, []);
  useEffect(() => { reload(); }, [reload]);
  // changed with the phone's volume keys (remotemedia.js)
  useEffect(() => {
    const on = (e) => setVolumes((cur) => ({ ...cur, [e.detail.source]: e.detail.value }));
    window.addEventListener('sfz-volume', on);
    return () => window.removeEventListener('sfz-volume', on);
  }, []);
  const setVolume = useCallback((source, value) => {
    const v = Math.max(0, Math.min(100, Math.round(value)));
    setVolumes((cur) => ({ ...cur, [source]: v }));
    clearTimeout(timers.current[source]);
    timers.current[source] = setTimeout(() => {
      apiPost('/api/volume', { source, value: v }).catch(() => {});
    }, 120);
  }, []);
  useEffect(() => () => Object.values(timers.current).forEach(clearTimeout), []);
  return { volumes, setVolume, reload };
}

// Polls /healthz until the device goes down and comes back (reboot / update),
// then fires done(true). After ~4 min it gives up with done(false) so spinners
// never hang — and so a device that never went down (or never came back) is
// not reported as a finished restart.
export function watchComeBack(done) {
  let wentDown = false;
  let busy = false;
  let finished = false;
  const started = Date.now();
  const finish = (ok) => {
    if (finished) return;             // overlapping ticks must not fire twice
    finished = true;
    clearInterval(iv);
    done(ok);
  };
  const iv = setInterval(async () => {
    if (busy || finished) return;
    busy = true;
    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort(), 2500);
    try {
      const r = await fetch(apiUrl('/healthz'), { cache: 'no-store', signal: ctrl.signal });
      if (r.ok && wentDown) finish(true);
    } catch { wentDown = true; }        // unreachable -> restarting
    clearTimeout(timer);
    busy = false;
    if (Date.now() - started > 240000) finish(false);
  }, 3000);
}

// Shared reboot flow (used by the reboot card and the audio card's reboot
// button): confirm, POST, then wait for the device to return. Progress lives
// in the global droplet (update.js), so it survives navigation like updates.
export async function doReboot({ t, onStart, onDone }) {
  if (!(await askConfirm({ text: t('js_reboot_confirm'), ok: t('confirm_reboot') }))) return;
  if (onStart) onStart();
  dropSpin('js_rebooting');
  try {
    const r = await apiPost('/api/reboot', undefined, 8000);
    if (r && r.ok === false) {          // the device refused: nothing restarts
      if (onDone) onDone();
      dropDone('reboot_fail_toast', { tone: 'danger' });
      return;
    }
  } catch { /* no answer: it may already be going down — watch for it */ }
  watchComeBack((ok) => {
    if (onDone) onDone();
    if (ok) dropDone('reboot_done_toast', { reloadMs: 1900 });
    else dropDone('reboot_fail_toast', { tone: 'danger' });
  });
}
