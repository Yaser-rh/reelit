# 📱 Reelit Native Android App (`apk-app/`)

A pure native Android app (**Kotlin + Jetpack Compose + AndroidX Media3/ExoPlayer + OkHttp + Coil 3**) that delivers full feature parity with the Reelit Web App — with zero browser or extension setup, hardware-accelerated video pre-buffering, encrypted WebView cookie login, optional DNS-over-HTTPS ISP bypass, in-app Reddit comments, and native audio-muxed MP4 downloads.

- **Direct APK Download (2.8 MB, signed):** 👉 **[Download `reelit-release.apk`](https://github.com/Yaser-rh/reelit/raw/main/apk-app/reelit-release.apk)**
- **Full Implementation Blueprint:** **[`ANDROID_IMPLEMENTATION_PLAN.md`](./ANDROID_IMPLEMENTATION_PLAN.md)**
- **Requirements:** Android 8.0+ (`minSdk = 26`, `targetSdk = 35`)

---

## ✨ Key Native Features

- **Smooth 3-Player ExoPlayer Pool (`ReelPlayerPool`):**
  - Only 3 recycled `ExoPlayer` instances live in memory (`prev`, `current`, `next`) with a shared **200 MB LRU `SimpleCache`** — pre-buffering the next reel while you watch so swipes start almost instantaneously without memory leaks.
  - Uses `TextureView`-backed `PlayerView` for tear-free `VerticalPager` scrolling.
  - Native HLS playback for `v.redd.it` with automatic `MergingMediaSource` (video + DASH audio) fallback if HLS fails.
- **In-App WebView Reddit Login (`RedditLoginWebView` + `SessionManager`):**
  - Sign in directly to `reddit.com/login` inside the app — automatically captures session cookies into Android Keystore-backed `EncryptedSharedPreferences`, injects `over18=1`, and verifies `/api/me.json`.
  - Full **Guest Mode** support (`r/Popular`, `r/All`, any subreddit) if you don't sign in.
- **Concurrent Redgifs Resolver & Cloudflare DoH Bypass:**
  - Resolves active + next 2 Redgifs reels in parallel across 3 strategies (50-min cached v2 API bearer token → parallel ranged mobile-first CDN probes with non-HTML validation → HTML scrape), with a 6s `cachedVideoUrl` race and seamless late upgrade.
  - Built-in **DNS-over-HTTPS (`1.1.1.1`)** toggle in Settings to bypass DNS-level ISP blocks on Redgifs without a VPN.
- **Native Audio-Muxed Downloads (`MediaDownloader`):**
  - Saves images to `Pictures/Reelit` and videos to `Movies/Reelit` via Android `MediaStore` (visible immediately in Gallery, no storage permission prompt on Android 10+).
  - For `v.redd.it`, downloads the MP4 video + best DASH audio track and muxes them natively with `android.media.MediaMuxer` so saved Reddit videos have sound (with zero FFmpeg bloat).
- **TikTok-Style OLED Dark UI:**
  - 3.5s auto-hiding **Cinema Mode**, tap-to-pause flash, interactive scrubber with buffered range, nested gallery `HorizontalPager`, scrollable markdown text cards, Creator Profile back stack with instant scroll restore, pull-to-refresh, and **In-App Collapsible Comments**.

---

## 📲 Installing the APK on Android

1. Download **`reelit-release.apk`** directly: 👉 **[reelit-release.apk](https://github.com/Yaser-rh/reelit/raw/main/apk-app/reelit-release.apk)**
2. Open the downloaded `.apk` file on your Android phone (allow *"Install unknown apps"* for your browser/file manager if prompted).
3. Launch **Reelit**:
   - Browse `r/Popular` right away in Guest Mode, or
   - Tap the top-right **Reelit icon → Sign In with Reddit** to unlock your personalized **Home** feed, saved posts, and subscriptions.

---

## 🛠️ Building Locally from Source

### Prerequisites
- **JDK 17 or JDK 21**
- **Android SDK** (`platforms;android-35` and `build-tools;35.0.0`) with `ANDROID_HOME` set
- Gradle is **not** required — the included Gradle Wrapper (`./gradlew` / `gradlew.bat`) downloads Gradle `8.10.2` automatically.

### Build Debug APK
```bash
cd apk-app
./gradlew assembleDebug
# Output: app/build/outputs/apk/debug/app-debug.apk
```

### Build Signed & R8-Shrunk Release APK
1. Generate a signing keystore (once):
   ```bash
   cd apk-app
   keytool -genkeypair -v -keystore reelit-release.jks -storetype PKCS12 \
     -keyalg RSA -keysize 2048 -validity 10000 -alias reelit
   ```
2. Create `apk-app/keystore.properties` (gitignored):
   ```properties
   storeFile=reelit-release.jks
   storePassword=YOUR_STORE_PASSWORD
   keyAlias=reelit
   keyPassword=YOUR_KEY_PASSWORD
   ```
3. Assemble the release APK:
   ```bash
   ./gradlew assembleRelease
   # Output: app/build/outputs/apk/release/app-release.apk (~2.8 MB)
   ```

---

## 📁 Project Structure

```text
apk-app/
├── app/src/main/java/com/reelit/app/
│   ├── ReelitApp.kt                    # Singleton app graph & Coil 3 OkHttp/GIF ImageLoader
│   ├── MainActivity.kt                 # Edge-to-edge dark Compose host
│   ├── auth/
│   │   ├── SessionManager.kt           # Encrypted cookies, over18=1, modhash, shared UA
│   │   └── RedditLoginWebView.kt       # In-app Reddit WebView login & cookie capture
│   ├── data/
│   │   ├── NetworkModule.kt            # OkHttp, RedditCookieJar, Referer strip, optional DoH
│   │   ├── RedditModels.kt             # ReelItem, GallerySlide, CommentNode, formatters
│   │   ├── RedditClassifier.kt         # Exact post classification & crosspost unwrapping
│   │   ├── RedditRepository.kt         # Feeds, old/www fallback, search, save, subscribe, comments
│   │   ├── RedgifsResolver.kt          # 3-strategy concurrent Redgifs resolver
│   │   ├── LocalStore.kt               # DataStore: seen ring buffer, recents, joined, prefs
│   │   └── DebugLogger.kt              # In-app ring-buffered debug logger
│   ├── media/
│   │   ├── ReelPlayerPool.kt           # 3-player ExoPlayer pool, SimpleCache, HLS/DASH fallback
│   │   └── MediaDownloader.kt          # MediaStore + native MediaMuxer video/audio muxer
│   └── ui/
│       ├── theme/Theme.kt              # OLED black + Reddit orange Material 3 tokens
│       ├── FeedViewModel.kt            # Feed stack, pagination, Redgifs race/upgrade, state
│       ├── FeedScreen.kt               # VerticalPager, Cinema mode, TopNav, lifecycle
│       ├── ReelPage.kt                 # VideoPlayer, Scrubber, GalleryPager, Image, TextCard
│       └── sheets/
│           ├── FeedSortSheet.kt        # Feeds, live search, recents, sorts, Top timeframes
│           ├── SaveSheet.kt            # Download Media vs Save to Reddit
│           ├── MoreActionsSheet.kt     # Comments, Refresh, Open on Reddit, Settings
│           ├── CommentsSheet.kt        # Collapsible in-app Reddit comments viewer
│           └── StatusSettingsSheet.kt  # Account, WebView login, DoH toggle, Cache, Logs
├── ANDROID_IMPLEMENTATION_PLAN.md      # Full architectural plan
└── README.md
```
