# GBCC RomM

Android front-end to [GBCC](https://gbcc.github.io) (Game Boy & Game Boy Color) and [mGBA](https://mgba.io) (Game Boy Advance) forked from [philj56/gbcc-android](https://github.com/philj56/gbcc-android), with built-in **[RomM](https://romm.app)** integration.

## Features added in GBCC RomM
- **Game Boy Advance support (powered by mGBA)**: play `.gba` ROMs alongside `.gb`/`.gbc` with GBA color themes, L/R shoulder buttons, GBA shaders, save states, RTC support, and RomM `.sav` sync.
- **RomM Server settings** (*Settings → RomM Server* or tap the cloud icon on the main toolbar): connect via HTTP or HTTPS using username/password or Bearer API token, with a built-in connection test.
- **RomM Library browser & downloader**: search your RomM Game Boy / Game Boy Color / Game Boy Advance library, filter by platform/genre/region, sort by name/rating/release date, view box art and rich metadata details, and download individual games directly to your device (supports raw `.gb`/`.gbc`/`.gba`, `.zip`, and `.7z` archives).
- **Downloaded ROM metadata & local search**: caches RomM box art and game metadata (title, release year, genre, rating, developer/publisher, franchises, regions, summary) for local ROMs with a Game Details viewer and metadata-aware local library search.
- **Save sync (`.sav`) to & from RomM**:
  - Long-press any local game → **Sync save with RomM** for Smart Sync (keeps newest), Upload, or Download (with automatic `.sav.bak` backup).
  - Automatic ROM matching for downloaded games and existing local ROMs (by MD5/CRC32 hash or filename).
  - One-tap **Sync all saves** in the RomM Library toolbar and optional automatic save upload on game exit.

## Install

### Obtainium (recommended — automatic updates)
1. Install [Obtainium](https://github.com/ImranR98/Obtainium).
2. Tap **[Add GBCC RomM to Obtainium](https://apps.obtainium.imdevjr.com/redirect?r=obtainium%3A%2F%2Fadd%2F%257B%2522id%2522%253A%2522com.philj56.gbcc.romm%2522%252C%2522url%2522%253A%2522https%253A%252F%252Fgithub.com%252Fzachatrocity%252Fgbcc-romm%2522%252C%2522author%2522%253A%2522zachatrocity%2522%252C%2522name%2522%253A%2522GBCC%2520RomM%2522%252C%2522additionalSettings%2522%253A%2522%257B%255C%2522apkFilterRegEx%255C%2522%253A%255C%2522gbcc-romm-universal-release%255C%255C%255C%255C.apk%2524%255C%2522%252C%255C%2522includePrereleases%255C%2522%253Afalse%257D%2522%257D)** — or add it manually in Obtainium:
   - **App source URL:** `https://github.com/zachatrocity/gbcc-romm`
   - **APK filter regex:** `gbcc-romm-universal-release\.apk$`

### Direct APK download
Download the latest signed `gbcc-romm-universal-release.apk` from the [Releases](https://github.com/zachatrocity/gbcc-romm/releases) page.

## Building from source
Install the Android SDK & NDK, clone recursively, and run:

```sh
./gradlew assembleRelease
```

Release APKs are signed consistently in CI using the repository's release keystore secrets and published automatically when pushing a `v*` tag (e.g. `git tag v0.1.0 && git push origin v0.1.0`).
