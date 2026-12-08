<div align="center">

<img src="docs/readme/mayra-icon.png" alt="Mayra app icon" width="112">

# Mayra

**AntiGem, updated.** A voice-first AI workspace for Android.

*Talk to your phone. Mayra reads the screen, works inside apps, sends WhatsApp messages, drives the browser, fills your logins and sets alarms — while keeping AntiGem's coding agents, Linux terminal, editor and browser.*

[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](https://developer.android.com/jetpack/compose)
[![Go](https://img.shields.io/badge/Bridge-Go-00ADD8?style=flat-square&logo=go&logoColor=white)](https://go.dev)
[![Android](https://img.shields.io/badge/Android-7.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](#install)
[![License](https://img.shields.io/badge/License-GPLv3-blue?style=flat-square)](LICENSE)
[![Build](https://img.shields.io/badge/Build-GitHub%20Actions-2088FF?style=flat-square&logo=githubactions&logoColor=white)](../../actions/workflows/debug-apk.yml)
[![Website](https://img.shields.io/badge/Website-live-5EE7FF?style=flat-square&logo=githubpages&logoColor=white)](https://termux-learn-crypto.github.io/mayra/)
[![Download](https://img.shields.io/badge/Download-APK-FFB86B?style=flat-square&logo=android&logoColor=white)](https://github.com/termux-learn-crypto/mayra/releases/latest/download/mayra-debug.apk)

[Website](https://termux-learn-crypto.github.io/mayra/) · [Download APK](https://github.com/termux-learn-crypto/mayra/releases/latest/download/mayra-debug.apk) · [What's new](#what-this-build-adds) · [Voice](#mayra-the-voice-assistant) · [WhatsApp](#whatsapp-by-voice) · [Browser](#browser-automation-at-domjs-level) · [Trains](#train-tickets-irctc-assist) · [Install](#install) · [Build](#build-from-source)

<img src="docs/readme/mayra-hero.png" alt="Mayra — AntiGem updated, a voice-first AI workspace for Android" width="100%">

</div>

> [!IMPORTANT]
> ### Mayra is the updated AntiGem
> **Mayra = AntiGem ka updated version.** AntiGem (`ai.antigem`) is now **Mayra** (`com.mayraa`). This build keeps
> AntiGem's coding workspace — the agents, the Linux terminal, the editor, the browser and the MCP servers — and adds a
> phone-wide voice layer on top: continuous listening, screen reading, app control, WhatsApp, browser DOM/JS automation,
> an encrypted login vault, replayable macros, schedules, real alarms and a wake word.
>
> This README covers **this build**. The foundation is credited at the [bottom](#credits--license).

---

## Website

**https://termux-learn-crypto.github.io/mayra/**

The website has the full feature tour, screenshots, install steps, permissions, FAQ, privacy policy and the download button:

**[Download the latest APK →](https://github.com/termux-learn-crypto/mayra/releases/latest/download/mayra-debug.apk)**

Every successful `main` build publishes a fresh `debug` release, so that link always points at the newest APK. The
website is the static site in [`website/`](website/), deployed by [`.github/workflows/website.yml`](.github/workflows/website.yml).

---

## What this build adds

<img src="docs/readme/mayra-features.png" alt="Feature overview: vault, macros, WhatsApp, screen control, schedules, alarms, wake word and ad skip" width="100%">

| Area | What it does |
| :--- | :--- |
| **Voice, hands-free** | Spoken commands run immediately. The microphone reopens after every answer and stays open until you say **“bye”** / **“stop”** — like a phone call, not a push-to-talk button. |
| **Wake word** | Say the wake phrase to start listening, including with the screen off. The phrase and match mode are configurable. |
| **Survives reboot / update** | Hands-free and the wake word are restored after a restart, an app update or a time change. |
| **Screen reading** | Every voice turn starts with a live `phone screen:` summary (the app in front and its visible labels) read from the accessibility tree. |
| **Phone control** | Tap by element id, visible text or coordinates; type, swipe, scroll, press keys, open apps, open intents and use Back / Home / Recents / Quick Settings. |
| **Reads whole chats** | “WhatsApp ke messages batao” auto-scrolls through the conversation, collects every screen, then scrolls back to where you were. |
| **WhatsApp automation** | Send, open, read, reply, list unread and start a WhatsApp call — by contact name. |
| **Voice calls** | “Call Rahul” resolves the contact and opens the dialer, without needing the `CALL_PHONE` permission. |
| **Browser DOM/JS** | Mayra's in-app browser exposes DOM inspection, JavaScript evaluation, form filling, clicks, typing and page text to the voice assistant. |
| **Web research** | `jarvis_web_search`, `jarvis_web_read` and `jarvis_web_research`: DuckDuckGo search, clean page text and a search-plus-top-pages digest. Free, no API key, no account. |
| **Research → script** | `jarvis_script_write` researches your prompt on the web and writes a ready script (video/reel/short/podcast/news/presentation) with sources. Saved scripts: `jarvis_script_list/get/delete`. |
| **Video generator** | `jarvis_video_generate` renders text or a saved script as an MP4: title/body slides + optional device narration, encoded on-device with H.264/AAC. No API key, saved to Downloads/Mayra. `jarvis_voice_generate` makes the audio alone. |
| **Thumbnail maker** | `jarvis_thumbnail_generate` draws a YouTube/reel thumbnail PNG from a title (styles, 16:9/9:16/1:1/4:5 sizes, 1–4 variants, optional photo background). No API key, saved to Downloads/Mayra/thumbnails. |
| **Video editor** | `jarvis_video_info/trim/merge/mute/extract_audio/frame` edit existing videos on-device: lossless trim, join, silent copy, audio extraction (M4A) and poster frames (PNG). No API key, saved to Downloads/Mayra/edits. |
| **SEO engine** | `jarvis_seo_generate` builds title ideas, meta description, slug, keywords, hashtags and a description/outline from a topic or saved script. `jarvis_seo_analyze` scores content; `jarvis_seo_page` audits a live URL. No API key. |
| **Video uploader** | `jarvis_upload_prepare` builds an upload package; `jarvis_upload_youtube` drives YouTube Studio in the in-app browser (Create → Upload videos → file → title/description/tags → thumbnail → visibility, stops before Publish unless asked); `jarvis_upload_end_screen` adds an end-screen video (best-effort). |
| **Caller ID & call control** | When a call arrives Mayra says the saved contact name, or the number for an unknown caller. “Call receive karo” answers; “call cut karo” hangs up. Needs notification access for the announcement and Android Automation (plus Phone permission or shell access) for answer/hangup. |
| **Encrypted vault** | Logins are stored as one AES-256-GCM JSON file with an Android Keystore key. Voice fill types the credentials straight into the page, so passwords never enter the chat. |
| **Browser macros** | Start recording, do the steps with the browser tools, stop — the real `browser_*` calls are saved in order and replayed by voice later. |
| **Train tickets** | Ask for a train in Hinglish. Mayra checks the route and date, reports Sleeper (default), 3A and 2A, and tries the next 1–3 dates when the first is full. IRCTC login and passengers fill from the vault; captcha, OTP and payment stay manual. |
| **Schedules** | Run any voice command later, daily or on chosen weekdays. Listed and deleted by voice. |
| **Alarms** | Set, list and delete real alarms by voice (“alarm lagao 7 baje”, “alarm hatao”). They ring with a high-priority notification and speak the label. |
| **YouTube ad skip** | While YouTube is in front, the accessibility service taps **“Skip Ad”** as soon as it appears (settings switch). It recognises the button by text in many languages and by its view id, so a localised or custom player still works; say “Mayra, ad skip karo” for a manual tap. |
| **Notification announcements** | Incoming notifications are read out with the app, sender and text; “kya aya” lists them. |
| **Splash logo** | The first frame now draws the Mayra logo and wordmark instead of a blank theme colour, then fades into the app. |
| **Phone / file tools** | `jarvis_phone_*` and `jarvis_file_*` give the assistant phone control and file read/write/search/move/delete. |

---

## Mayra, the voice assistant

<img src="docs/readme/mayra-voice.png" alt="Mayra voice conversation: WhatsApp, screen reading and alarms, with the microphone staying open" width="100%">

Mayra is the voice layer of the app. It runs on the coding agent you already use (Claude Code, Antigravity, OpenCode or
Codex) in a hidden chat of its own and controls the phone through the built-in `jarvis_mcp` server. The tool names still
start with `jarvis_` for compatibility; the user-facing name is **Mayra**.

### Talk normally

```text
"Mayra, WhatsApp kholo"
"Rahul ko message bhejo — reached home"
"Screen padho"
"Neeche scroll karo"
"Alarm lagao 7 baje"
"Alarm hatao"
"Aaj ke notifications batao"
"YouTube ka ad skip karo"
"Browser me login karo"
"Wahi steps dobara chalao"
"Call Mom"
"Bye"
```

### How the conversation works

- **No send button by default.** Speak naturally; Mayra sends when you pause. “Send it” / “bhej do” also work.
- **It keeps listening.** After every reply the microphone reopens and stays open. “Bye”, “stop”, “bas itna hi” and
  “alvida” end the conversation.
- **It asks before risky actions.** Sending money, posting publicly, calling a real person, uninstalling an app or
  changing security settings is read out and needs a yes. Anything can be set to auto-approve.
- **It answers out loud.** Spoken replies, with quiet mode and male / female / neutral voices in settings.
- **It ignores what is not for it.** Speech aimed at other people is skipped instead of being sent to the model.

### Turn it on

**Settings → Mayra** (the voice settings page):

1. Turn on the voice assistant and pick the agent that runs it.
2. Allow the microphone.
3. Add the `jarvis_mcp` server and let its tools run without asking (Claude Code only).
4. For hands-free: allow notifications, exempt Mayra from battery optimisation, and turn on **Hands-free**.
5. For app control: enable **Android Automation** (accessibility).
6. For names: allow **Contacts**. For alarms: allow **Alarms & reminders**.

---

## It sees the screen and acts inside apps

The accessibility service gives Mayra a live view of the phone, not just the app:

- **Read:** the current app, its visible labels and the full UI tree (`jarvis_phone_tree`).
- **Read more:** `jarvis_phone_read_all` scrolls a chat or list, collects every screen it passes, and returns to the
  starting position.
- **Act:** tap an element id, a visible text such as `text="Send"`, or x/y coordinates; type, swipe, scroll, press keys.
- **Navigate:** open an app, fire an intent, use Back / Home / Recents, pull the notification shade or Quick Settings,
  lock the screen, split screen.
- **Verify:** a gesture fallback and movement checks make scrolling reliable instead of silently doing nothing.

Reading the screen is always allowed. Sending, calling, deleting and other risky actions ask first.

---

## WhatsApp, by voice

| Command | What happens |
| :--- | :--- |
| “Rahul ko message bhejo — reached home” | Opens `wa.me/<number>` for the resolved contact, then taps Send. |
| “WhatsApp kholo” | Opens the app. |
| “Rahul se kya baat hui” | Opens the chat, scrolls through the history and summarises it. |
| “Reply karo — aa raha hoon” | Types and sends in the chat on screen. |
| “Unread messages batao” | Reads the latest WhatsApp notifications without opening the app. |
| “Rahul ko WhatsApp call karo” | Starts a WhatsApp call. |

Sending only needs WhatsApp. Reading and replying inside the app need **Android Automation**. Contact names need
**Contacts**.

---

## Browser automation at DOM/JS level

Mayra's in-app browser is exposed to the voice assistant through the existing `browser_*` tools — no second browser
engine:

- open, switch and close tabs; navigate and go back;
- read the page text, inspect the DOM and run `document.querySelector(...)` or any JavaScript;
- click, type, fill forms, scroll, hover and take screenshots;
- read console logs, network requests and page errors;
- upload files, download URLs and control media.

The assistant uses the DOM/JS path for websites instead of blind screen taps, which makes logins, searches and forms far
more reliable.

### Encrypted vault

```text
"GitHub ka login save karo"
"GitHub me login karo"
"Kaunse logins saved hain?"
```

- One JSON file, encrypted with **AES-256-GCM** using an Android Keystore key (`mayra_vault_key_v1`).
- `jarvis_vault_save`, `jarvis_vault_list`, `jarvis_vault_fill`, `jarvis_vault_get` and `jarvis_vault_delete`.
- `jarvis_vault_fill` types the username and password straight into the page. Passwords are never spoken into the chat.
- Revealing a password needs an explicit request and confirmation.

### Record and replay macros

```text
"Record karo — daily check"
… do the steps with the browser …
"Stop recording"
"Wahi karo dobara"
```

Macros capture the actual `browser_*` calls in order, then replay them. They can be listed, renamed during save, and
deleted by voice. This is repeatable browser automation without writing a script.

---

## Train tickets (IRCTC assist)

```text
"13 May ko Delhi se Mumbai, Sleeper me seat hai?"
"Seat nahi hai to agle 3 din dekh lo."
"Haan, 12952 book karo — IRCTC login vault se bharo."
"OTP aa gaya, main daal raha hoon."
```

Mayra prepares the booking end to end, but it never hides a step from you:

- **One question:** from, to, date and passengers. Class defaults to **Sleeper**; every useful train is also reported
  for **3A** and **2A**.
- **Train details:** number and name, departure–arrival, duration and availability, read from the page. Nothing is
  invented.
- **No seats?** It checks the next **1–3 dates** and compares WL / RAC / available. It never changes your date without
  a clear yes.
- **Both ways:** the IRCTC website in Mayra's in-app browser (DOM/JS) or the IRCTC Rail Connect app through Android
  Automation (screen reading and taps).
- **Login:** after you confirm the train, type the IRCTC username and password in the chat. Mayra stores them in the
  encrypted vault and fills the login form. Passwords are never spoken or repeated.
- **Passengers:** name, age, gender and berth are saved once, then filled again next time.
- **Hard stop:** captcha, OTP and payment are always yours. Mayra never reads an OTP aloud, never enters card/UPI
  details and never presses **Pay**.
- **Confirmed means PNR:** Mayra says the booking is done only when the IRCTC page shows a PNR. A PDF or an SMS alone
  is not proof.

Tools: `jarvis_train_plan` (date fallback, class order, opens the site), `jarvis_train_login` (vault: save / status /
fill / forget) and `jarvis_train_passengers` (vault: save / list / clear).

---

## Web research (free, no API key)

```text
"Mayra, aaj ka news research karo"
"IPv6 aur CGNAT me difference batao, sources ke saath"
"Is phone ka latest price dhundo"
```

- **Search:** `jarvis_web_search` returns the top DuckDuckGo results (title, URL, snippet). No key, no account, no
  Google quota.
- **Read:** `jarvis_web_read` turns one page into clean readable text.
- **Research:** `jarvis_web_research` searches, opens the top pages and returns a digest with each source, so the answer
  is based on what the pages actually say. For sites that need JavaScript or a login, Mayra uses the in-app browser
  instead.

---

## Research → script engine

```text
"Mayra, AI agents par 1 minute ka reel script likho, Hinglish me"
"EV vs hybrid par YouTube video script banao, research karke"
"Mera saved script sunao"
```

- **One command:** `jarvis_script_write(prompt=..., style=video|reel|short|podcast|voice|explainer|news|presentation, language=Hinglish|Hindi|English, length=short|medium|long)`.
- **What it does:** web research karta hai (DuckDuckGo, no API key) → top pages padhta hai → HOOK/INTRO/BODY/OUTRO/CTA script banata hai → sources ke saath phone par save karta hai.
- **Manage:** `jarvis_script_list`, `jarvis_script_get`, `jarvis_script_delete`.
- Facts sources se aate hain; jo confirm na ho, script me clearly bolta hai — invent nahi karta.

---

## Video generator (offline MP4)

```text
"Mayra, is script ka video banao, portrait me"
"EV vs hybrid wale script ki reel banao, narration ke saath"
"Mera saved script 'AI agents…' ko video me convert karo"
```

- **One command:** `jarvis_video_generate(text=… or script_name=…, aspect=portrait|landscape|square, style=dark|light, seconds_per_scene=3, narration=true)`.
- **What it does:** script ko scenes me todta hai → title/body slides banata hai → device voice se narration + H.264/AAC encoding karke **MP4** banata hai → `Downloads/Mayra` me save karta hai.
- **No API key, fully on-device** (MediaCodec/MediaMuxer). Silent chahiye to `narration=false`; sirf audio ke liye `jarvis_voice_generate`.
- Ye slideshow video hai (AI-generated footage nahi) — reliable aur offline.

---

## Thumbnail maker (offline PNG)

```text
"Mayra, 'AI agents in 2026' ka YouTube thumbnail banao"
"Is script ka thumbnail banao, 3 variants ke saath"
"EV vs hybrid reel ke liye cover image, 9:16 me"
```

- **One command:** `jarvis_thumbnail_generate(title=… or script_name=…, subtitle=…, badge=…, style=youtube|bold|neon|minimal|gradient, aspect=16:9|1:1|9:16|4:5, variants=1-4, background_image=…, accent=#FFCC00)`.
- **What it does:** title se bada auto-fitted headline, badge pill, accent bar aur optional play button draw karta hai — gradient ya aapki local photo background par — aur **PNG** `Downloads/Mayra/thumbnails` me save karta hai.
- **Variants:** ek saath 2–4 different palettes (A/B testing ke liye). `background_image` me gallery ki photo ka path de sakte hain.
- **No API key, fully on-device.** YouTube (16:9), reel (9:16), post (1:1 / 4:5) — teeno sizes.

---

## Video editor (existing videos)

```text
"Mayra, is video ko 0:30 se 1:10 tak cut karo"
"Ye teen videos jodo, ek ke baad ek"
"Is video ki awaaz hatao (mute)"
"Is video se audio alag karo"
"Video ka 5 second ka frame nikaalo"
```

- **Tools:** `jarvis_video_info(path)`, `jarvis_video_trim(path, start, end)`, `jarvis_video_merge(paths=[…])`, `jarvis_video_mute(path)`, `jarvis_video_extract_audio(path)` → M4A, `jarvis_video_frame(path, at)` → PNG poster.
- **Lossless & fast:** tracks ko re-encode kiye bina copy karta hai (MediaExtractor/MediaMuxer) — quality waisi hi rehti hai.
- **Merge rule:** sab videos ka codec/resolution/audio same hona chahiye (phone ke same camera se banayi videos aaram se merge hoti hain). Alag ho to pehle trim/mute karke normalise karo.
- **Input:** file path ya `content://` URI. **Output:** `Downloads/Mayra/edits` (frames `Downloads/Mayra/frames`). No API key.

---

## SEO engine

```text
"Mayra, 'AI agents for beginners' ka SEO pack banao, YouTube ke liye"
"Is script ka meta description aur tags banao"
"Ye article SEO friendly hai? score do"
"example.com ka on-page SEO check karo"
```

- **`jarvis_seo_generate`** — topic ya saved script se: 3–8 title ideas (character count ke saath), meta description, slug, keywords, hashtags, YouTube description / blog outline, aur alt text. `platform=youtube|blog|instagram|general`, `language=English|Hinglish|Hindi`.
- **`jarvis_seo_analyze`** — text ka **SEO score (0–100)**: word count, keyword density, keyword title/first-paragraph me hai ya nahi, title/meta length, headings, sentence length — har check ke saath fix.
- **`jarvis_seo_page`** — live URL padh kar on-page audit: title length, H1/H2/H3, words, keyword density, readability + fixes.
- **No API key.** Writing template + statistics based hai (LLM se nahi), isliye facts invent nahi karta — output ko suggestions ki tarah use karo. Page audit ke liye internet chahiye, baaki offline.

---

## Video uploader (YouTube)

```text
"Mayra, ye video YouTube pe upload karo — title, description, tags aur thumbnail ke saath"
"Upload taiyari karo, pehle package dikhao"
"Video upload karo par publish mat karo"
"End screen me pichli video lagao"
```

- **`jarvis_upload_prepare(video, title, description, tags, thumbnail, visibility, end_screen)`** — video check karta hai, thumbnail (khaali ho to `Downloads/Mayra/thumbnails` ki latest) uthata hai, aur `Downloads/Mayra/uploads` me manifest `.json` + readable `.txt` likhta hai.
- **`jarvis_upload_youtube(..., mode=studio)`** — in-app browser (desktop view) me YouTube Studio kholta hai aur chalata hai: **Create → Upload videos → file chooser → title → description → tags → Upload thumbnail → visibility**. Default me **Publish nahi** dabata — aap dekh kar khud publish karo; `publish=true` bolo to Next/Publish bhi dabata hai.
- **`mode=app`** — YouTube app ka upload share screen kholta hai aur title/description Android Automation se bharta hai. Tags, custom thumbnail aur end screen **Studio-only** hain, isliye app mode me sirf package me save hote hain.
- **`jarvis_upload_end_screen(video, end_screen_video)`** — upload + processing ke baad end screen video element lagata hai (best-effort; YouTube layout badalne par exact manual step bata deta hai).
- **Login:** Studio me pehli baar Google sign-in aap khud karo (us tab me). Mayra password/OTP nahi maangta, na type karta hai, na bol kar padhta hai.
- **Honest limit:** YouTube Studio ka layout badalta rehta hai, isliye har step check hota hai aur jo step na mile wahi report hota hai — Publish/Delete bina kahe kabhi nahi dabta.


---

## Calls: caller ID, answer and hang up

- **Who is calling:** with notification access, Mayra announces incoming calls out loud. A saved contact is spoken by
  **name**; an unknown number is spoken as the **number**.
- **Answer:** “Mayra, call receive karo” → `jarvis_phone_answer` (android_global_action `answer_call`). It uses Android's
  Telecom API when the Phone permission is granted, otherwise taps the call screen's Answer button.
- **Hang up:** “Mayra, call cut karo” → `jarvis_phone_hangup` (android_global_action `end_call`). It taps End call, then
  sends the ENDCALL key through ADB/Shizuku/root if needed.
- Needs **notification access** (announcement), **Android Automation** (screen control) and, for the most reliable
  answer, the **Phone** permission (`ANSWER_PHONE_CALLS`). It never touches OTPs, cards or UPI.

---

## Schedules, alarms and the wake word

| Command | Result |
| :--- | :--- |
| “Har roz 8 baje weather batao” | A schedule that runs the voice command daily at 08:00. |
| “Kal 30 minute baad build check karo” | A one-off schedule. |
| “Schedule list karo” / “schedule delete karo” | Lists or deletes schedules by voice. |
| “Alarm lagao 7 baje” | A real alarm that rings and speaks the label. |
| “Alarm list karo” / “alarm hatao” | Lists or deletes alarms. |
| “Wake word on karo” | Enables the wake phrase. |
| “Wake phrase ‘hey mayra’ karo” | Changes the phrase. |

Schedules and alarms are stored with Mayra's own preferences and `AlarmManager` entries, so they can be listed and
deleted by voice, and they are re-armed after a reboot, an update or a time-zone change.

---

## Splash: the logo is on the first frame

<div align="center">
<img src="docs/readme/mayra-splash.png" alt="Mayra splash: logo and MAYRA wordmark on a deep-plum background" width="260">
</div>

The system splash is only a starting window. Once the app draws its first frame the logo is gone, and while Compose
builds the chat the window used to show nothing but the theme colour — a blank splash on some devices, or just the
background without the logo on others.

This build adds an in-window splash in `MainActivity`:

- the same **288dp** logo box as the Android 12+ system splash, so the hand-over is seamless;
- the same **MAYRA** wordmark low on the screen;
- held for **800 ms**, then a **280 ms** fade;
- hidden from screen readers and removed on `onDestroy`.

No new splash dependency: it uses the platform splash attributes that were already packaged, plus a normal Android
`FrameLayout`.

---

## The AntiGem foundation is still here

Mayra keeps the workspace AntiGem was built for:

- **Four coding agents** — Antigravity (`agy`), Claude Code, OpenCode and Codex — with streaming replies, tool cards,
  diffs, approvals and subagents.
- **Bring your own models** — 200+ providers through OpenCode, Anthropic-compatible providers through Claude Code, and
  local models with Ollama or LM Studio.
- **A real Linux environment** — Termux packages, `apt`/`pkg`, bash, Python, Node.js, Git and Go, no root and no proot.
- **Code editor and Git** — syntax highlighting, tabs, find and replace, source control, clone / commit / pull / push.
- **In-app browser** — preview local dev servers, desktop and mobile modes, Eruda DevTools.
- **MCP servers** — Browser, Terminal, Android, Notes, Theme, REA, plugins and more.
- **Plugins, notes, themes, backups and an in-app update check.**

<table>
  <tr>
    <td align="center" width="25%"><img src="docs/readme/screens/agent_picker.webp" alt="Pick an agent" width="200"><br><sub>Four agents, one app</sub></td>
    <td align="center" width="25%"><img src="docs/readme/screens/chat_agent_working.webp" alt="An agent working: thinking, to-do list and edits" width="200"><br><sub>Thinking, to-dos and live edits</sub></td>
    <td align="center" width="25%"><img src="docs/readme/screens/code_editor.webp" alt="Code editor with tabs and syntax highlighting" width="200"><br><sub>Code editor</sub></td>
    <td align="center" width="25%"><img src="docs/readme/screens/terminal_fastfetch.webp" alt="Linux terminal running fastfetch" width="200"><br><sub>Real Linux terminal</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/readme/screens/browser_live_preview.webp" alt="In-app browser previewing a local app" width="200"><br><sub>Live preview in the browser</sub></td>
    <td align="center"><img src="docs/readme/screens/themes_light.webp" alt="Light and dark themes" width="200"><br><sub>Light and dark themes</sub></td>
    <td align="center"><img src="docs/readme/screens/settings.webp" alt="Settings" width="200"><br><sub>Settings</sub></td>
    <td align="center"><img src="docs/readme/screens/model_picker_usage.webp" alt="Model picker with plan usage" width="200"><br><sub>Models and plan usage</sub></td>
  </tr>
</table>

> The screenshots above are from the Mayra/AntiGem UI this build is based on. The new voice, WhatsApp, vault, macro,
> schedule and alarm flows live behind the voice settings page and the `jarvis_mcp` tools.

---

## Install

Mayra is installed as **`com.mayraa`**, so it can live next to the old AntiGem and the real Termux app.

1. Open the **[website](https://termux-learn-crypto.github.io/mayra/#download)** or the **[latest release](https://github.com/termux-learn-crypto/mayra/releases)** and download `mayra-debug.apk`.
2. Install it. Android will ask to allow installs from your browser or file manager.
3. Open Mayra and grant the permissions for the features you want:

| Permission | Needed for |
| :--- | :--- |
| **Microphone** | Voice commands and hands-free. |
| **Android Automation** (accessibility) | Screen reading, taps, scrolling, WhatsApp read/reply, YouTube ad skip. |
| **Notification access** | Reading incoming notifications out loud. |
| **Contacts** | “Call Rahul”, “WhatsApp Rahul”. |
| **Alarms & reminders** | Voice alarms. |
| **Battery: unrestricted / no optimisation** | Keeping hands-free alive with the screen off. |

The debug APK is large (~78 MB) because it bundles the app, the Go bridge and the on-device assets. It is a debug build,
not a Play Store release.

---

## Build from source

Requirements: JDK 21, Android SDK, Go, and enough RAM for a Gradle build. The GitHub Actions workflow builds on a clean
runner with `:app:assembleDebug`.

```bash
# Debug APK
./gradlew :app:assembleDebug

# Output
app/build/outputs/apk/debug/app-debug.apk
```

The workflow is [`.github/workflows/debug-apk.yml`](.github/workflows/debug-apk.yml). It sets up a stable debug signing
key from repository secrets:

- `MAYRA_DEBUG_KEYSTORE_BASE64`
- `MAYRA_DEBUG_STORE_PASSWORD`
- `MAYRA_DEBUG_KEY_ALIAS`
- `MAYRA_DEBUG_KEY_PASSWORD`

Signing secrets are never committed. The workflow uploads the APK as the `mayra-debug-apk` artifact.

---

## Project layout

```text
app/                         Android app (Kotlin, Jetpack Compose)
  src/main/java/com/mayraa/
    MainActivity.kt          app entry point and the first-frame splash
    data/jarvis/             voice assistant, MCP server and tools
      JarvisMcp.kt           tool registry and dispatch
      JarvisVault.kt         encrypted login vault
      JarvisMacros.kt        browser macro record / replay
      JarvisWhatsApp.kt      WhatsApp send / read / reply / call
      JarvisScheduler.kt     schedules, alarms, wake word
      JarvisTrain.kt         train search assist, IRCTC login and passengers
      JarvisContacts.kt      shared contact resolver
    ui/                      Compose UI
  src/main/res/layout/       startup_splash.xml and other layouts
agy_ide_bridge/              Go bridge that supervises the agents
docs/                        guides and README images
.github/workflows/           debug APK and website builds
```

The voice tools are still named `jarvis_*` internally. That is intentional: existing chats, skills and MCP configs keep
working after the rename to Mayra.

---

## Privacy

- This website has no accounts and no first-party analytics.
- The app sends **anonymous install and update counts** to TelemetryDeck: a salted hash of the Android ID, the app version, the Android version and the device model. No chats, prompts, code, files, terminal output, emails or API keys. Debug builds are marked as test data and session tracking is off.
- Chats, files, the encrypted vault, macros, schedules and alarms stay on the device. AI providers receive only what you send them.
- Full policy: [Privacy](https://termux-learn-crypto.github.io/mayra/privacy.html).

---

## Credits & license

Mayra is an updated, rebranded build of **AntiGem** by [Santosh Kurmi](https://github.com/Santoshkurmi), used and
extended under the **GNU General Public License v3.0**. AntiGem, Mayra and the original app source remain the work of
their authors; this repository documents the changes made for this build.

- License: [GPL-3.0](LICENSE)
- Package: `com.mayraa`
- Base: AntiGem / Mayra (`ai.antigem` → `com.mayraa`)

If you redistribute this app or a modified version, keep the GPL-3.0 license and make the source available.
