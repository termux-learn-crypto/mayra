# Vendored Mayra source (reference only)

Ye folder Maira project me **reference/vendor snapshot** ke roop me rakha gaya
hai. Ye Maira ke Gradle build ka part nahi hai — isse Maira APK me compile
nahi kiya jata.

- Upstream: https://github.com/termux-learn-crypto/mayra
- Branch: `standalone`
- Commit: `c35268f89aef88ec155d8866182eff8707f518b2`
- Commit date: 2026-12-02
- Submodule `termux-am`: `fdc83ef1f3c70b04a19c04e5acd159609a7e5a1d` (TermuxAm v0.8.1)
- License: **GPL-3.0** — original `LICENSE` file is included.
- Downloaded: 2026-12-03

## Mayra ka local environment (source se)

- `app/src/main/java/com/mayraa/data/local/LocalEnvironmentManager.kt`
  - Full rootfs zip (~350 MB arm64 / ~400 MB x86_64) GitHub Releases ke
    `rootfs-v2` tag se download karta hai.
  - Download ke baad SHA-256 verify hota hai; phir zip app-private
    `files/usr` me unpack hota hai.
  - `BootstrapSource.BaseMinimum` Termux packages ka chhota bootstrap bhi
    support karta hai; `LocalZipUri` se offline zip import bhi hota hai.
- `LocalTerminalManager.kt` — unpacked userland me shell/terminal chalata hai.
- `TermuxRelocation.kt` — Termux package paths ko `com.mayraa` package name
  ke saath relocate karta hai (v2.0+).
- `data/local/chroot/ChrootSetup.kt` — proot/chroot Ubuntu runtime setup.
- `app/src/main/assets/bin/*` — helper scripts (git clone, backup/restore).

## Maira me kya integrate hua

Maira ne Mayra ka **rootfs download/unpack + proot runtime** port kiya hai,
poora app nahi:

- `android_app/app/src/main/java/ai/maira/app/MairaEnvironment.kt` —
  `LocalEnvironmentManager.kt` ka Kotlin port: resumable download, SHA-256,
  ZIP Unix modes/symlinks, app-private `usr/` + `home/` extract.
- Rootfs source wahi Mayra release hai (`rootfs-v2`,
  `bootrapz_2026-11-19.zip`, ~400 MB, SHA-256
  `1fbf9c90…6f354b`).
- `proot` + `libtalloc.so.2` + `libandroid-shmem.so` APK assets me bundled
  hain (`assets/proot/arm64-v8a/`), kyunki rootfs zip me proot nahi hota.
- Guest `filesDir` ko `/data/data/com.termux/files` par bind karta hai;
  Mayra jaisa package-name relocation **nahi** hota (Maira ka package
  `ai.maira.app` hi rehta hai).
- Proot fake-root (`-0`) use nahi hota — warna `pkg` root mode me refuse
  karta hai.
- `targetSdk = 28` app-private storage se exec ke liye (Mayra bhi yahi
  karta hai).
- Original Mayra Kotlin app, Compose UI, GPL code Maira ke build me
  compile nahi hote.

## License note

Mayra GPL-3.0 hai. Is source ko Maira ke saath distribute karne ya code
copy karke apna app banana ho to GPL-3.0 obligations follow karne honge
(source + license + same-license derivative). Sirf reference padhne/compare
karne ke liye rakhna alag baat hai. Maira ka apna code is folder se compile
nahi hota.
