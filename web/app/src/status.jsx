import { createContext } from 'preact';
import { useCallback, useContext, useEffect, useRef, useState } from 'preact/hooks';
import { apiGet } from './api.js';

// One /api/status poll shared by the whole app (header pair countdown, player
// bar, now-playing) — same 3s cadence as the old panel, but a single request
// instead of the page re-fetching from several places.
//
// `offline` turns true after a few failed polls in a row: the last status is
// kept (no blank UI on a hiccup) but views can tell it is stale. The pairing
// countdown ticks locally between polls and runs out on its own — it used to
// freeze at the last value ("160s" forever) when the Pi dropped off Wi-Fi.

const StatusContext = createContext({ status: null, offline: false, refresh: () => {}, applySources: () => {} });

const OFFLINE_AFTER = 3;    // failed polls in a row

export function StatusProvider({ children }) {
  const [status, setStatus] = useState(null);
  const [offline, setOffline] = useState(false);
  const fails = useRef(0);
  const pairEnd = useRef(0);          // local clock time the pairing window ends
  const inFlight = useRef(false);

  const refresh = useCallback(async () => {
    if (inFlight.current) return;     // never stack polls behind a slow device
    inFlight.current = true;
    try {
      const s = await apiGet('/api/status');
      pairEnd.current = Date.now() + (s.pair_seconds_left || 0) * 1000;
      fails.current = 0;
      setOffline(false);
      setStatus(s);
    } catch {
      if (++fails.current >= OFFLINE_AFTER) setOffline(true);
    } finally {
      inFlight.current = false;
    }
  }, []);

  useEffect(() => {
    refresh();
    const id = setInterval(refresh, 3000);
    return () => clearInterval(id);
  }, [refresh]);

  // the state a command answers with (POST /api/control): shown at once,
  // without waiting for the next poll
  const applySources = useCallback((sources) => {
    setStatus((s) => s && { ...s, sources, playing_count: sources.filter((x) => x.playing).length });
  }, []);

  // local 1 s tick of the pairing countdown
  useEffect(() => {
    const id = setInterval(() => {
      setStatus((s) => {
        if (!s || !s.pair_seconds_left) return s;
        const left = Math.max(0, Math.round((pairEnd.current - Date.now()) / 1000));
        return left === s.pair_seconds_left ? s : { ...s, pair_seconds_left: left };
      });
    }, 1000);
    return () => clearInterval(id);
  }, []);

  return (
    <StatusContext.Provider value={{ status, offline, refresh, applySources }}>
      {children}
    </StatusContext.Provider>
  );
}

export const useStatus = () => useContext(StatusContext);
