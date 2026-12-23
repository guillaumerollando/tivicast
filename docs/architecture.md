# Architecture

Kotlin and Jetpack Compose, Android 8.0+ (API 26). No backend: the phone talks directly to the TV, to the devices of
the home network and to the sites the user opens.

## How a cast works

The phone runs a small HTTP server (`core/…/proxy/ProxyServer.kt`) that the TV reads from:

- it relays the video, adding the Referer, cookies and User-Agent the site requires;
- **HLS, continuous mode** (default): it joins the segments into a single MPEG-TS (or fragmented MP4) stream and
  decrypts AES-128 on the way. This is what nearly every TV can play. A seek restarts the stream at the right
  segment;
- **HLS, direct mode**: it rewrites the `.m3u8` playlists so that every segment goes through the phone;
- **DASH**: segments are joined into one continuous MP4 stream, video and audio muxed back together;
- it serves local files and SMB files with byte-range (`Range`) support.

TVs are found by SSDP (M-SEARCH, NOTIFY listening, and a direct probe of the /24 for TVs that never answer searches)
and by Google Cast discovery in the `play` flavor. DLNA TVs are driven over SOAP with UPnP AVTransport and
RenderingControl (`dlna/Dlna.kt`). The MIME type sent is adapted to the list the TV declares (`GetProtocolInfo`).

## Modules

| Module | Contents | Depends on |
|---|---|---|
| `core/` | **The engine, with no screen**: sources, network, casting, relay, subtitles, Ambiance (visualizer drawing included), supporter pack, phone ↔ TV link (`link/`) | nothing else in the project |
| `ui-common/` | **Shared identity**: theme (`Theme.kt`: colours, fonts, pack accent), strings used by the TV app | `core/` |
| `app/` | **The phone app**: Compose screens, browser, widgets | `core/`, `ui-common/` |
| `tv/` | **The Android TV / Google TV app** (same application id, separate version codes): screens for the remote | `core/`, `ui-common/` |

### Rules that keep the separation

- The engine knows no screen: it never imports `ui/`, `browser/` (except the title helpers `PageTitle` and
  `Episodes`, which live in `core/`) or `MainActivity`. It opens the app through the package launch intent, which
  works for the TV app too.
- Anything a TV screen will also need (logic, data, ambiance colours…) goes in `core/`, outside `@Composable`
  functions; screens only display.
- The engine has its own resources (`core/src/main/res`: strings, Inter fonts, notification icons;
  `core/src/main/assets`: free-movie catalog, ad-block list). Resources of a module are visible to the modules that
  depend on it (`android.nonTransitiveRClass=false`), so `R.string.x` works everywhere.
- TV: every focusable element goes through `Modifier.tvSelectable` (`tv/Focus.kt`: scale and glow); an opened screen
  gives focus to its first element; the left menu has five entries at most.

## Phone ↔ TV link

`core/link/`: the TV app announces itself over mDNS (`_tvcastlink._tcp`) and pairs with a 4-digit code (ECDH key
exchange plus an HMAC proof of the code). Everything after that is encrypted with AES-GCM: copy of the phone
settings (`Snapshot`, applied when the TV app starts) and the video to play (`MediaJson`). On the phone side, the
chosen paired TV receives opened videos (`TvCast.appRoute`). Testing without a phone: `tools/test-tele/fakephone.py`.

## Flavors

`play` and `libre` exist in `core/` and `app/`:

- `core/src/play/`: Google Cast and the supporter-pack purchase (Google Play Billing);
- `core/src/libre/`: empty replacements, so the `libre` build contains no non-free library;
- `app/src/play/`: in-app review prompt on the Play Store.

## Packages

`core/src/main/java/com/rollandostudio/universaltvcast/`:

| Package | Role |
|---|---|
| `cast/` | The conductor `TvCast.kt` (TV or phone, sending, commands), phone player (`PhoneEngine`, ExoPlayer), album and slideshow, source check (`SourceCheck`), state (`CastState`), Ambiance |
| `proxy/` | Relay server for the TV: HLS, DASH, live recording for pause, subtitles, MKV / MP4 handling |
| `data/` | History and favourites (`Library`), channels and playlists (`Iptv`, `IptvStore`, `Channels`), programme guide (`Epg`), Xtream (`Xtream`), open sources (`OpenSources`), « À voir » list (`Watchlist`, one per profile, merged with the TV, the PC (`pc/PcWatchlist`) and the backup) and Contrechamp's own « À voir » read through its provider (`ContrechampList`, checked by package and certificate like `Callers`), supporter pack (`Supporter`, purchase in `SupportStore`, one per flavor) |
| `lan/` | Home network: media servers (`MediaServers`), shared folders (`Smb`, read as `content://` through `SmbProvider`), devices, favourites, watched state (`LanStore`), titles and posters (`Catalog`), home library (`Videotheque`) |
| `dlna/`, `net/`, `subs/` | DLNA protocol, HTTP and image loading (`Images`), subtitle search and conversion |
| `browser/` | Title and episode helpers only (`PageTitle`, `Episodes`) |
| `link/` | Phone ↔ TV pairing and encrypted channel |

`app/src/main/java/com/rollandostudio/universaltvcast/`:

| Package | Role |
|---|---|
| `ui/` | Compose screens (home, player, channels, guide, network `NetworkScreen` and poster wall `LanLibrary`, settings), widgets (`Widgets.kt`), problem report (`Report`) |
| `browser/` | Built-in browser: logic (`BrowserController`), screen (`BrowserScreen`), video detection (`VideoSniffer`) |

## Network library metadata

For files on a NAS or a shared folder, titles and posters are looked up in this order: tags inside the file (title,
year, embedded cover), images next to it (`poster.jpg`, `Movie.jpg`, Kodi / Jellyfin conventions), the file name,
then an online catalog (setting “Movie posters”, only the cleaned-up title is sent). A folder of episodes becomes a
series with seasons.

## Tools

| Path | Role |
|---|---|
| `tools/strings.py`, `tools/i18n/` | Generates `strings.xml` for all modules in 23 languages (do not edit the XML by hand) |
| `tools/adblock.py` | Builds `core/src/main/assets/adblock-hosts.txt.gz` from EasyList and Liste FR |
| `tools/free_catalog.py` | Builds `core/src/main/assets/free-catalog.json` (Blender open movies, Internet Archive public domain) |
| `tools/test-tele/` | Fake DLNA TV, fake NAS, fake phone for the TV app, slow website |
| `tools/visualiseurs-essais/` | Prototypes of the Ambiance music visualizers |
