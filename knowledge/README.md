# Mayra knowledge

The answers Mayra gives without asking the model. Settings → Mayra → **Knowledge (GitHub)** points at this folder
(default: `termux-learn-crypto/mayra`, branch `main`, folder `knowledge`).

## Files

- `index.json` — the manifest: `version` and the list of files to read.
- every other `*.json` — the answers, in the same format as the app's own `knowledge.json`:

```json
{
  "version": 1,
  "entries": [
    { "id": "greeting", "q": ["hi", "hello", "namaste"], "a": "Hi! Bolo, kya karna hai?" }
  ]
}
```

`q` is the question or a list of every way it can be said; `a` is the answer, said as it is. `id` only shows in
`logcat` (`JarvisKnowledge`).

## Changing answers

1. Edit or add a file and put its name in `index.json` → `files`.
2. **Change `index.json` → `version`** (any text, e.g. `2026-12-11-1`). The phone only downloads the files when that
   version is different from the copy it has; until then it reads just `index.json`.
3. In the app: Settings → Mayra → Knowledge (GitHub) → **Sync now**. On app start it also checks by itself, at most
   once every 6 hours.

If a download is broken (bad JSON, missing file, too big), the phone keeps the last good copy and shows the error on
that settings page. Nothing is ever written outside the app's files, and the user's own `/sdcard/Mayra/knowledge.json`
still overrides these answers.

## Limits

- one file: 100 KB
- all files: 2 MB
- all answers together: 2000
- names: letters, digits, `.`, `_`, `-`, ending in `.json` (no folders)
