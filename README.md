<div align="center">

<img src="docs/banner.png" alt="Armoviez" width="320"/>

# Armoviez

**A minimal movie, series and anime player for Android phones and Android TV / projectors.**

[![Latest release](https://img.shields.io/github/v/release/Armanizm/Armoviez-?label=release&color=000000)](https://github.com/Armanizm/Armoviez-/releases/latest)
![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-000000)
![License Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-000000)

</div>

## About

Armoviez is a personal fork of [Aniyomi](https://github.com/aniyomiorg/aniyomi), reshaped into a clean,
black-and-white app for watching films and series on a phone and on a living-room projector.
It keeps Aniyomi's mpv player and extension system, and adds an offline movie database, a TV-friendly
interface, and phone ↔ projector features.

Built with AI-assisted development (vibe coding): I designed the product, chose every feature and tested
it on real devices; an AI assistant wrote most of the code.

## Screenshots

<p align="center">
  <img src="docs/screenshots/discover.jpg" alt="Discover: offline catalogue with filters" width="260"/>
  &nbsp;
  <img src="docs/screenshots/title.jpg" alt="Title details: IMDb rating, cast, trailer, watchlist" width="260"/>
</p>

## Features

**Discover**
- Offline catalogue of ~67,000 titles from IMDb's public datasets, with filters for type, genre, year,
  country, language, age rating and IMDb score
- Curated lists (Top 250, decades, countries), "Similar titles", actor and director pages
- "For you" recommendations and a **What to watch tonight?** random picker based on your taste

**Watching**
- mpv-based player with automatic quality, subtitle delay and size, night mode (volume levelling), sleep timer
- Autoplay next episode, intro skip (anime), trailers
- Remembers the source that worked for each title: one tap to play

**Library**
- Watchlist, watched marks, continue watching, watch stats (time, streak, top genres)
- Kids mode with age limit, full backup and restore

**TV and projector**
- D-pad friendly UI, Android TV launcher "Watch next" row
- **Sync** watchlist and progress between phone and projector over local Wi-Fi (no server, pairing code, encrypted)
- **Play on projector**: pick an episode on the phone, it plays on the projector, and the phone becomes the remote

**Updates**
- In-app updater reading [`version.json`](version.json) from this repository

## Download

| Device | Download |
|---|---|
| Most phones (64-bit) | [Armoviez-arm64-v8a.apk](https://github.com/Armanizm/Armoviez-/raw/main/apk/Armoviez-arm64-v8a.apk) |
| Projectors, TV boxes, older devices (32-bit) | [Armoviez-armeabi-v7a.apk](https://github.com/Armanizm/Armoviez-/raw/main/apk/Armoviez-armeabi-v7a.apk) |

Release notes are in [Releases](https://github.com/Armanizm/Armoviez-/releases).

Requires Android 8.0 or newer. Armoviez ships with no content: you add your own extensions.

## Build from source

```bash
git clone https://github.com/Armanizm/Armoviez-.git
cd Armoviez-
./gradlew assembleRelease
```

Requires JDK 17 and the Android SDK. Release builds need your own signing key (not included).

## Tech

Kotlin · Jetpack Compose · mpv · SQLDelight · Android NSD + AES-GCM for device sync

## Credits and license

Based on [Aniyomi](https://github.com/aniyomiorg/aniyomi) (Apache-2.0), itself based on Mihon / Tachiyomi.
Movie data from [IMDb non-commercial datasets](https://developer.imdb.com/non-commercial-datasets/) and Wikidata;
posters and trailers via Cinemeta.

Licensed under the [Apache License 2.0](LICENSE). See [NOTICE](NOTICE) and [CHANGELOG](CHANGELOG.md).
