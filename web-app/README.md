# 🌐 Reelit Web App (PWA + Companion Chrome Extension)

A personal TikTok/Instagram Reels-style vertical video player for Reddit in the browser, powered by a Vite PWA frontend and a lightweight Chromium Manifest V3 extension bridge that securely proxies requests using your logged-in Reddit session cookies and resolves high-definition Reddit & Redgifs streams.

- **Hosted Live on GitHub Pages:** 👉 **[https://yaser-rh.github.io/reelit/](https://yaser-rh.github.io/reelit/)**
- **Looking for the standalone Native Android App (no browser/extension needed)?** See **[`../apk-app/README.md`](../apk-app/README.md)**.

---

## 📱 Mobile Setup Guide (Titanium Browser / Android)

### English Guide

#### Step 1: Install Titanium & Add Extension
1. Download and install **Titanium Browser** on your Android phone.
2. Download the extension package:
   👉 **[reelit-extension.zip](https://github.com/Yaser-rh/reelit/raw/main/web-app/reelit-extension.zip)**
3. **Extract / Unpack** the `.zip` file using your phone's file manager into a regular folder *(important: the folder must be unpacked)*.
4. Open Titanium Browser, tap the menu **(⋮)** ➔ **Extensions** (or navigate to `chrome://extensions`).
5. Toggle ON **Developer mode** (top-right corner).
6. Tap **Load unpacked** (or `+ (from .zip/.crx/.user.js)`) and select the unpacked folder.
7. Verify that **Reddit Reels Bridge** is loaded and enabled.

#### Step 2: Log In & Install App to Home Screen (PWA)
1. In Titanium Browser, open [reddit.com](https://www.reddit.com) (or `old.reddit.com`) and **log into your Reddit account**.
2. Open a new tab and navigate to:
   👉 **`https://yaser-rh.github.io/reelit/`**
3. Tap the menu **(⋮)** ➔ **Share and save** ➔ **Install and create shortcut** ➔ **Install**.
4. Launch **Reelit** directly from your phone's home screen as a full-screen standalone app!

---

### دليل التشغيل والتثبيت بالعربية (متصفح Titanium للأندرويد)

#### الخطوة 1: تثبيت المتصفح وتفعيل الإضافة (Extension)
1. قم بتحميل وتثبيت متصفح **Titanium Browser** على هاتفك الأندرويد.
2. حمّل ملف الإضافة:
   👉 **[reelit-extension.zip](https://github.com/Yaser-rh/reelit/raw/main/web-app/reelit-extension.zip)**
3. قم بـ **فك الضغط (Extract / Unpack)** عن ملف الـ `.zip` باستخدام مدير الملفات بهاتفك إلى مجلد عادي *(ملاحظة مهمة: يجب فك الضغط عن الملف)*.
4. افتح متصفح Titanium، واضغط على زر القائمة **(⋮)** ➔ ثم **الإضافات (Extensions)** (أو اذهب إلى `chrome://extensions`).
5. فعّل خيار **وضع المطور (Developer mode)** في الزاوية العلوية.
6. اضغط على **Load unpacked** (أو زر إضافة الامتدادات) واختر مجلد الإضافة بعد فك الضغط.
7. تأكد من ظهور إضافة **Reddit Reels Bridge** في القائمة وأنها مفعلة.

#### الخطوة 2: تسجيل الدخول وتثبيت التطبيق على الشاشة الرئيسية (PWA)
1. داخل متصفح Titanium، افتح [reddit.com](https://www.reddit.com) (أو `old.reddit.com`) و**سجّل الدخول إلى حسابك في ريديت**.
2. افتح تبويباً جديداً (New Tab) وادخل إلى رابط الموقع:
   👉 **`https://yaser-rh.github.io/reelit/`**
3. اضغط على قائمة المتصفح **(⋮)** ➔ **مشاركة وحفظ (Share and save)** ➔ **تثبيت وإنشاء اختصار (Install and create shortcut)** ➔ ثم **تثبيت (Install)**.
4. افتح تطبيق **Reelit** الآن من شاشتك الرئيسية كتطبيق مستقل كامل الشاشة!

---

## 💻 Desktop Quick Start & Local Development

1. Open Chrome, Brave, or Edge and go to `chrome://extensions`.
2. Enable **Developer mode** and click **Load unpacked**.
3. Select the [`extension/`](./extension/) folder.
4. Log into Reddit in the same browser profile.
5. Visit **[https://yaser-rh.github.io/reelit/](https://yaser-rh.github.io/reelit/)** or run the dev server locally:

```bash
cd web-app/site
npm ci
npm run dev
```

To build the production PWA bundle:

```bash
cd web-app/site
npm run build
```

---

## ⚙️ How It Works

```text
[ Reelit PWA Frontend (site/) ]
        │
        │  window.postMessage (bridge.js)
        ▼
[ Companion Extension (extension/) ]
        │
        │  fetch with credentials: 'include'
        ▼
[ Reddit & Redgifs APIs ]
```

1. **Cookie-Powered Session:** The companion extension proxies Reddit API calls using your existing browser session cookies — showing your real subscribed Home feed, saves, and subscriptions without storing passwords.
2. **Universal Playback:** Streams `v.redd.it` via `hls.js` with DASH audio fallback, resolves Redgifs streams in the background, and supports galleries, images, and text posts.
3. **Auto-Deployment:** Pushes to `main` automatically build and publish `web-app/site/dist` to GitHub Pages via [`.github/workflows/deploy.yml`](../.github/workflows/deploy.yml).

---

## 📁 Folder Contents

```text
web-app/
├── site/                    # Vite + PWA Frontend
│   ├── index.html           # App shell, header, modals, and bottom sheets
│   ├── main.js              # Entrypoint, navigation stack, sheets, and events
│   ├── bridge.js            # Promise-based extension communication bridge
│   ├── reddit.js            # Reddit JSON client and media classifier
│   ├── feed.js              # Scroll-snap controller, HLS/video player, Cinema mode
│   ├── styles.css           # OLED dark TikTok-style UI styling
│   └── vite.config.js       # Vite + vite-plugin-pwa configuration
├── extension/               # Companion Chromium Extension (Manifest V3)
│   ├── manifest.json        # Host permissions & content script matches
│   ├── background.js        # Service worker (Reddit fetch + Redgifs resolver)
│   └── content.js           # Window postMessage relay
├── reelit-extension.zip     # Packaged extension for Android Titanium Browser
├── CURRENT_BUGS.md          # Known invariants & resolved bug notes
├── FUTURE_UPDATES.md        # Planned web features
├── IMPLEMENTATION_LOG.md    # Detailed web development log
└── README.md
```
