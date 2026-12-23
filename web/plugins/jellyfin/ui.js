// Jellyfin plugin — a Panel tab (browse / search / play) and a Settings card
// (login, quality). Plain ES module on the panel's runtime SDK (window.sfz,
// see web/app/src/plugins.js). The browser reuses the Radio/TIDAL list, so the
// tab looks and behaves like the built-in ones. Covers come through the Pi
// (/api/p/jellyfin/art) — the phone does not have to be on the tailnet.
const sfz = window.sfz;
const { html, hooks: { useCallback, useEffect, useState }, useApi, useToast, apiGet, apiUrl,
        EmptyState, List, BackSlot, navKey, pendingStart, pendingClear, radioFx, navigate } = sfz;

const tone = (j) => (j.ok ? 'good' : j.message === 'sandbox' ? 'warn' : 'danger');

function openSettings() {
  try { localStorage.setItem('settingstab', 'plugins'); } catch { /* ignore */ }
  navigate('/settings');
}

export function PanelTab({ t, api }) {
  const toast = useToast();
  const [st] = useApi(api.path('/state'), 0);
  const [q, setQ] = useState('');
  const [bstack, setBstack] = useState([]);     // browse drill-down
  const [sstack, setSstack] = useState([]);     // search-results drill-down
  const [data, setData] = useState(null);
  const [loading, setLoading] = useState(false);
  const [more, setMore] = useState(false);

  const inSearch = !!q.trim();
  const stack = inSearch ? sstack : bstack;
  const setStack = inSearch ? setSstack : setBstack;
  const top = stack[stack.length - 1];

  // server rows -> the List's shape: translated root/header titles, proxied covers
  const shape = (items) => items.map((it) => ({
    ...it,
    title: it.root || it.header ? t(it.title) : it.title,
    icon: it.art ? apiUrl(api.path('/art?id=' + it.art)) : '',
  }));

  const url = (start) => (inSearch && !top
    ? api.path('/search?q=' + encodeURIComponent(q.trim()))
    : api.path('/browse?node=' + encodeURIComponent((top && top.node) || 'root') + '&start=' + start));

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const d = await apiGet(url(0));
      if (d.ok === false && d.message) setData({ items: [], msg: d.message });
      else setData({ ...d, items: shape(d.items || []) });
    } catch { setData({ items: [], msg: 'unreachable' }); }
    setLoading(false);
  }, [inSearch, stack, q]);

  useEffect(() => { setSstack([]); }, [q]);
  useEffect(() => {
    if (!st || !st.configured) return undefined;
    const id = setTimeout(load, inSearch && !stack.length ? 400 : 0);
    return () => clearTimeout(id);
  }, [load, st]);

  // long lists come in pages: "More" appends the next one
  const loadMore = async () => {
    setMore(true);
    try {
      const d = await apiGet(url(data.items.length));
      setData({ ...data, items: data.items.concat(shape(d.items || [])) });
    } catch { toast(t('unreachable'), 'danger'); }
    setMore(false);
  };

  const play = async (node, from) => {
    pendingStart();
    try {
      const j = await api.post('/play', { node, from: from || '' });
      if (!j.ok) { pendingClear(); toast(t(j.message || 'play_fail'), tone(j)); }
    } catch { pendingClear(); toast(t('conn_error'), 'danger'); }
  };
  const onOpen = (it) => setStack([...stack, { title: it.title, node: it.item_id }]);
  // a track plays from itself to the end of its album / playlist
  const onPlay = (it) => (it.ctx ? play(it.ctx, it.item_id.split(':')[1]) : play(it.item_id));
  const onPlayAll = (it) => play(it.item_id);

  if (!st) return html`<p class="muted lms-note">${t('loading')}</p>`;
  if (!st.configured) {
    return html`
      <section>
        <${EmptyState} icon="ico-music" title=${t('not_configured')} sub=${t('not_configured_sub')} />
        <button class="btn" onClick=${openSettings}>${t('open_settings')}</button>
      </section>`;
  }

  const fx = radioFx();
  const msg = data && data.msg;
  const canMore = data && !inSearch && data.total > data.items.length;
  return html`
    <section>
      <div class="lms">
        <input class="in lms-search" type="search" inputMode="search"
               placeholder=${t('search_ph')} value=${q}
               onInput=${(e) => setQ(e.currentTarget.value)} />
        <${BackSlot} stack=${stack} fx=${fx} onBack=${() => setStack(stack.slice(0, -1))}
                     rootLabel=${inSearch ? t('search') : t('tab')} />
        ${msg
          ? html`<${EmptyState} icon="ico-plug-off" title=${t(msg)} sub=${st.server} />`
          : html`
            <div key=${fx ? navKey(stack, loading) + (inSearch ? 's' : 'b') : 'k'}
                 class=${fx ? 'lms-in' : ''}>
              <${List} data=${data} loading=${loading} fx=${fx} direct
                       onOpen=${onOpen} onPlay=${onPlay} onPlayAll=${onPlayAll} />
            </div>`}
        ${canMore && !loading && html`
          <button class="btn sec" disabled=${more} onClick=${loadMore}>
            ${more ? t('loading') : t('more')} <span class="muted small">${data.items.length} / ${data.total}</span>
          </button>`}
      </div>
    </section>`;
}

export function SettingsCard({ t, api }) {
  const toast = useToast();
  const [st, reload] = useApi(api.path('/state'), 0);
  const [server, setServer] = useState('');
  const [user, setUser] = useState('');
  const [pw, setPw] = useState('');
  const [busy, setBusy] = useState(false);

  useEffect(() => { if (st && st.server && !server) setServer(st.server); }, [st]);

  const login = async () => {
    setBusy(true);
    try {
      const j = await api.post('/login', { server, username: user, password: pw });
      toast(t(j.message), tone(j));
      if (j.ok) { setPw(''); reload(); }
    } catch { toast(t('conn_error'), 'danger'); }
    setBusy(false);
  };
  const logout = async () => {
    const ask = sfz.askConfirm || (async (q) => window.confirm(q.text));
    if (!(await ask({ text: t('logout_confirm'), ok: t('logout'), danger: true }))) return;
    try { await api.post('/logout'); } catch { /* reload shows the truth */ }
    reload();
  };
  const quality = async (e) => {
    const j = await api.post('/config', { quality: e.currentTarget.value }).catch(() => ({ ok: false }));
    toast(t(j.ok ? 'saved' : 'conn_error'), j.ok ? 'good' : 'danger');
    reload();
  };

  const share = async (e) => {
    const j = await api.post('/config', { shared: e.currentTarget.checked }).catch(() => ({ ok: false }));
    toast(t(j.ok ? 'saved' : 'conn_error'), j.ok ? 'good' : 'danger');
    reload();
  };

  const pill = !st || st.reachable == null ? null
    : html`<span class=${'pill ' + (st.reachable ? 'on' : 'off')}>${t(st.reachable ? 'online' : 'offline')}</span>`;

  return html`
    <div class="card">
      <div class="card-head">
        <h2><i class="ico ico-music"></i> ${t('head')}</h2>
        ${pill}
      </div>
      ${st && st.configured ? html`
        <p class="muted">${t('signed_in')} <b>${st.user}</b> · <code>${st.server_name || st.server}</code></p>
        <label class="fieldlabel muted">${t('quality')}</label>
        <select value=${st.quality} onChange=${quality}>
          <option value="original">${t('q_original')}</option>
          <option value="mp3">${t('q_mp3')}</option>
        </select>
        <p class="muted small">${t('quality_hint')}</p>
        <div class="card-head">
          <div>
            <b>${t('shared')}</b>
            <p class="muted small">${t('shared_hint')}</p>
          </div>
          <label class="switch">
            <input type="checkbox" checked=${st.shared !== false} onChange=${share} />
            <span class="knob"></span>
          </label>
        </div>
        <button class="btn sec" onClick=${logout}>${t('logout')}</button>
      ` : html`
        <p class="muted">${t('note')}</p>
        <label class="fieldlabel muted">${t('server')}</label>
        <input value=${server} placeholder="http://jellyfin:8096" autocomplete="off" spellcheck="false"
               inputMode="url" onInput=${(e) => setServer(e.currentTarget.value)} />
        <p class="muted small">${t('server_hint')}</p>
        <label class="fieldlabel muted">${t('username')}</label>
        <input value=${user} autocomplete="username" spellcheck="false"
               onInput=${(e) => setUser(e.currentTarget.value)} />
        <label class="fieldlabel muted">${t('password')}</label>
        <input type="password" value=${pw} autocomplete="current-password"
               onInput=${(e) => setPw(e.currentTarget.value)}
               onKeyDown=${(e) => e.key === 'Enter' && login()} />
        <p class="muted small">${t('password_hint')}</p>
        <button class="btn" disabled=${busy || !server || !user} onClick=${login}>
          ${busy ? t('logging_in') : t('login')}
        </button>
      `}
    </div>`;
}
