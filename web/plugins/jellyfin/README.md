# Jellyfin

Music from a Jellyfin server, played through this device's LMS. Adds a
**Jellyfin** tab to the main screen (recently added, artists, albums,
playlists, search) and a card in **Settings → Plugins** (sign in, quality,
sharing).

This is the *household's* account. The Android app plays its owner's Jellyfin
here without this plugin; the plugin is for the web panel and for people with
no account of their own. *Shared home library* off closes it to everybody.

- The server stays where it is; the device reaches it by its address, for
  example its Tailscale name (`http://name:8096`). Nothing new runs on the Pi.
- Sign-in keeps only the access token (`plugins-data/jellyfin/config.json`,
  mode 600), never the password. Sign out revokes the token on the server.
- Playback: the panel's queue fetches `/Audio/<id>/stream`; LMS never sees the
  token. *Original*
  sends the file untouched (FLAC about 1 Mbit/s); *MP3 320* lets the server
  transcode for a weak Wi-Fi. A tapped track plays to the end of its album or
  playlist; the play button on an album, playlist or artist queues all of it
  (up to 300 tracks).
- Covers go through the device (`/api/p/jellyfin/art`), so the phone does not
  have to be on the tailnet.
- Needs a panel from 2026-12-21 or newer; the queue and covers need 0.72.

Known limits: seeking inside a remote FLAC depends on LMS; restarting the panel
ends the queue.
