# Jellyfin

Music from a Jellyfin server, played through this device's LMS. Adds a
**Jellyfin** tab to the main screen (recently added, artists, albums,
playlists, search) and a card in **Settings → Plugins** (sign in, quality).

- The server stays where it is; the device reaches it by its address, for
  example its Tailscale name (`http://name:8096`). Nothing new runs on the Pi.
- Sign-in keeps only the access token (`plugins-data/jellyfin/config.json`,
  mode 600), never the password. Sign out revokes the token on the server.
- Playback: LMS gets Jellyfin stream URLs (`/Audio/<id>/stream`). *Original*
  sends the file untouched (FLAC about 1 Mbit/s); *MP3 320* lets the server
  transcode for a weak Wi-Fi. A tapped track plays to the end of its album or
  playlist; the play button on an album, playlist or artist queues all of it
  (up to 300 tracks).
- Covers go through the device (`/api/p/jellyfin/art`), so the phone does not
  have to be on the tailnet.
- Needs a panel from 2026-12-21 or newer (plugin tabs, `ctx["lms"]`).

Known limits: the Now tab shows the "Artist - Title" text LMS was given, not
the cover; seeking inside a remote FLAC depends on LMS.
