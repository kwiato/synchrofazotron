import { useEffect, useRef, useState } from 'preact/hooks';
import { useSwipe, useVolumes } from '../hooks.js';
import { useStatus } from '../status.jsx';
import { useI18n } from '../i18n.jsx';
import { apiPost } from '../api.js';
import { primary, srcSub } from '../util.js';
import { usePending, pendingStart, pendingClear } from '../pending.js';
import { goHome } from '../router.jsx';
import { Eq } from './Eq.jsx';
import { useToast } from './Toast.jsx';
import { VolumeSlider } from './VolumeSlider.jsx';

// Bottom player bar + the expandable sources sheet. Ported from common.js;
// the sheet open/closed state is now local component state instead of a class
// toggle on a DOM node.
const fmtTime = (s) => {
  s = Math.max(0, Math.round(s));
  return Math.floor(s / 60) + ':' + ('0' + (s % 60)).slice(-2);
};

export function PlayerBar() {
  const { status, refresh, applySources } = useStatus();
  const toast = useToast();
  const { t } = useI18n();
  const [open, setOpen] = useState(false);

  const p = primary(status);
  const ctrlOff = !(p && p.controllable && p.id);
  const sources = (status && status.sources) || [];
  const owners = (status && status.dac_owners) || [];

  // Wi-Fi + Bluetooth at a glance, shown at the top of the sources sheet.
  // Reads the shared /api/status poll, so it costs no extra requests.
  const ssid = (status && status.wifi_ssid) || '';
  const pairLeft = (status && status.pair_seconds_left) || 0;
  const btConn = (status && status.connected) || [];
  const btPowered = !!(status && status.bt_powered);
  const bt = pairLeft > 0
    ? { text: t('st_bt_pairing') + ' ' + pairLeft + 's', dot: 'warn' }
    : btConn.length
      ? { text: btConn.map((d) => d.name).join(', '), dot: 'on' }
      : { text: btPowered ? t('st_bt_ready') : t('st_bt_off'), dot: btPowered ? '' : 'err' };

  // Feedback ring on the play button: on while an action is pending, cleared
  // as soon as the polled status differs from the snapshot taken at the tap.
  const pending = usePending();
  const sig = p ? `${p.id}|${p.playing}|${p.detail || ''}` : '';
  const base = useRef(null);
  useEffect(() => {
    if (!pending) { base.current = null; return; }
    if (base.current == null) base.current = sig;         // snapshot at start
    else if (sig !== base.current) pendingClear();        // the device moved
  }, [pending, sig]);

  // Track progress: LMS reports position/duration with every status poll
  // (duration 0 = live radio stream, no slider then). The position ticks
  // locally between polls; a drag in progress is never stomped by a poll.
  const dur = (p && p.id === 'lms' && p.duration) || 0;
  const seekable = dur > 0 && !!(p && p.can_seek);
  const [pos, setPos] = useState(0);
  const drag = useRef(false);
  useEffect(() => {
    if (!drag.current) setPos((p && p.position) || 0);
  }, [status]);
  useEffect(() => {
    if (!seekable || !(p && p.playing)) return undefined;
    const id = setInterval(() => {
      if (!drag.current) setPos((v) => Math.min(v + 1, dur));
    }, 1000);
    return () => clearInterval(id);
  }, [seekable, p && p.playing, dur]);
  const seek = async (v) => {
    drag.current = false;
    setPos(v);
    try { await apiPost('/api/lms/seek', { seconds: v }); } catch { /* ignore */ }
    setTimeout(refresh, 500);
  };

  // The device answers with the state it reads back after the command, so the
  // button shows what really happened. Until then it only shows "working".
  const ctrl = async (id, action) => {
    pendingStart();
    try {
      const r = await apiPost('/api/control', { source: id, action });
      if (r.sources) applySources(r.sources);          // panels before 0.71: only ok
      if (!r.ok || r.confirmed === false) { pendingClear(); toast(t('ctrl_fail'), 'danger'); }
      else if (r.confirmed && (action === 'play' || action === 'pause')) pendingClear();
    } catch { pendingClear(); toast(t('js_conn_error'), 'danger'); }
    setTimeout(refresh, 500);
  };
  // says what is meant, going by what the screen shows: a "toggle" could do the
  // opposite when somebody else was quicker
  const toggle = (x) => ctrl(x.id, x.playing ? 'pause' : 'play');
  const ctrlPrimary = (action) => { if (!ctrlOff) ctrl(p.id, action); };
  const swipe = useSwipe({ onUp: () => setOpen(true), onDown: () => setOpen(false) });

  // Volume for the active source, shown in the sources sheet. Re-read the live
  // level whenever the sheet opens (the phone may have moved it meanwhile).
  const { volumes, setVolume, reload: reloadVol } = useVolumes();
  useEffect(() => { if (open) reloadVol(); }, [open, reloadVol]);
  const volId = p && p.id;
  const showVol = volId && volId in volumes;

  // The outlined box at the bottom groups everything about current playback:
  // the followed source's row, its volume, and the output state on the border.
  const others = p ? sources.filter((x) => x !== p) : sources;
  const live = !!(p && p.playing) || owners.some((o) => o.running);
  const srow = (x) => {
    const off = !(x.controllable && x.id);
    return (
      <div class="srow" key={x.id || x.name}>
        <div class="info">
          <Eq n={3} on={x.playing} />{' '}
          <b>{x.name}</b> — {x.state}
          {x.detail && <div class="det">{x.detail}</div>}
        </div>
        <button class={'tbtn' + (x.playing ? ' playing' : '')}
                disabled={off} title={off ? t('js_ctrl_hint') : ''}
                onClick={() => !off && toggle(x)}>
          <i class={'ico ' + (x.playing ? 'ico-pause' : 'ico-play')} aria-hidden="true"></i>
        </button>
      </div>
    );
  };

  return (
    <div class="playerbar">
      <div class={'pbwrap' + (open ? ' open' : '')} {...swipe}>
        <div class="sheet">
          <div class="sheet-status">
            <span class="ss-item">
              <i class="ico ico-wifi" aria-hidden="true"></i>
              <i class={'dot ' + (ssid ? 'on' : 'err')}></i>
              <span class="ss-val">{ssid || t('st_wifi_off')}</span>
            </span>
            <span class="ss-item">
              <i class="ico ico-bt" aria-hidden="true"></i>
              <i class={'dot ' + bt.dot}></i>
              <span class="ss-val">{bt.text}</span>
            </span>
          </div>
          <div class="sheet-head">{t('sheet_sources')}</div>
          <div>
            {sources.length === 0
              ? <p class="muted">{t('js_silence')}</p>
              : others.map(srow)}
          </div>
          {(p || owners.length > 0)
            ? (
                <div class="dac-owner">
                  <span class="dac-owner-state">{live ? t('state_playing') : t('js_dac_hold')}</span>
                  {p
                    ? srow(p)
                    : owners.map((o) => <div class="dac-owner-label" key={o.unit}>{o.label}</div>)}
                  {p && showVol && (
                    <VolumeSlider value={volumes[volId]} label={p.name}
                                  onInput={(val) => setVolume(volId, val)} />
                  )}
                </div>
              )
            : <p class="muted small">{t('js_dac_free')}</p>}
        </div>

        {/* homepage gesture: a tap on the bar itself (not its buttons/slider) shows Now Playing */}
        <div class="inner" onClick={(e) => { if (!e.target.closest('button,input')) goHome(); }}>
          <button class="iconbtn arrow" onClick={() => setOpen((o) => !o)}
                  title={t('sheet_sources')} aria-label={t('sheet_sources')}>
            <i class="ico ico-chev" aria-hidden="true"></i>
          </button>
          <Eq n={3} on={!!(p && p.playing)} />
          <div class="pb-info">
            <div class="pb-title">{p ? (p.detail || p.name) : t('js_silence')}</div>
            <div class="pb-sub muted">{p ? srcSub(p) : ''}</div>
          </div>
          <button class="pbskip" disabled={ctrlOff} aria-label="prev"
                  onClick={() => ctrlPrimary('prev')}>
            <i class="ico ico-prev" aria-hidden="true"></i>
          </button>
          <button class="playbtn" disabled={ctrlOff} title={ctrlOff ? t('js_ctrl_hint') : ''}
                  onClick={() => { if (!ctrlOff) toggle(p); }}>
            {pending && <span class="pb-spin" aria-hidden="true"></span>}
            <i class={'ico ico-lg ' + (p && p.playing ? 'ico-pause' : 'ico-play')} aria-hidden="true"></i>
          </button>
          <button class="pbskip" disabled={ctrlOff} aria-label="next"
                  onClick={() => ctrlPrimary('next')}>
            <i class="ico ico-next" aria-hidden="true"></i>
          </button>
          {seekable && (
            <div class="pb-seek">
              <span class="pb-time">{fmtTime(pos)}</span>
              <input type="range" min="0" max={Math.round(dur)} value={Math.round(pos)}
                     aria-label="seek"
                     onPointerDown={() => { drag.current = true; }}
                     onInput={(e) => { drag.current = true; setPos(+e.currentTarget.value); }}
                     onChange={(e) => seek(+e.currentTarget.value)} />
              <span class="pb-time">{fmtTime(dur)}</span>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
