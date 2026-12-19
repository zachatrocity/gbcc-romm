<div align="center">

<picture>
  <img src="docs/banner.svg" alt="GBCC RomM — Game Boy, Game Boy Color, and Game Boy Advance Emulator with First-Class RomM Integration" width="900">
</picture>

<br/>

[![Latest Release](https://img.shields.io/github/v/release/zachatrocity/gbcc-romm?style=for-the-badge&logo=github&color=14b8a6)](https://github.com/zachatrocity/gbcc-romm/releases/latest)
[![Platform](https://img.shields.io/badge/Android-5.0%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://github.com/zachatrocity/gbcc-romm/releases/latest)
[![Systems](https://img.shields.io/badge/Systems-GB%20%7C%20GBC%20%7C%20GBA-6d5ce7?style=for-the-badge)](#three-handhelds-one-clean-app)
[![RomM](https://img.shields.io/badge/RomM-First--Class%20Support-f2c94c?style=for-the-badge&logoColor=black)](https://romm.app)
[![License](https://img.shields.io/badge/License-MIT%20%2F%20MPL--2.0-64748b?style=for-the-badge)](#license)

<p>
  <a href="https://apps.obtainium.imdevjr.com/redirect?r=obtainium%3A%2F%2Fadd%2F%257B%2522id%2522%253A%2522com.philj56.gbcc.romm%2522%252C%2522url%2522%253A%2522https%253A%252F%252Fgithub.com%252Fzachatrocity%252Fgbcc-romm%2522%252C%2522author%2522%253A%2522zachatrocity%2522%252C%2522name%2522%253A%2522GBCC%2520RomM%2522%252C%2522additionalSettings%2522%253A%2522%257B%255C%2522apkFilterRegEx%255C%2522%253A%255C%2522gbcc-romm-universal-release%255C%255C%255C%255C.apk%2524%255C%2522%252C%255C%2522includePrereleases%255C%2522%253Afalse%257D%2522%257D"><b>Install via Obtainium</b></a>
  &nbsp;·&nbsp;
  <a href="https://github.com/zachatrocity/gbcc-romm/releases/latest"><b>Download APK</b></a>
  &nbsp;·&nbsp;
  <a href="#features"><b>Features</b></a>
  &nbsp;·&nbsp;
  <a href="#credits--attribution"><b>Credits</b></a>
  &nbsp;·&nbsp;
  <a href="#building-from-source"><b>Build</b></a>
</p>

</div>

---

> **About this fork**
>
> **GBCC RomM** is a fork of [**gbcc-android**](https://github.com/philj56/gbcc-android) by **Philip Jones (`philj56`)**, pairing the original [**GBCC**](https://gbcc.github.io) Game Boy / Game Boy Color emulator with [**mGBA**](https://mgba.io) (by **Vicki Pfau (`endrift`)** & contributors) for Game Boy Advance, and rebuilding the library experience around **first-class [RomM](https://romm.app) support** — browse, download, view box art & rich metadata, and sync `.sav` files straight from your self-hosted RomM server.

<div align="center">
  <table>
    <tr>
      <td align="center" width="50%">
        <img src="docs/screenshots/library.png" alt="Local ROM library with RomM box art and metadata" width="270"/><br/>
        <sub><b>Local Library</b> · RomM box art, ratings &amp; metadata</sub>
      </td>
      <td align="center" width="50%">
        <img src="docs/screenshots/gbc-portrait.png" alt="Game Boy Color portrait layout with pixel shader" width="270"/><br/>
        <sub><b>Game Boy Color</b> · Portrait skin &amp; LCD subpixel shader</sub>
      </td>
    </tr>
    <tr>
      <td align="center" colspan="2">
        <img src="docs/screenshots/gba-landscape.png" alt="Game Boy Advance landscape layout with L/R shoulder buttons" width="560"/><br/>
        <sub><b>Game Boy Advance</b> · Landscape Indigo skin with L/R shoulder buttons</sub>
      </td>
    </tr>
  </table>
</div>

---

## Features

### First-Class RomM Integration
- **Direct server connection:** Connect over HTTP or HTTPS with username/password (Basic Auth) or a Bearer API token, with a built-in connection test (*Settings → RomM Server* or tap the cloud icon on the toolbar).
- **Rich library browser & search:** Search across your RomM GB, GBC, and GBA libraries, filter by **platform**, **genre**, or **region**, and sort by **name**, **rating**, or **release date**.
- **Box art & game metadata everywhere:** View cover art, release year, genre, rating, developer/publisher, franchises, regions, and summaries both in the RomM browser and on your downloaded local ROMs — complete with a full **Game Details** dialog and metadata-aware local search.
- **One-tap downloads:** Download raw `.gb`, `.gbc`, and `.gba` files directly — or automatically extract ROMs from `.zip` and `.7z` archives on-device.
- **Smart `.sav` cloud sync:**
  - Bidirectional **Smart Sync** (hash + timestamp comparison keeps the newest save), plus manual **Upload** and **Download** with automatic `.sav.bak` backups.
  - Automatic ROM matching by **MD5 / CRC32 hash** or filename for both downloaded and pre-existing local ROMs.
  - One-tap **Sync all saves** in the RomM Library toolbar and optional **auto-upload on game exit**.

### Three Handhelds, One Clean App
| Platform | Core | Highlights |
| :--- | :--- | :--- |
| **Game Boy** (`.gb`) & **Game Boy Color** (`.gbc`) | [**GBCC**](https://github.com/philj56/gbcc) | Accurate C core, custom GBC/SGB palettes, LCD & pixel shaders, save states, rewind/turbo, cheats, rumble & accelerometer |
| **Game Boy Advance** (`.gba`) | [**mGBA 0.10.5**](https://github.com/mgba-emu/mgba) | Built-in HLE BIOS, auto Flash/EEPROM/SRAM save detection, RTC support, GBA Indigo/Glacier/Spice color themes, L/R shoulder buttons, 3:2 portrait & landscape layouts, GBA shaders, save states |

### Built for Touch & Controllers
- **Ergonomic portrait & landscape layouts** with dedicated **L/R shoulder buttons** for GBA and an interactive **Arrange** layout editor.
- **Hardware gamepad support** with full button remapping (including L1/R1 shoulders and emulator shortcuts).
- **Local-first & offline-ready:** Cover art and metadata are cached locally so your downloaded library stays fast and rich even when offline.

---

## Install

### Obtainium (recommended — automatic updates)
1. Install [**Obtainium**](https://github.com/ImranR98/Obtainium).
2. Tap **[Add GBCC RomM to Obtainium](https://apps.obtainium.imdevjr.com/redirect?r=obtainium%3A%2F%2Fadd%2F%257B%2522id%2522%253A%2522com.philj56.gbcc.romm%2522%252C%2522url%2522%253A%2522https%253A%252F%252Fgithub.com%252Fzachatrocity%252Fgbcc-romm%2522%252C%2522author%2522%253A%2522zachatrocity%2522%252C%2522name%2522%253A%2522GBCC%2520RomM%2522%252C%2522additionalSettings%2522%253A%2522%257B%255C%2522apkFilterRegEx%255C%2522%253A%255C%2522gbcc-romm-universal-release%255C%255C%255C%255C.apk%2524%255C%2522%252C%255C%2522includePrereleases%255C%2522%253Afalse%257D%2522%257D)** — or configure manually:
   - **App source URL:** `https://github.com/zachatrocity/gbcc-romm`
   - **APK filter regex:** `gbcc-romm-universal-release\.apk$`

### Direct APK Download
Grab the latest signed `gbcc-romm-universal-release.apk` from [**GitHub Releases**](https://github.com/zachatrocity/gbcc-romm/releases/latest).

---

## Quick Start with RomM

1. Open **Settings → RomM Server** (or tap the cloud icon in the main toolbar) and enter your RomM server URL and credentials, then tap **Test Connection**.
2. Tap the **RomM** button to browse, filter, and download `.gb`, `.gbc`, and `.gba` games directly to your device.
3. Play! Saves automatically sync back to RomM on exit (configurable), or long-press any game → **Sync save with RomM** for manual Smart Sync, Upload, or Download.

---

## Credits & Attribution

GBCC RomM stands on the shoulders of outstanding open-source work:

| Project | Author(s) | Role in GBCC RomM | License |
| :--- | :--- | :--- | :--- |
| [**GBCC**](https://github.com/philj56/gbcc) & [**gbcc-android**](https://github.com/philj56/gbcc-android) | **Philip Jones** ([`@philj56`](https://github.com/philj56)) | Original Android app, UI/shaders, and Game Boy / Game Boy Color emulation core | MIT |
| [**mGBA**](https://github.com/mgba-emu/mgba) | **Vicki Pfau** ([`@endrift`](https://github.com/endrift)) & [contributors](https://github.com/mgba-emu/mgba/graphs/contributors) | Game Boy Advance emulation core (`0.10.5`) | MPL-2.0 (includes `blip_buf`, LGPL-2.1) |
| [**RomM**](https://github.com/rommapp/romm) | **The RomM Team** ([`@rommapp`](https://github.com/rommapp)) | Self-hosted ROM manager, metadata & save sync API | AGPL-3.0 |
| **Libraries & Assets** | Square ([OkHttp](https://square.github.io/okhttp/)), Apache ([Commons Compress](https://commons.apache.org/proper/commons-compress/)), Google ([Material Components](https://github.com/material-components/material-components-android) & Material Icons), `king benis` (`artwiz lemon` tileset font) | Networking, `.7z` extraction, UI components & icons | Apache-2.0 / MIT |

Full license notices are also bundled inside the app under **Settings → Open source licenses**.

---

## Building from Source

Install the Android SDK & NDK (JDK 17), clone with submodules (`gbcc` and `mgba`), and build:

```bash
git clone --recursive https://github.com/zachatrocity/gbcc-romm.git
cd gbcc-romm
./gradlew assembleRelease
```

Release APKs are signed automatically in GitHub Actions using the repository's release keystore secrets and published on every `v*` tag push (e.g. `git tag v0.3.0 && git push origin v0.3.0`).

---

## License

- **GBCC RomM** and the upstream **GBCC / gbcc-android** codebase are licensed under the [**MIT License**](LICENSE).
- The bundled **mGBA** core (`app/libs/mgba`) is licensed under the [**Mozilla Public License 2.0 (MPL-2.0)**](app/libs/mgba/LICENSE), and includes `blip_buf` under [**LGPL-2.1**](app/libs/mgba/src/third-party/blip_buf/license.txt).

*Game Boy, Game Boy Color, and Game Boy Advance are trademarks of Nintendo Co., Ltd. This project is an independent, unofficial client and is not affiliated with or endorsed by RomM or Nintendo. No ROMs or BIOS files are included; supply your own legally backed-up games.*
