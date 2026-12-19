# Xtream Codes Support & Wipe All / Reload

## Original Portal Source
TVstreamer was originally built around **Stalker / Ministra (MAG set-top box) portals** (`Stalker.kt`), authenticating with a portal URL + MAC address + optional serial number, using `MAG250` headers/cookies, paged VOD/series browsing, and `create_link` stream resolution.

Xtream Codes API (`Xtream.kt`) is now a first-class source type alongside Stalker. Both are selectable under **Settings > Portal**.

## How to Switch to Xtream Codes
1. Open **Settings > Portal**.
2. Select **Xtream Codes**.
3. Enter your **Server URL** (e.g. `http://host:port` — missing `http://`, trailing slashes, or pasted `player_api.php` / `get.php` paths are normalized automatically), **Username**, and **Password**.
4. Press **Save and Reload**.
   - When the source type or server/username changes, TVstreamer automatically runs a full wipe of the old provider's caches and reloads from the new Xtream source.

## Xtream Endpoints & Stream URLs
- **Auth**: `{server}/player_api.php?username={u}&password={p}` (verifies `user_info.auth`, `status`, and `exp_date`).
- **Live**: `get_live_categories` + bulk `get_live_streams` (with per-category fallback).
  - Playback tries `/live/{u}/{p}/{id}.ts`, then `/live/{u}/{p}/{id}.m3u8`, then bare `/{u}/{p}/{id}`.
- **VOD (Movies)**: `get_vod_categories` + bulk `get_vod_streams` + on-demand `get_vod_info` for full plot/cast/director/year/duration when opening a movie.
  - Playback uses `/movie/{u}/{p}/{id}.{container_extension}` (default `mp4`, with `.mp4`/`.mkv` fallback).
- **Series**: `get_series_categories` + bulk `get_series` + on-demand `get_series_info` (wired into `Seasons.kt` with disk caching).
  - Playback uses `/series/{u}/{p}/{episode_id}.{container_extension}`.
  - Series category IDs and item IDs are prefixed with `s:` (and episodes with `ep:`) so they never collide with VOD movie IDs.
- **EPG**: `get_short_epg` (now/next) and `get_simple_data_table` (full day), with automatic Base64 decoding of titles/descriptions and plain-text fallback. `Xtream.xmltvUrl()` also exposes `{server}/xmltv.php?username={u}&password={p}`.
- **Playback headers**: Uses a standard IPTV player `User-Agent` (`VLC/3.0.20 LibVLC/3.0.20`) without Stalker MAG cookies/headers, and follows HTTP/HTTPS cross-protocol redirects.

## Wipe All and Reload ("Clear & reload")
Available in **Settings > Portal > Clear & reload** (two-tap confirmation), and triggered automatically when switching source type or changing provider credentials on **Save and Reload**.

What it clears:
- Local SQLite catalog database (`CatalogDb`), all cached JSON/JSONL files (`vod.json`, `live.json` + backups/mirror, `epg.json`, `cat_totals.json`, `catalog.meta.json`, hero/shelf/index caches).
- Series seasons/episodes disk and memory cache (`Seasons`).
- In-memory EPG guide (`EpgLoader`), Live TV snapshot (`LiveSource`), and `LiveLinkCache`.
- Coil image memory and disk caches (`Images.clear`) and OkHttp connection pool.
- Per-profile personal data (`Store.wipePersonalData()`: favourites, watch history, resume/continue watching, hidden channels/titles, custom categories, Swipe state, marks, channel renames, sort/language picks).

### Design Choice on Personal Data
Favourites, watch history, continue watching, and hidden lists are keyed by provider-specific stream IDs (e.g. `vod:12345`, `itv:678`). Keeping them across a provider switch or full wipe causes broken links or mismatched titles on the new provider, so **Clear & reload** wipes them along with the catalog. Your provider credentials (Stalker portal/MAC, Xtream server/user/pass) and API keys (TMDB/OMDb/Gemini/Subtitles) live in separate encrypted preferences and `config.json` and are **preserved**.

## Assumptions
- Bulk Xtream endpoints (`get_live_streams`, `get_vod_streams`, `get_series` without `category_id`) are preferred to avoid making hundreds of sequential per-category requests; per-category fetching is used automatically as a fallback if a server returns an empty bulk response.
- Series categories are prefixed with `s:` so TVstreamer's Series tab recognizes them regardless of category naming.
- Cleartext HTTP traffic is already permitted via `android:usesCleartextTraffic="true"` in `AndroidManifest.xml`.
