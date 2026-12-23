"""Jellyfin plugin — the music of a Jellyfin server, played through LMS.

The server stays where it is (on the tailnet, as plan.md wants: no library
server on the Pi). The panel browses it over Jellyfin's HTTP API and hands
LMS the stream URLs, so playback is ordinary LMS playback: the player bar,
volume, pause and the visualizer all work as for radio or TIDAL.

Login: username + password once, then only the access token is kept
(plugins-data/jellyfin/config.json); the password is never stored.
Quality: "original" streams the file as is (FLAC stays FLAC, about 1 Mbit/s),
"mp3" asks Jellyfin to transcode to MP3 320 for a weak Wi-Fi.

API (under /api/p/jellyfin):
  GET  /state                     -> {configured, server, user, quality, server_name, reachable}
  POST /login  {server, username, password} -> {ok, message}
  POST /logout                    -> {ok}
  POST /config {quality?, shared?} -> {ok, message}
  GET  /browse?node=&start=       -> {items:[…], total}   node: root | latest | artists |
                                     albums | playlists | artist:ID | album:ID | playlist:ID
  GET  /search?q=                 -> {items:[…]} grouped under header rows
  GET  /art?id=                   -> the item's cover (bytes), via the Pi
  POST /play   {node, from?}      -> {ok, message}   node: album:ID | playlist:ID |
                                     artist:ID | track:ID; from = track ID to start at
"""
import json
import os
import re
import threading
import urllib.error
import urllib.parse
import urllib.request
import uuid

_ctx = None
_cfg_path = ""
_ID_RE = re.compile(r"^[0-9a-fA-F]{32}$")
_NODE_RE = re.compile(r"^(artist|album|playlist|track):([0-9a-fA-F]{32})$")
PAGE = 200            # list page size
MAX_TRACKS = 300      # longest queue sent to LMS in one go
VERSION = "0.2.0"


def setup(ctx):
    global _ctx, _cfg_path
    _ctx = ctx
    _cfg_path = os.path.join(ctx["data_dir"], "config.json")


# --- config -----------------------------------------------------------------

def _config():
    try:
        with open(_cfg_path, encoding="utf-8") as fh:
            c = json.load(fh)
    except (OSError, ValueError):
        c = {}
    return {"server": str(c.get("server", "")), "token": str(c.get("token", "")),
            "user_id": str(c.get("user_id", "")), "user": str(c.get("user", "")),
            "device_id": str(c.get("device_id", "")) or uuid.uuid4().hex,
            "quality": "mp3" if c.get("quality") == "mp3" else "original",
            # may people without an account of their own browse this library?
            "shared": c.get("shared") is not False}


def _save(cfg):
    os.makedirs(os.path.dirname(_cfg_path), exist_ok=True)
    tmp = _cfg_path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as fh:
        json.dump(cfg, fh)
    os.chmod(tmp, 0o600)          # holds an access token
    os.replace(tmp, _cfg_path)


def _norm_server(raw):
    """'nas:8096' / 'http://nas:8096/' -> 'http://nas:8096' or ''."""
    s = (raw or "").strip().rstrip("/")
    if not s:
        return ""
    if "://" not in s:
        s = "http://" + s
    u = urllib.parse.urlsplit(s)
    if u.scheme not in ("http", "https") or not u.hostname:
        return ""
    return f"{u.scheme}://{u.netloc}{u.path.rstrip('/')}"


# --- HTTP to Jellyfin ---------------------------------------------------------

def _auth_header(cfg):
    h = (f'MediaBrowser Client="Synchrofazotron", Device="Synchrofazotron", '
         f'DeviceId="{cfg["device_id"]}", Version="{VERSION}"')
    if cfg.get("token"):
        h += f', Token="{cfg["token"]}"'
    return h


def _req(cfg, path, query=None, body=None, raw=False, timeout=8):
    url = cfg["server"] + path
    if query:
        url += "?" + urllib.parse.urlencode({k: v for k, v in query.items() if v not in (None, "")})
    data = json.dumps(body).encode() if body is not None else None
    auth = _auth_header(cfg)
    req = urllib.request.Request(url, data=data, headers={
        "Authorization": auth, "X-Emby-Authorization": auth,   # new + pre-10.9 servers
        "Content-Type": "application/json", "Accept": "application/json"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        if raw:
            ctype = r.headers.get("Content-Type", "image/jpeg")
            return r.read(3 * 1024 * 1024 + 1), ctype
        txt = r.read().decode("utf-8", "replace")
        return json.loads(txt) if txt.strip() else {}


def _items(cfg, query):
    """/Items for this user. 10.9+ takes ?userId=, older servers only know
    /Users/<id>/Items — fall back on 404."""
    q = dict(query, userId=cfg["user_id"])
    try:
        return _req(cfg, "/Items", q)
    except urllib.error.HTTPError as e:
        if e.code not in (400, 404):
            raise
        q.pop("userId")
        return _req(cfg, f"/Users/{cfg['user_id']}/Items", q)


def _err(e):
    """User-facing message key for a failed call."""
    if isinstance(e, urllib.error.HTTPError):
        return "auth_fail" if e.code in (401, 403) else "server_error"
    return "unreachable"


# --- normalising items for the panel's List -------------------------------------

def _art_id(it):
    if (it.get("ImageTags") or {}).get("Primary"):
        return it["Id"]
    if it.get("AlbumId") and it.get("AlbumPrimaryImageTag"):
        return it["AlbumId"]
    return ""


def _artist_of(it):
    return it.get("AlbumArtist") or ", ".join(it.get("Artists") or []) or ""


def _norm(it, ctx_node=""):
    kind = it.get("Type")
    out = {"title": it.get("Name") or "?", "art": _art_id(it)}
    if kind in ("MusicArtist",):
        out.update(item_id="artist:" + it["Id"], browsable=True, playall=True)
    elif kind == "MusicAlbum":
        who = _artist_of(it)
        year = it.get("ProductionYear")
        sub = " · ".join(str(x) for x in (who, year) if x)
        out.update(item_id="album:" + it["Id"], browsable=True, playall=True,
                   title=out["title"] + (f" · {sub}" if sub else ""))
    elif kind == "Playlist":
        out.update(item_id="playlist:" + it["Id"], browsable=True, playall=True)
    elif kind == "Audio":
        n = it.get("IndexNumber")
        title = out["title"]
        if ctx_node.startswith("album:") and n:
            title = f"{n}. {title}"
        elif _artist_of(it):
            title = f"{title} · {_artist_of(it)}"
        out.update(item_id="track:" + it["Id"], playable=True, title=title, ctx=ctx_node)
    else:
        return None
    return out


def _list(res, ctx_node=""):
    raw = res if isinstance(res, list) else (res.get("Items") or [])
    items = [x for x in (_norm(it, ctx_node) for it in raw) if x]
    total = res.get("TotalRecordCount", len(raw)) if isinstance(res, dict) else len(raw)
    return {"items": items, "total": total}


_FIELDS = "PrimaryImageAspectRatio,ProductionYear"


def _browse(cfg, node, start):
    base = {"Recursive": "true", "Fields": _FIELDS, "StartIndex": start, "Limit": PAGE,
            "EnableImageTypes": "Primary", "ImageTypeLimit": 1}
    if node == "latest":
        q = {"userId": cfg["user_id"], "IncludeItemTypes": "MusicAlbum", "Limit": 60,
             "Fields": _FIELDS}
        try:
            return _list(_req(cfg, "/Items/Latest", q))
        except urllib.error.HTTPError as e:
            if e.code not in (400, 404):
                raise
            q.pop("userId")
            return _list(_req(cfg, f"/Users/{cfg['user_id']}/Items/Latest", q))
    if node == "artists":
        q = dict(base, userId=cfg["user_id"], SortBy="SortName", SortOrder="Ascending")
        q.pop("Recursive")
        return _list(_req(cfg, "/Artists/AlbumArtists", q))
    if node == "albums":
        return _list(_items(cfg, dict(base, IncludeItemTypes="MusicAlbum",
                                      SortBy="SortName", SortOrder="Ascending")))
    if node == "playlists":
        return _list(_items(cfg, dict(base, IncludeItemTypes="Playlist", MediaTypes="Audio",
                                      SortBy="SortName", SortOrder="Ascending")))
    m = _NODE_RE.match(node)
    if not m:
        return None
    kind, iid = m.groups()
    if kind == "artist":
        return _list(_items(cfg, dict(base, IncludeItemTypes="MusicAlbum", AlbumArtistIds=iid,
                                      SortBy="ProductionYear,SortName", SortOrder="Descending")))
    if kind == "album":
        return _list(_items(cfg, dict(base, ParentId=iid, IncludeItemTypes="Audio",
                                      SortBy="ParentIndexNumber,IndexNumber,SortName",
                                      SortOrder="Ascending")), node)
    if kind == "playlist":
        q = {"userId": cfg["user_id"], "Fields": _FIELDS, "StartIndex": start, "Limit": PAGE}
        return _list(_req(cfg, f"/Playlists/{iid}/Items", q), node)
    return None


def _search(cfg, q):
    res = _items(cfg, {"searchTerm": q, "Recursive": "true", "Limit": 80, "Fields": _FIELDS,
                       "IncludeItemTypes": "MusicArtist,MusicAlbum,Audio"})
    raw = res.get("Items") or []
    out = []
    for kind, head in (("MusicArtist", "h_artists"), ("MusicAlbum", "h_albums"),
                       ("Audio", "h_tracks")):
        group = [x for x in (_norm(it) for it in raw if it.get("Type") == kind) if x]
        if group:
            out.append({"header": True, "title": head})
            out.extend(group)
    return {"items": out}


# --- playback -------------------------------------------------------------------

def _tracks(cfg, node):
    """Track dicts (Id, Name, artist, Container) of an album / playlist / artist / track."""
    kind, iid = _NODE_RE.match(node).groups()
    q = {"Fields": _FIELDS, "Limit": MAX_TRACKS}
    if kind == "track":
        q.update(Ids=iid)
        res = _items(cfg, q)
    elif kind == "album":
        res = _items(cfg, dict(q, ParentId=iid, IncludeItemTypes="Audio", Recursive="true",
                               SortBy="ParentIndexNumber,IndexNumber,SortName"))
    elif kind == "artist":
        res = _items(cfg, dict(q, ArtistIds=iid, IncludeItemTypes="Audio", Recursive="true",
                               SortBy="ProductionYear,Album,ParentIndexNumber,IndexNumber"))
    else:
        res = _req(cfg, f"/Playlists/{iid}/Items", dict(q, userId=cfg["user_id"]))
    return [it for it in (res.get("Items") or []) if it.get("Type") == "Audio"]


def _stream_url(cfg, it):
    q = {"api_key": cfg["token"], "deviceId": cfg["device_id"]}
    if cfg["quality"] == "mp3":
        q.update(audioCodec="mp3", audioBitRate=320000, container="mp3")
        return f"{cfg['server']}/Audio/{it['Id']}/stream.mp3?" + urllib.parse.urlencode(q)
    q["static"] = "true"
    # the extension only helps LMS guess the format early; Jellyfin's
    # Content-Type settles it either way
    ext = (it.get("Container") or "").split(",")[0].strip().lower()
    ext = "." + ext if re.match(r"^[a-z0-9]{2,5}$", ext) else ""
    return f"{cfg['server']}/Audio/{it['Id']}/stream{ext}?" + urllib.parse.urlencode(q)


def _title(it):
    who = _artist_of(it)
    return f"{who} - {it.get('Name', '')}" if who else it.get("Name", "")


def _queue_item(cfg, it):
    """A track for the panel's queue (0.72+), which keeps the address, with our
    token in it, to itself."""
    ext = "mp3" if cfg["quality"] == "mp3" else (it.get("Container") or "").split(",")[0].strip()
    art = _art_id(it)
    return {"source": "jellyfin", "id": it["Id"], "title": it.get("Name", ""),
            "artist": _artist_of(it), "album": it.get("Album") or "",
            "duration": (it.get("RunTimeTicks") or 0) / 1e7, "ext": ext,
            "url": _stream_url(cfg, it),
            "art": f"{cfg['server']}/Items/{art}/Images/Primary?fillHeight=640&fillWidth=640"
                   if art else ""}


def _play(cfg, node, start_id="", owner=""):
    tracks = _tracks(cfg, node)
    idx = next((i for i, t in enumerate(tracks) if t.get("Id") == start_id), 0)
    if not tracks:
        return {"ok": False, "message": "nothing"}
    queue = _ctx.get("queue")
    if queue and not _ctx["dev"]:
        r = queue([_queue_item(cfg, t) for t in tracks], idx, server=_server_id(cfg),
                  owner=owner)
        if r["ok"]:
            return {"ok": True, "message": "playing", "tracks": len(tracks) - idx}
        return {"ok": False, "message": {"lms": "lms_down", "denied": "auth_fail",
                                         "unreachable": "unreachable"}.get(r["error"], "play_fail")}
    tracks = tracks[idx:]
    if _ctx["dev"]:
        return {"ok": False, "message": "sandbox", "tracks": len(tracks),
                "first": _stream_url(cfg, tracks[0]).split("api_key=")[0]}
    lms = _ctx.get("lms")
    if not lms:
        return {"ok": False, "message": "old_panel"}
    first, rest = tracks[0], tracks[1:]
    try:
        lms(["playlist", "play", _stream_url(cfg, first), _title(first)])
    except Exception as e:  # noqa: BLE001 — LMS down / not answering
        _ctx["log"](f"LMS play failed: {e}")
        return {"ok": False, "message": "lms_down"}

    def add_rest():                     # the first track already plays
        for it in rest:
            try:
                lms(["playlist", "add", _stream_url(cfg, it), _title(it)])
            except Exception as e:  # noqa: BLE001
                _ctx["log"](f"LMS add failed: {e}")
                return
    if rest:
        threading.Thread(target=add_rest, daemon=True).start()
    return {"ok": True, "message": "playing", "tracks": len(tracks)}


# --- API ----------------------------------------------------------------------

_server_ids = {}                       # address -> the server's own id


def _server_id(cfg):
    """Tells two servers apart: a phone may know the same one by another address."""
    if cfg["server"] and cfg["server"] not in _server_ids:
        try:
            sid = _req(cfg, "/System/Info/Public", timeout=4).get("Id", "")
        except Exception:  # noqa: BLE001
            return ""
        _server_ids[cfg["server"]] = str(sid)
    return _server_ids.get(cfg["server"], "")


def _state():
    cfg = _config()
    out = {"configured": bool(cfg["token"] and cfg["user_id"] and cfg["server"]),
           "server": cfg["server"], "user": cfg["user"], "quality": cfg["quality"],
           "shared": cfg["shared"],
           "server_name": "", "reachable": None}
    if cfg["server"]:
        try:
            info = _req(cfg, "/System/Info/Public", timeout=4)
            out["server_name"] = info.get("ServerName", "")
            out["reachable"] = True
        except Exception:  # noqa: BLE001
            out["reachable"] = False
    return out


def _login(body):
    server = _norm_server(body.get("server"))
    user = str(body.get("username", "")).strip()
    pw = str(body.get("password", ""))
    if not server:
        return {"ok": False, "message": "bad_server"}
    if not user:
        return {"ok": False, "message": "no_user"}
    cfg = _config()
    cfg.update(server=server, token="", user_id="", user="")
    try:
        r = _req(cfg, "/Users/AuthenticateByName", body={"Username": user, "Pw": pw})
    except Exception as e:  # noqa: BLE001
        return {"ok": False, "message": _err(e)}
    if not r.get("AccessToken"):
        return {"ok": False, "message": "auth_fail"}
    cfg.update(token=r["AccessToken"], user_id=(r.get("User") or {}).get("Id", ""),
               user=(r.get("User") or {}).get("Name", user))
    _save(cfg)
    return {"ok": True, "message": "logged_in"}


def handle(method, path, body, query):
    if method == "GET" and path == "/state":
        return _state()
    if method == "POST" and path == "/login":
        return _login(body or {})
    cfg = _config()
    if method == "POST" and path == "/logout":
        if cfg["token"]:
            try:
                _req(cfg, "/Sessions/Logout", body={}, timeout=4)
            except Exception:  # noqa: BLE001 — forget it locally anyway
                pass
        cfg.update(token="", user_id="", user="")
        _save(cfg)
        return {"ok": True, "message": "logged_out"}
    if method == "POST" and path == "/config":
        if "quality" in (body or {}):
            cfg["quality"] = "mp3" if body["quality"] == "mp3" else "original"
        if isinstance((body or {}).get("shared"), bool):
            cfg["shared"] = body["shared"]
        _save(cfg)
        return {"ok": True, "message": "saved"}
    if not (cfg["token"] and cfg["user_id"]):
        return {"ok": False, "message": "not_configured", "items": []}
    if not cfg["shared"] and path != "/art":
        return {"ok": False, "message": "not_shared", "items": []}
    try:
        if method == "GET" and path == "/browse":
            node = query.get("node", "root") or "root"
            if node == "root":
                return {"items": [{"title": k, "item_id": k, "browsable": True, "root": True}
                                  for k in ("latest", "artists", "albums", "playlists")]}
            try:
                start = max(0, int(query.get("start", 0)))
            except ValueError:
                start = 0
            res = _browse(cfg, node, start)
            return res if res is not None else (404, {"ok": False, "error": "bad node"})
        if method == "GET" and path == "/search":
            q = str(query.get("q", "")).strip()[:100]
            return _search(cfg, q) if q else {"items": []}
        if method == "GET" and path == "/art":
            iid = query.get("id", "")
            if not _ID_RE.match(iid):
                return 404, {"ok": False}
            data, ctype = _req(cfg, f"/Items/{iid}/Images/Primary",
                               {"fillHeight": 120, "fillWidth": 120, "quality": 80}, raw=True)
            if not ctype.lower().startswith("image/") or len(data) > 3 * 1024 * 1024:
                return 404, {"ok": False}
            return 200, data, ctype
        if method == "POST" and path == "/play":
            node = str((body or {}).get("node", ""))
            start = str((body or {}).get("from", ""))
            if not _NODE_RE.match(node) or (start and not _ID_RE.match(start)):
                return {"ok": False, "message": "bad_node"}
            return _play(cfg, node, start, str((body or {}).get("owner", "")))
    except Exception as e:  # noqa: BLE001 — network / server trouble -> a message
        if isinstance(e, urllib.error.HTTPError) and e.code == 404 and path == "/art":
            return 404, {"ok": False}
        _ctx["log"](f"{method} {path}: {type(e).__name__}: {e}")
        return {"ok": False, "message": _err(e), "items": []}
    return None
