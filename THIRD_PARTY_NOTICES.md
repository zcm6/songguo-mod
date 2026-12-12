# Third-Party Notices & Attributions

松果 SONG (`com.songguomusic.app`) is distributed under the **GNU General Public License v3.0 (GPL-3.0)** (see [`LICENSE`](LICENSE)).
All third-party copyrights, trademarks, and licenses remain the property of their respective rights holders.

---

## 1. Mineradio — Immersive Stage & Lyrics Reference (GPL-3.0-only)

The immersive playback stage (`app/src/main/assets/emily/`) adapts and references visual rendering, particle effects, beat analysis, camera motion, and word-by-word lyric presentation from **[XxHuberrr/Mineradio](https://github.com/XxHuberrr/Mineradio)** (GPL-3.0-only) and its `Emily` visual preset.

- Full upstream notices, adaptation notes, and license texts are preserved verbatim under `app/src/main/assets/emily/licenses/`:
  - `GPL-3.0-only.txt`
  - `UPSTREAM-NOTICE.md`
  - `SONG-ADAPTATION-NOTICE.md`
  - `DEMO-NOTICE.md`
  - `three-LICENSE-MIT.txt` (Three.js r128, MIT)
  - `music-tempo-LICENSE-MIT.txt` (music-tempo, MIT)
  - `androidx-webkit-LICENSE-APACHE-2.0.txt` (AndroidX WebKit, Apache-2.0)

---

## 2. MyGo 云音乐 — Plugin Architecture Reference

SONG's plugin management subsystem (`app/src/main/java/com/songguomusic/app/data/plugins/` and `app/src/main/assets/music_plugins_runtime/host.js`) references and implements compatibility with the **MyGo 云音乐** plugin manifest and runtime interface specification, providing an independent Android host implementation.

- **No third-party music source plugins are bundled** in this open-source repository or in the public release APK (`app/src/main/assets/music_plugins/` is intentionally omitted).
- Users may import compatible community or personal plugins at runtime via **Settings → 插件管理**. Each user-installed plugin remains governed by its own upstream license and terms.

---

## 3. Liquid Glass & Visual Effects

- **Backdrop & Shapes** (`io.github.kyant0:backdrop`, `io.github.kyant0:shapes`): Licensed under Apache License 2.0. Complete license preserved in `app/src/main/assets/licenses/Apache-2.0-Backdrop-Shapes.txt`.
- Additional glass shader/UI references and licenses preserved in `app/src/main/assets/licenses/`:
  - `Glass-HQ-liquid-glass-MIT.txt`
  - `Glass-Island-1.4-SONG-chrome-Apache-2.0.txt`
  - `LiquidGlassDemo-MIT.txt`
  - `Lisse-MIT.txt`

---

## 4. Qishui Passport Web Interoperability Notice

The Android Qishui login bridge interoperates with official Qishui/ByteDance Passport Web QR endpoints for the user's own official account login session.
The request shape and interoperability behavior were independently adapted for Android from the public `Wx2yZx/Mineradio-Qishui-QR-Login` reference (GPL-3.0-only), via the pinned reference used by `XxHuberrr/Mineradio`. No Electron or desktop UI source from that project is bundled here.

The login WebView loads the two versioned Passport dependencies from the provider's HTTPS CDN on demand. SONG checks their size and SHA-256 before use. The scripts remain the property of their respective rights holders.

The in-app verification dialog loads the provider's interactive security component over HTTPS when the account requires it. The component remains hosted by the provider. The Android integration uses the [lane128/mygo-music-qishui verification flow](https://github.com/lane128/mygo-music-qishui/tree/dfdc0083f90d668947bb9f83fb1f2f6cb356863e/native/login/page) as an interoperability reference (AGPL-3.0-only, see its [upstream notices](https://github.com/lane128/mygo-music-qishui/blob/dfdc0083f90d668947bb9f83fb1f2f6cb356863e/NOTICE.md)).

The verification page includes [React 18.3.1](app/src/main/assets/licenses/react-18.3.1-MIT.txt) and [React DOM 18.3.1](app/src/main/assets/licenses/react-dom-18.3.1-MIT.txt), Copyright (c) Facebook, Inc. and its affiliates, under the MIT License. The React DOM bundle retains its Modernizr notice.

Qishui playback response handling incorporates work from [xTreeRoot/mygo-music-soda 0.4.11](https://github.com/xTreeRoot/mygo-music-soda/tree/9261e54a9f775d19c26768ffbc352f7c55d6295f) under the MIT License. See [the full copyright and license notice](app/src/main/assets/licenses/Shanhai-soda-MIT.txt).

---

## 5. AndroidX, Media3, Networking & Foundation Libraries

- **AndroidX Media3 1.11.1 (ExoPlayer / MediaSession / OkHttp DataSource)**: Apache License 2.0. License retained in `app/src/main/assets/licenses/media3-LICENSE-APACHE-2.0.txt`.
- **AndroidX WebKit 1.18.0**: Apache License 2.0. License retained in `app/src/main/assets/emily/licenses/androidx-webkit-LICENSE-APACHE-2.0.txt`.
- **OkHttp 5.5.1, Okio, Retrofit 3.0.0, kotlinx.serialization**: Apache License 2.0 (plus Mozilla Public License 2.0 for the Public Suffix List bundled in OkHttp). Notices and licenses retained in `app/src/main/assets/licenses/network-NOTICE.txt`, `network-LICENSE-APACHE-2.0.txt`, and `network-LICENSE-MPL-2.0.txt`.
- **AndroidX Core, Activity, Lifecycle, Compose, Material3, Navigation, Hilt, Room, SQLite, DataStore, Palette & Kotlin Coroutines**: Apache License 2.0. Notices retained in `app/src/main/assets/licenses/androidx-kotlin-foundation-NOTICE.txt`.
- **DataStore Protobuf Runtime**: BSD-3-Clause. Retained verbatim in `app/src/main/assets/licenses/datastore-protobuf-LICENSE-BSD-3-Clause.txt` and `protobuf-v36.1-LICENSE.txt`.
- **Coil 3.6.3** (`coil-compose`, `coil-network-okhttp`, `coil-network-cache-control`): Apache License 2.0. License and notices retained in `app/src/main/assets/licenses/coil-3.6.3-LICENSE-Apache-2.0.txt` and `coil-3.6.3-NOTICE.txt`.
- **ZXing Core** (`com.google.zxing:core`): Apache License 2.0.
- **OpenCC4J** (`com.github.houbb:opencc4j`): Apache License 2.0.
