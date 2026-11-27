# Reelit Native Android APK — Implementation Plan

A pure native Android app (**Kotlin + Jetpack Compose + AndroidX Media3/ExoPlayer + OkHttp**) that delivers full feature parity with the existing `reelit` PWA + Chrome Extension, while replacing the browser/extension hacks with native hardware video playback, pre-buffering, WebView session-cookie login, and audio-muxed downloads.

---

## 1. High-Level Architecture

```mermaid
flowchart TD
    UI["Jetpack Compose UI\nVerticalPager · HorizontalPager · Bottom Sheets"]
    VM["ViewModels & State\nFeedViewModel · AuthViewModel · CommentsViewModel"]
    REPO["Repositories\nRedditRepository · RedgifsResolver · SubscriptionStore · SeenStore"]
    MEDIA["Media3 / ExoPlayer Engine\n3-Player Pool · SimpleCache · MergingMediaSource · MediaMuxer"]
    NET["OkHttp Networking\nRedditCookieJar · old/www Fallback · Optional DoH"]
    AUTH["In-App Login WebView\nreddit.com/login → CookieManager → Keystore/DataStore"]

    UI --> VM
    VM --> REPO
    VM --> MEDIA
    REPO --> NET
    MEDIA --> NET
    AUTH -->|"Session Cookies + User-Agent"| NET
```

### Tech Stack (Minimal, Modern, Fast Build)
* **Language & UI:** Kotlin 2.x, Jetpack Compose (Material 3, Edge-to-Edge OLED Dark Theme)
* **Video & Audio:** AndroidX Media3 (`media3-exoplayer`, `media3-exoplayer-hls`, `media3-datasource-okhttp`, `media3-ui`)
* **Images:** Coil 3 (`coil-compose`, `coil-network-okhttp`, `coil-gif`)
* **Networking & JSON:** `OkHttp 4` + `okhttp-dnsoverhttps` (optional ISP Redgifs DNS bypass) + `kotlinx.serialization`
* **Local Persistence:** `DataStore` (Preferences) + `EncryptedSharedPreferences` / Android Keystore (for Reddit session cookies) + lightweight JSON/Room store for seen reel IDs, recent subreddits, and joined targets
* **Downloads & Muxing:** Android `MediaStore` API + native `android.media.MediaMuxer` (muxes `v.redd.it` video + DASH audio with zero FFmpeg bloat)
* **Target SDK:** `minSdk = 26` (Android 8.0+), `targetSdk = 35`, `compileSdk = 35`

---

## 2. Core Subsystems & Feature Parity Map

### A. In-App WebView Login & Cookie Session Engine (`auth/`)
Replaces `extension/background.js`'s `chrome.cookies` dependency completely:
1. **Shared Mobile Chrome User-Agent:** Both the login `WebView` and `OkHttpClient` use the exact same modern Android Chrome `User-Agent` string so Reddit sees a consistent client fingerprint.
2. **One-Tap WebView Login Screen:**
   * Opens `https://www.reddit.com/login` inside an in-app `WebView` with JS & DOM storage enabled.
   * Monitors page navigations & `CookieManager.getInstance().getCookie("https://www.reddit.com")` for `reddit_session` or `token_v2`.
   * On detection, calls `CookieManager.flush()`, extracts all `.reddit.com` cookies into persistent encrypted storage, automatically injects `over18=1` (`domain=.reddit.com; path=/; Secure`), closes the WebView, and verifies via `GET https://www.reddit.com/api/me.json` to capture `username` and `modhash` (`uh`).
3. **Guest Mode & Session Recovery:**
   * Users can browse public feeds (`r/Popular`, `r/All`, any subreddit) without logging in.
   * If any request returns `401` / `403`, prompts a 1-tap "Re-login / Refresh Session" sheet instead of dead-ending.
   * Supports "Sign Out" (clears `CookieManager` + local cookie jar + cached subscriptions).

### B. Networking, Reddit Client & Media Classifier (`data/`)
Direct port of `site/reddit.js` + `extension/background.js` with native speedups:
* **`RedditCookieJar`:** Persists cookies across app restarts, merges `Set-Cookie` headers from Reddit responses, and always includes `over18=1`.
* **Resilient Fetching:**
  * Appends `raw_json=1` and `_t=<timestamp>` with `Cache-Control: no-cache` for fresh Home feed rotation.
  * Automatic `old.reddit.com` ↔ `www.reddit.com` fallback on `404` or `5xx`.
  * Strips `Referer` on `v.redd.it`, `i.redd.it`, and `preview.redd.it` requests to prevent HTTP 403.
  * Optional **DNS-over-HTTPS (DoH)** toggle in Settings (Cloudflare `1.1.1.1`) to bypass DNS-level ISP blocks on Redgifs without needing a VPN.
* **Media Classifier (`RedditMediaClassifier`):**
  * Handles `crosspost_parent_list` unwrapping and preserves exact classification priority:
    1. **Redgifs** (checked first so preview transcodes aren't misclassified as native Reddit video)
    2. **Reddit Video (`v.redd.it`)** — extracts `hlsUrl`, `fallbackUrl`, ordered DASH audio candidates (`DASH_AUDIO_128.mp4`, `DASH_AUDIO_64.mp4`, `DASH_audio.mp4`), `isGif`, `hasAudio`, dimensions
    3. **Imgur `.gifv` → `.mp4`** (preserving original ID case)
    4. **Reddit Gallery** — prefers `meta.s.mp4` over animated GIFs, picks still posters
    5. **Direct Image** — selects optimal preview resolution matching device screen pixel width
    6. **Text-Only / Self Post** — title + formatted markdown body
* **Concurrent Redgifs Multi-Strategy Resolver (`RedgifsResolver`):**
  * Strategy 1: Cached temporary bearer token (`api.redgifs.com/v2/auth/temporary`, 50-min TTL) → `v2/gifs/{id}` (`sdUrl` for instant playback, `hdUrl` kept for downloads).
  * Strategy 2: Parallel ranged CDN probe (`Range: bytes=0-1024`, validating non-HTML `video/*`, `octet-stream`, or `206`, cancelling body immediately) prioritizing `-mobile.mp4` before `.mp4`.
  * Strategy 3: HTML scrape (`/ifr/{id}`, `/watch/{id}`) only when no Reddit preview cache exists.
  * **Key Upgrade over Web:** Resolves active + next 2 Redgifs reels **in parallel** (`coroutineScope` + `async`) with a 5–6s race to `cachedVideoUrl` and seamless late upgrade if the Redgifs stream resolves afterwards.
* **Account Actions & Discovery:**
  * Authenticated `POST /api/save` & `/api/unsave` (with `modhash`).
  * Authenticated `POST /api/subscribe` for subreddits (`sr_name=sub`) and creators (`sr_name=u_author`).
  * Background sync of `/subreddits/mine/subscriber.json` (up to 400 subscriptions) + live verification via `/r/{sub}/about.json` and `/user/{author}/about.json`.
  * Live debounced subreddit autocomplete via `/api/subreddit_autocomplete_v2.json` with `/subreddits/search.json` fallback.
  * **Home-only Seen Deduplication:** Persisted ring buffer of seen post IDs (up to 2,000), filtering only Home feed (exempting subreddits & creator profiles), with automatic background top-up when filtering leaves <5 items.

### C. Smooth Video & Pre-Buffering Engine (`media/`)
This is what makes the APK dramatically smoother than any browser/WebView approach:
* **3-Slot Recycled `ExoPlayer` Pool (`ReelPlayerPool`):**
  * Only **3 ExoPlayer instances** ever exist in memory (`prev`, `current`, `next`), bound by modulo/index to the active `VerticalPager` window.
  * Eliminates decoder leaks and OOM kills even after scrolling 500+ reels.
* **Instant-Start Pre-Buffering (`SimpleCache` + `CacheDataSource`):**
  * Shared bounded LRU disk cache (`200 MB` in app cache dir).
  * While reel `N` is playing, the `next` player in the pool is already preparing reel `N + 1` (`playWhenReady = false`, buffered to first ~2 seconds at frame 0) — swiping to `N + 1` starts playback almost instantaneously.
  * Custom `DefaultLoadControl` tuned for short-form reels (fast initial buffer ~500ms, capped max buffer ~10s to save mobile data) + `DefaultTrackSelector` capping video bitrate/resolution to screen size.
* **Bulletproof Audio Sync & Fallback:**
  * Native HLS playback (`HlsMediaSource`) for `v.redd.it` with built-in muxed audio.
  * If HLS fails fatally, falls back to `MergingMediaSource(videoFallbackMp4, dashAudioCandidate)` so audio stays frame-locked.
  * **Unmuted by default** (remembers user's mute toggle in DataStore), handles Android audio focus, pauses cleanly on app background/screen lock, and holds `FLAG_KEEP_SCREEN_ON` only while a video is playing.
* **Native Download + Audio Muxer (`MediaDownloader`):**
  * Saves images and Redgifs HD MP4s directly to `Pictures/Reelit` or `Movies/Reelit` via `MediaStore` (visible immediately in Android Gallery, no storage permissions needed on Android 10+).
  * For `v.redd.it`, downloads the MP4 video + best DASH audio track to temp files and combines them via Android's built-in `MediaMuxer` before writing to `Movies/Reelit` — so downloaded Reddit videos actually have sound.

### D. TikTok-Style Jetpack Compose UI (`ui/`)
1. **Main Feed Screen:**
   * Full-screen edge-to-edge OLED black `VerticalPager` (`beyondViewportPageCount = 1`) with 1-page fling snap (`PagerDefaults.flingBehavior`).
   * Subtle ambient backdrop for active reel only (avoiding per-frame blur overhead on off-screen reels).
   * Single tap on media → instant Play/Pause with animated center icon flash.
   * Auto-hiding **Cinema Mode** (fades top bar, metadata, action column, and scrubber after 3.5s of playback; wakes on tap/interaction).
   * **Interactive Scrubber:** Draggable progress bar at bottom with buffered range, orange fill, thumb, and `mm:ss / mm:ss` timestamps.
   * **Nested Gallery Pager:** `HorizontalPager` for multi-image/MP4 galleries with pill dot indicator, `Gallery X/Y` badge, and per-slide autoplay/pause.
   * **Text Post Card:** Centered dark frosted card with scrollable markdown body.
   * Pull-to-refresh at index 0 (plus Refresh in More sheet).
2. **Header & Navigation:**
   * Top-left Feed/Sort pill (`Home / Best`, `r/sub / Hot`, `u/author / New`), center compact source/audio badge (`Video · Sound`, `Redgifs · Sound`, `Cache · Silent`, etc.), top-right Reelit logo button with green/yellow/red session status dot.
   * **Creator Profile Navigation Stack:** Tapping `u/author` pushes a Creator Feed onto the back stack while keeping the parent feed's exact scroll index and loaded list intact in memory — Android Back gesture restores your exact reel instantly with zero reload.
3. **Bottom Sheets (Material 3 `ModalBottomSheet`):**
   * **Feed / Sort / Search Sheet:** Home, `r/Popular`, `r/All`, contextual `+ Join` / `+ Follow`, live subreddit search with icons & subscriber counts, Recent Subreddits with remove/clear, dynamic Sort list + `Top` timeframe chips (`Past hour`..`All time`).
   * **Save / Download Sheet:** Download Media (with progress toast) + Save/Unsave to Reddit Account.
   * **Post Actions ("More") Sheet:** Comments, Refresh Feed, Open on Reddit, Status & Settings.
   * **In-App Comments Sheet:** Fetches `${permalink}.json`, displays collapsible comment threads with scores/OP badges right inside the app.
   * **Account, Settings & Debug Sheet:** Reddit account status, Sign In / Switch Account (WebView), Sign Out, Seen Reels counter + Reset, DNS-over-HTTPS toggle (Redgifs ISP bypass), Cache size + Clear, and in-app Debug Log viewer.

---

## 3. Project Folder Structure

Standalone Android project at `c:\Users\rh22\Desktop\review fix\reelit-android\` (keeping the cloned `reelit/` web repo untouched as reference):

```text
reelit-android/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle/wrapper/                 # Gradle Wrapper (auto-downloads Gradle)
├── gradlew.bat
└── app/
    ├── build.gradle.kts            # Kotlin, Compose, Media3, Coil, OkHttp, Serialization
    ├── proguard-rules.pro          # R8 rules for clean ~12–18 MB release APK
    └── src/main/
        ├── AndroidManifest.xml
        ├── res/                    # App icon (reused from reelit/site/public/), themes
        └── java/com/reelit/app/
            ├── ReelitApp.kt
            ├── MainActivity.kt
            ├── auth/
            │   ├── SessionManager.kt       # Encrypted cookies, over18, modhash, User-Agent
            │   └── RedditLoginWebView.kt   # In-app WebView login & cookie capture
            ├── data/
            │   ├── NetworkModule.kt        # OkHttp, RedditCookieJar, optional DoH
            │   ├── RedditModels.kt         # ReelItem, GallerySlide, CommentNode, SubredditResult
            │   ├── RedditClassifier.kt     # Post classification (exact priority rules)
            │   ├── RedditRepository.kt     # Feeds, search, save, subscribe, comments
            │   ├── RedgifsResolver.kt      # Concurrent 3-strategy resolver + ISP race
            │   └── LocalStore.kt           # DataStore: seen IDs, recents, joined, prefs
            ├── media/
            │   ├── ReelPlayerPool.kt       # 3-instance ExoPlayer pool + SimpleCache
            │   └── MediaDownloader.kt      # MediaStore + MediaMuxer (video+audio mux)
            └── ui/
                ├── theme/Theme.kt          # OLED black + Reddit orange design tokens
                ├── FeedViewModel.kt        # Feed stack, pagination, Redgifs upgrades, state
                ├── FeedScreen.kt           # VerticalPager, Cinema mode, TopNav, Overlays
                ├── ReelPage.kt             # VideoPlayer, GalleryPager, Image, TextCard, Scrubber
                └── sheets/
                    ├── FeedSortSheet.kt    # Feeds, live search, recents, sorts, timeframes
                    ├── SaveSheet.kt        # Download Media vs Save to Reddit
                    ├── CommentsSheet.kt    # In-app Reddit comments viewer
                    └── StatusSettingsSheet.kt # Account, WebView login trigger, DoH, logs
```

---

## 4. Phased Build Plan

| Phase | Deliverable | Scope |
| :--- | :--- | :--- |
| **Phase 1** | **Project Scaffold & Build Pipeline** | Gradle Kotlin DSL setup, dependencies (Compose, Media3, Coil, OkHttp, Serialization), app icons from `reelit/site/public/`, manifest, OLED dark theme. Verify `./gradlew.bat assembleDebug` succeeds. |
| **Phase 2** | **Auth WebView & Networking Core** | `SessionManager`, `RedditCookieJar`, `RedditLoginWebView` (cookie capture + `over18=1` + `/api/me.json`), `NetworkModule` (with DoH option), `RedditClassifier`, `RedditRepository`, and concurrent `RedgifsResolver`. |
| **Phase 3** | **Media3 ExoPlayer Pool & Caching** | `ReelPlayerPool` (3 recycled ExoPlayers), `SimpleCache`, HLS + `MergingMediaSource` fallback, pre-buffering `N + 1`, lifecycle & audio focus handling, `MediaDownloader` with `MediaMuxer`. |
| **Phase 4** | **Feed UI, Gestures & Scrubber** | `VerticalPager` with 1-page fling, `ReelPage` (Video, Gallery `HorizontalPager`, Image, Text card), interactive scrubber, Cinema auto-hide, diagnostic badge, action column, tap-to-pause flash. |
| **Phase 5** | **Sheets, Navigation & Polish** | Feed/Sort/Search sheet, Creator Profile stack with instant state restore, Save/Download sheet, In-App Comments sheet, Account/Settings/Debug sheet, Home seen-post deduplication, pull-to-refresh. |
| **Phase 6** | **Release APK Build** | Signing keystore generation (local release key for consistent sideload updates), R8/ProGuard shrinking, final `assembleRelease` build → ready-to-install `reelit-release.apk`. |

---

## 5. Machine Prerequisites (To Build the APK)

Checked this machine — **`winget` is installed**, while **JDK** and **Android SDK** are not installed yet. Because you only need the compiled `.apk` (no emulator or Android Studio GUI needed), you only need a lightweight CLI toolchain (~450 MB total):

### Recommended: Minimal Local CLI Setup (Lets me compile & verify the APK directly here)
1. **JDK 17** (Eclipse Temurin — required by Android Gradle Plugin 8.x):
   ```powershell
   winget install EclipseAdoptium.Temurin.17.JDK
   ```
2. **Android Command-Line Tools Only** (No Android Studio, no Emulator):
   * Download `commandlinetools-win-*_latest.zip` from [developer.android.com/studio#command-line-tools-only](https://developer.android.com/studio#command-line-tools-only).
   * Extract so `sdkmanager.bat` is at: `C:\Android\Sdk\cmdline-tools\latest\bin\sdkmanager.bat`.
   * Set User Environment Variable `ANDROID_HOME = C:\Android\Sdk`.
   * Accept licenses and install only the compile SDK + build tools:
     ```powershell
     C:\Android\Sdk\cmdline-tools\latest\bin\sdkmanager.bat --licenses
     C:\Android\Sdk\cmdline-tools\latest\bin\sdkmanager.bat "platforms;android-35" "build-tools;35.0.0"
     ```
3. **Gradle:** *Not needed* — the project will include the Gradle Wrapper (`gradlew.bat`), which downloads the exact Gradle version automatically.

### Zero-Install Alternative (Cloud Build)
If you prefer installing **nothing** on this PC, we can instead write the full project + a GitHub Actions workflow (`ubuntu-latest`, which already includes JDK 17 + Android SDK) so pushing to GitHub builds and outputs the `.apk` automatically. *(Downside: I cannot run local compile checks here while coding, so local JDK 17 + CLI SDK is faster and much cleaner.)*
