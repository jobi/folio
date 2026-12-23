# Folio Android Client (`FolioReader`)

Native Kotlin + Jetpack Compose client for your self-hosted **Folio** EPUB library, with full feature parity to the iOS client plus **BOOX Palma / E-Ink optimizations**.

## Features

- **Zero-Config Discovery**:
  - Races `https://folio/api/discover` (Tailscale Serve), `http://folio:8080/api/discover`, `http://folio:3000/api/discover`, `http://folio.local:8080/api/discover`, and LAN mDNS (`_folio._tcp.`) via Android `NsdManager`.
  - Supports 1-tap pairing via `folio://connect?url=...`.
- **Offline Library & Cover Cache**:
  - Caches catalog metadata locally (`catalog.json`) and two-tier downsampled book covers (`LruCache` + disk cache).
  - Downloads `.epub` files into app-private storage and safely extracts them for instant offline reading.
- **Paginated EPUB Reader**:
  - Uses Android `WebView` with CSS multi-column pagination, horizontal swipe & edge-tap page turning (left 25% prev, right 25% next, center 50% toggle chrome).
  - **BOOX Palma / E-Ink extras**:
    - Hardware **Volume Down / Volume Up** buttons turn pages (toggleable in Settings).
    - **Instant Page Turns** disables slide animations to eliminate e-ink ghosting (on by default and always active in E-Ink theme).
    - *E-Ink / Paper / Sepia / Night* surface themes, 5 font families, font size slider (14–32 pt), and Compact/Standard/Wide margins.
  - Table of Contents bottom sheet with current chapter indicator.
- **Offline-Resilient Bidirectional Sync**:
  - Syncs reading positions (`PUT /syncs/progress` & `GET /syncs/progress/{hash}`) automatically.
  - Protects furthest-along synced progress from other devices (CrossPoint, KOReader, iOS) with an interactive conflict dialog.
  - Queues offline checkpoints locally and auto-flushes via `ConnectivityManager.NetworkCallback` when connectivity returns.

## Building

Requires JDK 17+ and Android SDK 35:

```bash
cd android/FolioReader
gradle assembleDebug
```

The APK will be generated at `app/build/outputs/apk/debug/app-debug.apk`.
