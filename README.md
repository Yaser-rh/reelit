# 🎬 Reelit — TikTok-Style Vertical Feed for Reddit

Reelit turns your Reddit feeds (**Home**, **Popular**, **All**, **Subreddits**, and **Creator Profiles**) into a fast, full-screen, OLED-dark TikTok/Reels experience with hardware-accelerated video, synced audio, Redgifs HD resolution, nested galleries, and one-tap saves & downloads.

This repository contains **two complete editions** of Reelit:

| Edition | Folder | Best For | Key Highlights |
| :--- | :--- | :--- | :--- |
| **📱 Native Android App (APK)** | [`apk-app/`](./apk-app/) | Android phones (Android 8.0+) — **Recommended** | Pure Kotlin + Jetpack Compose + Media3/ExoPlayer, 3-player pre-buffering pool, in-app WebView Reddit login, Cloudflare DoH ISP bypass, native `MediaMuxer` video+audio downloads, in-app comments |
| **🌐 Web App (PWA) + Extension** | [`web-app/`](./web-app/) | Desktop browsers (Chrome/Brave/Edge) & Titanium Browser | Vite PWA hosted on GitHub Pages + lightweight Manifest V3 companion extension bridging your logged-in Reddit cookies |

---

## ⚡ Quick Start

### 1. Native Android APK (`apk-app/`)
- **Direct APK Download:** 👉 **[Download `reelit-release.apk` (Latest Release)](https://github.com/Yaser-rh/reelit/releases/latest/download/reelit-release.apk)**
- Install the APK on your Android phone (Android 8.0+), open **Reelit**, and tap the top-right **Reelit logo → Sign In with Reddit** (or browse public feeds in Guest Mode).
- Full setup, architecture, and local build instructions: **[`apk-app/README.md`](./apk-app/README.md)**

### 2. Web App + Chrome Extension (`web-app/`)
- **Live Web App (GitHub Pages):** 👉 **[https://yaser-rh.github.io/reelit/](https://yaser-rh.github.io/reelit/)**
- **Extension Package:** 👉 **[`web-app/reelit-extension.zip`](https://github.com/Yaser-rh/reelit/raw/main/web-app/reelit-extension.zip)**
- Full setup guide (Desktop + Android Titanium Browser in English & Arabic): **[`web-app/README.md`](./web-app/README.md)**

---

## ✨ Shared Feature Parity

Both editions deliver the full Reelit experience:

- **Full-Screen Vertical Reels:** Edge-to-edge OLED `#000000` UI, 1-page swipe snap, single-tap Play/Pause flash, interactive progress scrubber, and 3.5s auto-hiding **Cinema Mode**.
- **All Reddit Media Types:** Native `v.redd.it` videos (HLS + DASH audio fallback), **Redgifs** multi-strategy resolver (v2 API → parallel mobile-first CDN probes → HTML fallback + ISP preview failover), Imgur `.gifv` → `.mp4`, multi-slide Reddit **Galleries**, optimal-resolution **Images**, and formatted **Text Posts**.
- **Complete Navigation & Discovery:** `Home`, `r/Popular`, `r/All`, live debounced subreddit search with icons & member counts, recent subreddits, dynamic sort options + `Top` timeframe chips, and **Creator Profile back-stack navigation** that restores your exact reel position on Back.
- **Account Sync & Deduplication:** Authenticated Save/Unsave, Join Subreddit / Follow Creator with background subscription sync, `over18=1` handling, and **Home-only seen-reel deduplication** so you always get fresh reels without hiding subreddit/creator posts.

---

## 📁 Repository Structure

```text
reelit/
├── README.md                           # ← You are here (Overview of both editions)
├── apk-app/                            # Native Android App (Kotlin + Compose + Media3)
│   ├── README.md                       # Android installation, architecture & build guide
│   ├── ANDROID_IMPLEMENTATION_PLAN.md  # Full technical implementation plan
│   ├── app/                            # Android application module (com.reelit.app)
│   └── gradlew / gradlew.bat           # Gradle 8.10.2 wrapper
├── web-app/                            # Web PWA + Companion Chrome Extension
│   ├── README.md                       # Web & Titanium Browser guide (EN + AR)
│   ├── site/                           # Vite + PWA frontend
│   ├── extension/                      # Manifest V3 Reddit Reels Bridge extension
│   ├── reelit-extension.zip            # Packaged extension for mobile browsers
│   ├── CURRENT_BUGS.md                 # Web app known invariants & bug history
│   ├── FUTURE_UPDATES.md               # Web app feature roadmap
│   └── IMPLEMENTATION_LOG.md           # Web app development log
└── .github/workflows/
    ├── deploy.yml                      # Auto-deploys web-app/site to GitHub Pages
    └── android-apk.yml                 # Builds apk-app/ Android APK in CI
```
