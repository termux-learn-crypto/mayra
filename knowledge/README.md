# Mayra knowledge

The answers Mayra gives without asking the model. Settings → Mayra → **Knowledge (GitHub)** points at this folder
(default: `termux-learn-crypto/mayra`, branch `main`, folder `knowledge`).

The answers live here, not in the app: edit a file, bump `index.json` → `version`, then **Sync now** in the app. No new
build, no reinstall. On app start it also checks by itself, at most once every 6 hours.

## Files

- `index.json` — the manifest: `version` and the list of files to read.
- every other `*.json` — the answers, in the same format as the app's own `knowledge.json`:

```json
{
  "version": 1,
  "entries": [
    { "id": "greeting", "q": ["hi", "hello", "namaste"], "a": ["Hi! Bolo, kya karna hai?", "Hello! Kya haal hai?"] }
  ]
}
```

- `q` (or `input`) — the question or a list of every way it can be said.
- `a` (or `responses`) — one answer or a list; one of them is picked on every turn.
- `when` (optional) — `morning`, `afternoon`, `evening` or `night`. While the phone's clock is in that part of the day,
  these answers also join the pool for a plain "hi"/"hello".
- `id` only shows in `logcat` (`JarvisKnowledge`).

Text is matched case-insensitively, without punctuation, with extra spaces ignored, with a held letter collapsed
(`hiiii` → `hi`), and with a typo or two allowed.

### How an answer is picked

- Answers of one input are cycled: every stored answer is used before one comes back, and the previous answer is never
  said twice in a row (2 answers → A, B, A, B…; 3 → A, B, C, A…).
- The language of the question is preferred when that input has at least two answers in it (Devanagari → Hindi,
  romanized Hindi → Hinglish, otherwise English).
- After `bye` (which the app handles itself), the next greeting within 12 hours can be answered with a welcome back.
- A greeting spelled too far off to match gets a short nudge, but only when the whole line is greeting words. Anything
  else goes to the agent as usual.

## Changing answers

1. Edit or add a file and put its name in `index.json` → `files`.
2. **Change `index.json` → `version`** (any text, e.g. `2026-12-11-2`). The phone only downloads the files when that
   version is different from the copy it has; until then it reads just `index.json`.
3. In the app: Settings → Mayra → Knowledge (GitHub) → **Sync now**.

If a download is broken (bad JSON, missing file, too big), the phone keeps the last good copy and shows the error on
that settings page. Nothing is ever written outside the app's files, and the user's own `/sdcard/Mayra/knowledge.json`
still overrides these answers.

## Known exclusions

- `bye`, `bye bye`, `goodbye`, `chalti hoon` — the app itself ends the conversation (microphone off) before reading any
  knowledge file, so answers for them here would never be used.
- `ok`, `okay`, `acha`, `accha`, `thik hai`, `hmm` — kept out on purpose: they are often the answer to something Mayra
  asked ("kisko call karna hai?"), and must reach the model, not the greeting engine.

## Limits

- one file: 100 KB
- all files: 2 MB
- all answers together: 2000
- names: letters, digits, `.`, `_`, `-`, ending in `.json` (no folders)
