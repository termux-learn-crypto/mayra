# DeepSeek Harness (dsh) as an Mayra agent

Goal: add DeepSeek Harness (`dsh`, npm `@deepseek-ai/dsh`) as a 6th chat agent next to AGY, Claude Code, OpenCode,
Codex and Local, written fresh on `standalone`. The old attempt (branch `deepseek`, commit `f5e59dea`, 16 Nov 2026) is
used as research only, not merged.

Read in this order:

| File | What |
|---|---|
| [01-study.md](01-study.md) | What was measured on the phone on 2026-12-02: runtime, events, tools, numbers |
| [02-runtime.md](02-runtime.md) | Installing and running dsh on Android (Termux Node + fixes), versions, disk, chroot, x86_64 |
| [03-bridge.md](03-bridge.md) | Go `pkg/dsh` in the bridge: process, JSON-RPC, events, chats on disk, companion plugin, config |
| [04-chat.md](04-chat.md) | How dsh events become today's chat: messages, tool cards, images, questions, plan, subagents, Stop |
| [05-app-wiring.md](05-app-wiring.md) | Every app place a new agent must be added, settings pages, shared features |
| [06-phases.md](06-phases.md) | Build order, phone test after each phase, risks |

## Decisions (agreed 2026-12-02)

1. **Pinned dsh version.** The bridge installs one version we tested. A new dsh version is adopted only after it was
   tested on the phone (the Android fixes touch dsh internals).
2. **Permissions on Android: full access only** at first, like the old branch. Android has no sandbox backend for dsh
   (no bubblewrap, the phone kernel has no Landlock), so dsh almost never asks for approval. An app-side "Ask before
   running" mode is a later, optional phase (04-chat.md § Approvals).
3. **Providers:** a built-in list (DeepSeek, OpenRouter, OpenAI, Anthropic, Google, …) plus **custom OpenAI-compatible
   providers** (base URL + key + models), so keys like Sail work.
4. **First release: normal arm64 and the Ubuntu chroot build.** x86_64 later (needs its own test).
5. **Disk:** dsh's packages are not stripped (fragile); the npm cache is deleted after install and only one dsh version
   is kept on the phone (~1.1 GB instead of ~2.5 GB).

## Status

- 2026-12-02: study done on the phone (01-study.md); plan written. No code yet.
- Study copy on the phone: `com.mayraa` `~/dsh-study` (dsh 0.2.2-rc.5, ~1.4 GB, test keys). Delete when not needed.

## Next

Phase 1 in [06-phases.md](06-phases.md): runtime and install in the bridge.
