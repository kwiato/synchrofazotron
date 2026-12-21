import { useState } from 'preact/hooks';
import { useStatus } from '../status.jsx';
import { useI18n } from '../i18n.jsx';
import { apiPost } from '../api.js';
import { goHome, navigate, useRoute } from '../router.jsx';
import { RingMark } from './ConsoleLogo.jsx';
import { useToast } from './Toast.jsx';
import { useUpdate, dropHide } from '../update.js';

export function Header() {
  const { status, refresh } = useStatus();
  const { t, device } = useI18n();
  const route = useRoute();
  const [busy, setBusy] = useState(false);
  const toast = useToast();
  const { drop } = useUpdate();
  // a spinning pill (update, reboot) that the user swiped away: still running
  const bgWork = !!(drop && drop.open && drop.spinner && drop.hidden);
  const bgLabel = bgWork ? (drop.text || t(drop.key)) : '';

  const left = (status && status.pair_seconds_left) || 0;
  const onSettings = route === '/settings';
  const btName = (status && status.connected && status.connected[0] && status.connected[0].name) || '';

  const pair = async () => {
    setBusy(true);
    // say so when pairing mode did not come on (Bluetooth off, Pi unreachable)
    // — a silent failure looks exactly like "the Pi is not visible"
    try {
      const r = await apiPost('/api/pair');
      if (r && r.ok === false) toast(r.message || t('pair_fail'), 'danger');
    } catch { toast(t('pair_fail'), 'danger'); }
    setBusy(false);
    refresh();
  };

  return (
    <header class="top">
      <h1 class="brand">
        {/* homepage: also forces the Now tab (href alone wouldn't switch it) */}
        <a href="#/" aria-label={device} onClick={(e) => { e.preventDefault(); goHome(); }}>
          <RingMark class="brand-mark" />
          <span class="brand-name">{device}</span>
        </a>
      </h1>
      <div class="topbtns">
        {bgWork && (
          <button class="iconbtn bgwork" onClick={() => dropHide(false)}
                  title={bgLabel} aria-label={bgLabel}>
            <span class="spinner" aria-hidden="true"></span>
          </button>
        )}
        <button class={'iconbtn' + (left > 0 || btName ? ' active' : '')} disabled={busy}
                onClick={pair} title={t('bt_button')} aria-label={t('bt_button')}>
          <i class="ico ico-bt" aria-hidden="true"></i>
          {left > 0 && <span class="lbl">{left}s</span>}
        </button>
        <button class={'iconbtn' + (onSettings ? ' active' : '')}
                onClick={() => navigate(onSettings ? '/' : '/settings')}
                title={onSettings ? t('back_to_panel') : t('settings_link_title')}
                aria-label={t('settings_link_title')}>
          <i class="ico ico-cog" aria-hidden="true"></i>
        </button>
      </div>
    </header>
  );
}
