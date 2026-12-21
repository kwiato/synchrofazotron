// PC plugin — Settings card. Plain ES module: no build step, everything comes
// from the panel's runtime SDK (window.sfz, see web/app/src/plugins.js).
// Props from the panel: plugin (manifest), t (plugin strings in the panel's
// language), api ({get, post, path} scoped to /api/p/pc).
// Sleep / Shut down live here, next to Wake, but the keys go out through the
// remote-keyboard plugin's USB gadget (POST /api/p/remote-keyboard/power):
// without that plugin the card only says what is missing.
const sfz = window.sfz;
// Toast colour for an API answer: sandbox runs (nothing really sent) are a warning, not an error.
const tone = (j) => (j.ok ? 'good' : j.message === 'sandbox' ? 'warn' : 'danger');
const { html, hooks: { useEffect, useState }, useApi, useToast, apiUrl, Collapsible, pluginApi } = sfz;
// Panels before 2026-12-21 have no askConfirm: fall back to the browser's.
const ask = sfz.askConfirm || (async (q) => window.confirm(q.title + '\n\n' + (q.text || '')));
const kbApi = pluginApi('remote-keyboard');

// The moon icon is not in the panel's set — ship it in style.css and inject
// the stylesheet once (version-stamped like ui.js). Unicode ⏾/⏻ were used
// before, but Android's fonts have no glyph for them: the buttons were bare.
function useStyle(plugin) {
  useEffect(() => {
    const id = 'sfz-pc-css';
    if (document.getElementById(id)) return;
    const link = document.createElement('link');
    link.id = id; link.rel = 'stylesheet';
    link.href = apiUrl(`/plugins/pc/style.css?v=${encodeURIComponent(plugin.version || '')}`);
    document.head.appendChild(link);
  }, []);
}

export function SettingsCard({ plugin, t, api }) {
  useStyle(plugin);
  const toast = useToast();
  const [st, reload] = useApi(api.path('/state'), 5000);
  const [busy, setBusy] = useState(false);
  const [edit, setEdit] = useState(false);
  const [mac, setMac] = useState('');
  const [host, setHost] = useState('');
  const [msg, setMsg] = useState('');
  const [plugins] = useApi('/api/plugins', 15000);
  const hasKb = !!(plugins && (plugins.plugins || []).some((p) => p.id === 'remote-keyboard'));
  const [kb, kbReload] = useApi(kbApi.path('/state'), 5000);

  // First state load fills the form; later polls must not clobber typing.
  useEffect(() => {
    if (st && !edit) { setMac(st.mac || ''); setHost(st.host || ''); }
  }, [st]);

  const wake = async () => {
    setBusy(true);
    try {
      const j = await api.post('/wake');
      toast(t(j.message || (j.ok ? 'sent' : 'no_mac')), tone(j));
    } catch { toast(t('conn_error'), 'danger'); }
    setBusy(false);
    reload();
  };

  const power = async (action) => {
    const yes = await ask({ title: t('confirm_' + action), text: t('power_note'), ok: t(action),
                            icon: action === 'sleep' ? 'moon' : 'power', danger: action === 'poweroff' });
    if (!yes) return;
    setBusy(true);
    try {
      const j = await kbApi.post('/power', { action });
      toast(t(j.message || 'write_fail'), tone(j));
    } catch { toast(t('conn_error'), 'danger'); }
    setBusy(false);
    kbReload();
  };

  const save = async () => {
    setBusy(true);
    try {
      const j = await api.post('/config', { mac, host });
      setMsg(t(j.message || 'saved'));
      if (j.ok) { setEdit(false); reload(); }
    } catch { setMsg(t('conn_error')); }
    setBusy(false);
  };

  const hasMac = !!(st && st.mac);
  const online = st ? st.online : null;
  const pill = online == null ? null
    : html`<span class=${'pill ' + (online ? 'on' : 'off')}>${t(online ? 'online' : 'offline')}</span>`;
  const last = st && st.last_wake
    ? new Date(st.last_wake * 1000).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })
    : '';

  // Power keys: usable once the keyboard plugin answers with a ready gadget
  // that has the System Control device (/dev/hidg1, remote-keyboard 0.2+).
  const kbStatus = kb ? kb.status : null;
  const kbOk = hasKb && kb && kb.power && (kbStatus === 'ready' || kbStatus === 'sandbox');
  let powerHint = '';
  if (plugins && !hasKb) powerHint = t('power_needs_kb');
  else if (hasKb && kb && !kb.power) powerHint = t('no_power_dev');
  else if (hasKb && kb && !kbOk) powerHint = t(kbStatus);

  return html`
    <div class="card">
      <div class="card-head">
        <h2><i class="ico ico-power"></i> ${t('head')}</h2>
        ${pill}
      </div>
      <p class="muted">${t('note')}</p>
      <button class="btn" disabled=${busy || !hasMac} onClick=${wake}>
        ${busy ? t('waking') : t('wake')}
      </button>
      ${!hasMac && st && html`<p class="muted small">${t('no_mac')}</p>`}
      ${hasKb && html`
        <div class="prow">
          <button class="btn sec" disabled=${busy || !kbOk} onClick=${() => power('sleep')}><i class="ico ico-moon"></i> ${t('sleep')}</button>
          <button class="btn sec" disabled=${busy || !kbOk} onClick=${() => power('poweroff')}><i class="ico ico-power"></i> ${t('poweroff')}</button>
        </div>`}
      ${powerHint && html`<p class="muted small">${powerHint}</p>`}
      ${last && html`<p class="muted small">${t('last_wake')}: ${last}</p>`}
      <button class="btn sec" onClick=${() => { setEdit(!edit); setMsg(''); }}>
        ${st && st.mac ? html`<code>${st.mac}</code>` : t('mac')} <i class="ico ico-chev" style=${edit ? '' : 'transform: rotate(180deg)'}></i>
      </button>
      <${Collapsible} open=${edit}>
        <label class="fieldlabel muted">${t('mac')}</label>
        <input value=${mac} placeholder="AA:BB:CC:DD:EE:FF" autocomplete="off" spellcheck="false"
               onInput=${(e) => setMac(e.currentTarget.value)} />
        <p class="muted small">${t('mac_hint')}</p>
        <label class="fieldlabel muted">${t('host')}</label>
        <input value=${host} placeholder="192.168.1.20" autocomplete="off" spellcheck="false"
               onInput=${(e) => setHost(e.currentTarget.value)} />
        <p class="muted small">${t('host_hint')}</p>
        <button class="btn" disabled=${busy} onClick=${save}>${t('save')}</button>
        ${msg && html`<p class="muted">${msg}</p>`}
      <//>

    </div>`;
}
