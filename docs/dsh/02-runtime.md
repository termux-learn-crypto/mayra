# 02 · Runtime: installing and running dsh

## Where things live

| Path | What | Owner |
|---|---|---|
| `~/.local/share/dsh/versions/<version>/` | `npm install @deepseek-ai/dsh@<version>` prefix (`node_modules/…/dsh/lib/bin.js`) | bridge installer |
| `~/.local/share/dsh/current` → `versions/<version>` | the version in use; switched only after a complete install | bridge installer |
| `~/.local/share/dsh/mayra/` | files the bridge writes on every start: preload, companion plugin, profile patch, log reader, control socket `ctl.sock` | bridge |
| `~/.local/share/dsh/config.json` (0600) | provider, model, effort, max tokens, API keys, custom providers, MCP servers | bridge (from the app) |
| `~/.local/share/dsh/meta.json` | chat titles and archive flags set in the app | bridge |
| `~/.dsh/` (`$DSH_HOME`) | dsh's own data: sessions, attachments, storages, skills | dsh |
| `~/.local/bin/dsh` | launcher for the terminal (same Node flags and preload as the app) | bridge installer |

Same layout as the old branch, except: no `node-<version>/` and no `lib/` (no glibc Node any more).

## Requirements (normal Termux environment)

- Termux packages **`nodejs`** (has 26.13.1; dsh 0.2.2 needs ≥ 24.9, 0.2.3 needs ≥ 24.22.3 or ≥ 26.13.1) and
  **`ripgrep`**. Installed with `pkg install -y nodejs ripgrep` the way Codex is installed
  (`agy_ide_bridge/pkg/codex/install.go` `installTermuxPackage`). Mirror 404s happen (see the Termux stale-mirror
  note); show the install log so the user sees what failed.
- Free space: ~1.5 GB during install (1.1 GB packages + npm cache, deleted at the end), ~2.3 GB while updating
  (old and new version side by side for a moment).

## Install / update (bridge job, the app polls it)

1. Check `node --version` meets the pinned dsh version's minimum; else `pkg install nodejs`.
2. `npm install @deepseek-ai/dsh@<PINNED> @img/sharp-wasm32@<sharp version of that dsh> --no-audit --no-fund
   --omit=dev --loglevel=warn` into `versions/.<version>.partial`, with `npm_config_cache` inside our folder and
   `npm_config_script_shell=$PREFIX/bin/sh`. npm 12 blocks the install scripts; that is wanted.
   The sharp version is read from the installed `sharp/package.json` (two-step install if needed).
3. Apply the Android fixes (below) and verify each one (a missing file = refuse the version, keep the old one).
4. `node --expose-internals --require <preload> bin.js --version` must work.
5. Rename to `versions/<version>`, switch `current`, delete the previous version and the npm cache.
6. Write `~/.local/bin/dsh`. Restart a running dsh on next use.

Remove: stop dsh, delete `~/.local/share/dsh` except `config.json`/`meta.json` (ask), keep `~/.dsh` (chats).

## Version pinning

- The bridge has one constant `pinnedDshVersion` (and the matching sharp version). "Update" installs exactly that.
- A newer dsh is adopted by: install it in the study folder on the phone, run the phone checklist (06-phases.md),
  update the constant and 01-study.md. The app may show "dsh X is available, Mayra supports Y".
- The fixes check what they replace (exported names, file paths). If a check fails the install stops with "this dsh
  version is not supported yet" instead of installing something broken.

## The Android fixes

| Fix | How | Check |
|---|---|---|
| Node internals | start with `node --expose-internals`; overwrite `node_modules/node-addon-require-builtin/lib/index.js` with a JS version (`requireBuiltin(id)` = `createRequire(__filename)(id)`, `isAllowedInternalId`, `getBindingInfo`) | the original exports these 3 names |
| File lock | overwrite `node_modules/@deepseek-ai/node-addon-system/lib/flock.js` with a no-op `export async function tryLockExclusive(fd)` | the original exports `tryLockExclusive` |
| Hard links, folder sync | preload `mayra/preload.cjs` passed with `--require`: `fs.link*` → `copyFile(COPYFILE_EXCL)` on EACCES/EPERM; read-only open of an unreadable directory → no-op handle; then `syncBuiltinESMExports()` | none needed (wraps Node itself, works for any dsh version) |
| ripgrep | create `node_modules/@vscode/ripgrep-<platform>-<arch>/package.json` + `bin/rg` → `$PREFIX/bin/rg` (`process.platform` is `android` on Termux) | `@vscode/ripgrep` resolves `rgPath` |
| Images | `@img/sharp-wasm32` installed next to dsh | `require("sharp")` makes a 4×4 PNG |

Only the first two replace dsh files, and both replace whole tiny files with a stable API (no string patching like the
old branch's `link()` patch).

`process.platform` is `android` under Termux Node. Anything in dsh that checks `linux`/`darwin` falls back (flock was
one); watch stderr for "not supported on android" after each version change.

## Starting dsh

```
node --expose-internals --require ~/.local/share/dsh/mayra/preload.cjs \
     ~/.local/share/dsh/current/node_modules/@deepseek-ai/dsh/lib/bin.js \
     --profile sdk --patch ~/.local/share/dsh/mayra/mayra.patch.yml
```

Env: `MAYRA_DSH_CONTROL=<ctl.sock>`, provider keys (`DEEPSEEK_API_KEY`, `OPENROUTER_API_KEY`, custom ones),
`DSH_HOME` only if the user moved it, `TMPDIR=$PREFIX/tmp`. Working directory: the workspace (or home). Start takes
11–16 s on the phone; `initialize` waits for the plugin tree.

## Ubuntu chroot build

Inside the chroot dsh is a normal Linux glibc install: the official prebuilds exist (`node-addon-require-builtin`,
`node-addon-system`, `sharp`, `@vscode/ripgrep` for linux-arm64), so **no fixes except maybe hard links**. Needs:

- Node ≥ 24.22.3 inside Ubuntu (24.04's apt Node is too old): the official tarball from nodejs.org with its
  SHASUMS256 check (the old branch's `ensureNode` code can be reused) or NodeSource.
- npm install scripts allowed for `@vscode/ripgrep` (or the fake-package trick with Ubuntu's `rg`).
- Test whether `link()` works on `/data/local/mayra` as the app uid inside the chroot; keep the preload either way.
- Agents never run under proot (only the real chroot).

## x86_64 build (later)

Termux has `nodejs` for x86_64; the same fixes with `x64` names (`@vscode/ripgrep-android-x64`). Untested: the x86_64
seccomp filter blocks some syscalls glibc programs use, but Termux Node is bionic, so it should not need the sigsys
shim. Test on the emulator when x86_64 is in scope.

## Generated files (rewritten on every start)

- `preload.cjs` (fixes 3/4), `mayra-dsh-control.mjs` (companion plugin v2, 03-bridge.md), `mayra-read.cjs`
  (session log reader, from the old branch: zstd JSON lines without system prompts, tool schemas and raw streams;
  works on Termux Node, `zlib.createZstdDecompress`), `mayra.patch.yml` (profile patch, 03-bridge.md).
