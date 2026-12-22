// Android media controls and volume keys (app build only; native side:
// RemoteMediaPlugin.java + RemoteMediaService.java).
//
// The service follows the device by itself once it runs, so all the UI does is
// start it when something begins to play. Android lets an app start such a
// service only while it is on screen, hence the visibility handling.
import { registerPlugin } from '@capacitor/core';
import { useEffect, useRef, useState } from 'preact/hooks';
import { IS_APP, apiBase } from './host.js';
import { apiPost } from './api.js';
import { useStatus } from './status.jsx';
import { useI18n } from './i18n.jsx';
import { useToast } from './components/Toast.jsx';
import { primary } from './util.js';

const RemoteMedia = registerPlugin('RemoteMedia');
const STEP = 5;                               // keep in sync with VOLUME_STEP (service)

// Sources we show controls for. Not Bluetooth: that is usually this very phone,
// whose player has its own controls and whose volume keys already work.
const OURS = ['lms', 'airplay'];

export function stopRemoteMedia() {
  if (IS_APP) RemoteMedia.stop().catch(() => {});
}

function useMediaControls(status) {
  const [visible, setVisible] = useState(!document.hidden);
  useEffect(() => {
    const on = () => setVisible(!document.hidden);
    document.addEventListener('visibilitychange', on);
    return () => document.removeEventListener('visibilitychange', on);
  }, []);
  const p = primary(status);
  const id = p && p.playing && p.controllable && OURS.includes(p.id) ? p.id : '';
  useEffect(() => {
    if (!IS_APP || !id || !visible || !apiBase()) return;
    RemoteMedia.start({
      base: apiBase(), source: id, title: p.detail || p.name, artist: p.artist || '',
    }).catch(() => { /* left the screen meanwhile; retried on return */ });
  }, [id, visible]);
}

function useVolumeKeys(status) {
  const { t } = useI18n();
  const toast = useToast();
  const p = primary(status);
  const id = p && p.controllable && OURS.includes(p.id) ? p.id : '';
  const show = useRef(null);
  show.current = (v) => toast(`${t('vol_head')}: ${v}%`);

  useEffect(() => {
    if (!IS_APP || !id) return undefined;
    // Holding a key fires a stream of events: one request at a time, the steps
    // that pile up meanwhile go together in the next one.
    let steps = 0;
    let busy = false;
    let gone = false;
    const flush = async () => {
      if (busy || !steps) return;
      const delta = steps * STEP;
      steps = 0;
      busy = true;
      try {
        const r = await apiPost('/api/volume', { source: id, delta }, 5000);
        if (!gone && r.ok && r.value != null) {
          show.current(r.value);
          // the slider in the sources sheet (useVolumes) follows
          window.dispatchEvent(new CustomEvent('sfz-volume', { detail: { source: id, value: r.value } }));
        }
      } catch { /* device out of reach */ }
      busy = false;
      if (!gone) flush();
    };
    const sub = RemoteMedia.addListener('volumeKey', ({ direction }) => {
      steps += direction;
      flush();
    });
    return () => {
      gone = true;
      Promise.resolve(sub).then((s) => s.remove()).catch(() => {});
    };
  }, [id]);
}

// Mounted once, in Shell. Renders nothing; does nothing on the web.
export function RemoteMediaBridge() {
  const { status } = useStatus();
  useMediaControls(status);
  useVolumeKeys(status);
  return null;
}
