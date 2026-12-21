<p align="center">
  <img src="store/icon-512.png" width="112" alt="">
</p>

<h1 align="center">Tivicast</h1>

<p align="center">
  A free Android app that sends any video to any TV: DLNA / UPnP smart TVs and Google Cast, no Chromecast required.<br>
  No ads, no account, no tracking.
</p>

<p align="center">
  <a href="https://play.google.com/store/apps/details?id=com.rollandostudio.universaltvcast"><b>Get it on Google Play</b></a><br>
  <sub>Formerly Universal TV Cast.</sub>
</p>

<p align="center">
  <a href="docs/architecture.md">Architecture</a> ·
  <a href="docs/formats.md">Supported formats</a> ·
  <a href="https://guillaumerollando.github.io/universal-tv-cast/privacy">Privacy policy</a> ·
  <a href="LICENSE">License</a>
</p>

<p align="center">
  <img src="store/screenshots/en-US/01-accueil.png" width="180" alt="Home: resume, movies and series">
  <img src="store/screenshots/en-US/02-fiche.png" width="180" alt="Movie details">
  <img src="store/screenshots/en-US/03-recherche.png" width="180" alt="Search across all sources">
  <img src="store/screenshots/en-US/04-lecture.png" width="180" alt="Remote control while the TV plays">
</p>

## Why

Most casting apps show an ad before every cast, cap videos at a few minutes until you pay, or sell a weekly
subscription for basic features such as a playback queue. Many smart TVs also refuse what the phone sends them:
an HLS stream, a site that checks its Referer, a subtitle file.

Tivicast does the work on the phone. It runs a small HTTP relay that adds the headers a site expects,
stitches HLS and DASH segments into one continuous stream the TV can read, and serves local and network files with
byte-range support. The TV only sees a plain video URL on the local network.

## What it does

- **Casts to almost any TV**: DLNA / UPnP renderers (Samsung, LG, Sony, Philips, Panasonic, Hisense…) and Google
  Cast (Chromecast, Google TV, Android TV, TVs with Chromecast built in). TVs are found on their own, including
  those that ignore SSDP searches. No TV on? The video plays on the phone, full screen or picture-in-picture
- **Built-in browser** that spots the video in a page (network requests, `<video>` tags, background HLS playlists)
  and blocks ads and pop-unders (EasyList + Liste FR domains, about 54,000 hosts)
- **Home network library**: DLNA media servers and Windows / macOS / Linux / NAS shared folders (SMB 1 to 3), shown
  as a wall of posters. Series grouped by season, watched marks, progress bars, next episode. Nothing is copied
  unless you choose to download a movie or a season
- **Free and open sources**: a built-in catalog of 125 free movies (Blender Foundation open movies, public-domain
  features from Internet Archive), PeerTube (Sepia Search) and Internet Archive's curated collections, plus the free
  services of your country (Arte, Plex, ARD, ZDF): their current free films and series, opened on their own site inside the app.
  Nothing is on by default, you add the sources you want. One search covers your library, your network and these sources
- **Live TV**: M3U and Xtream playlists you already have, programme guide, channel zapping, live pause. Xtream movies
  and series as a poster wall. The app ships no content of its own
- **Subtitles** SRT, WebVTT, ASS / SSA and TTML, converted for the TV; audio track choice; offset
- **Remote control** on the phone and in the notification, with the TV volume on the phone buttons
- **Open with / Share** target for other apps (MX Player and VLC conventions)
- **Android TV / Google TV app** that pairs with the phone by a 4-digit code (encrypted link) and plays what the
  phone sends
- **Home-screen widgets**, phone photos and videos as a slideshow, **23 languages**

An optional one-time **supporter pack** on Google Play unlocks cosmetic extras (accent colours, OLED black, TV idle
screen, app icons). Every useful feature stays free, and the `libre` build has everything unlocked.

## What it does not do

- No screen mirroring: the app sends a video, not the phone screen
- No DRM (Netflix, Disney+…) and no YouTube: those services forbid it
- No transcoding on the phone: a TV that cannot decode HEVC, AV1 or VP9 will not play it
- Subtitles over DLNA depend on the TV (many ignore external subtitles; Google Cast shows them)

Details in [docs/formats.md](docs/formats.md).

## Privacy

No backend, no account, no analytics, no ads. Everything stays on the phone: history, playlists, network devices
(passwords encrypted with the Android Keystore). The only outside requests are the ones you trigger: the sites you
browse, your playlists, and optionally poster lookup for your own movies (only the cleaned-up title is sent).
Privacy policy: [guillaumerollando.github.io/universal-tv-cast/privacy](https://guillaumerollando.github.io/universal-tv-cast/privacy).

## Build

Kotlin and Jetpack Compose, minimum Android 8.0 (API 26). Requirements: Android SDK and JDK 17.

Two flavors come from the same code:

| Flavor | For | TVs | Libraries |
|---|---|---|---|
| `play` | Google Play | DLNA **and** Google Cast | includes Google Cast (non-free) |
| `libre` | F-Droid, or anyone who wants a 100 % free app | DLNA only | free software only |

```bash
./gradlew testPlayDebugUnitTest      # unit tests
./gradlew assemblePlayRelease        # Play flavor
./gradlew assembleLibreRelease       # free flavor
./gradlew :tv:assembleLibreRelease   # Android TV app
```

APKs land in `app/build/outputs/apk/<flavor>/release/`. Without a release key, builds are signed with the debug key.

Testing without a real TV: [`tools/test-tele/`](tools/test-tele/) has a fake DLNA TV, a fake NAS, a fake phone for the
TV app and a deliberately slow website.

## Project layout

```
core/        the engine, no UI: discovery, DLNA, Google Cast, HTTP relay, subtitles, network library, phone ↔ TV link
ui-common/   shared theme and strings
app/         the phone app: Compose screens, browser, widgets
tv/          the Android TV / Google TV app
store/       Play Store listings (24 languages), screenshots, icons
tools/       translations, ad-block list, free-movie catalog, fake TV / NAS for testing
```

More in [docs/architecture.md](docs/architecture.md).

## Translations

Strings for all 23 languages are generated from [`tools/i18n/`](tools/i18n/) by `python3 -I tools/strings.py`.
Edit the JSON files, not the generated `strings.xml`.

## Issues

Bug reports are welcome in the issues. For a TV that is not found or refuses a video, give its brand, model and
operating system, and what the app shows. This is a personal project: pull requests are not expected and may not be
merged.

## License

Code: [GNU GPL v3.0](LICENSE) © 2026 Rollando Studio. You may use, study, modify and redistribute it. Any app you
distribute that is based on it must be published under the GPL too, with its full source code.

**Google Cast exception.** The `play` flavor links the Google Cast library (Google Play Services), which is not free
software. As allowed by section 7 of the GPL, Rollando Studio adds the following permission:

> *Additional permission under GNU GPL version 3 section 7:* if you modify this Program, or any covered work, by
> linking or combining it with the Google Play Services libraries (or a modified version of those libraries),
> containing parts covered by the terms of their own licence, the licensors of this Program grant you additional
> permission to convey the resulting work.

The `libre` flavor needs no exception: it contains no non-free library.

The name “Tivicast”, the icon and the Play Store visuals (screenshots, banners) are not covered by this
license: do not use them for another app. Free movies shown in the screenshots are Blender Foundation open movies
(CC BY).

This app is independent and not affiliated with any TV maker, Google or the sites it can play.
