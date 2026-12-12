# HappyCoding Termux

A full Termux clone with Linux Bootstrap inside Android App.

## Features

- **Splash Screen**: Logo + progress bar + % + MB download
- **Terminal Screen**: Full terminal emulator with Linux chroot
- **Settings Screen**: Font size, Theme, Check Update, Re-install Bootstrap
- **File Manager**: Show $HOME files

## Screens

### SplashScreen
- Displays logo and progress during bootstrap download
- Shows download percentage and MB transferred
- Progress bar with extracting and done states

### TerminalScreen
- Top bar with app name and settings
- Terminal view via AndroidView (Termux emulator)
- Custom keyboard at bottom: ESC TAB CTRL ALT / -

### SettingsScreen
- Font size adjustment
- Theme selection (Light/Dark)
- Check for updates from GitHub
- Re-install Bootstrap option

### FileManagerScreen
- Shows $HOME directory files
- File browsing and selection

## Bootstrap Logic

The app includes a Linux Bootstrap that provides:

1. **First Launch**: Downloads bootstrap from GitHub releases
   - URL: https://github.com/termux/termux-packages/releases/download/bootstrap-2024.10.12-r1/bootstrap-<abi>.zip
   - ABI mapping: arm64 -> aarch64, arm -> arm, x86_64 -> x86_64

2. **Extraction**: Extracts to `files/` directory with structure:
   - `files/usr/bin` - Executables
   - `files/usr/lib` - Libraries
   - `files/usr/etc` - Configuration
   - `files/home` - Home directory

3. **Permissions**: Sets `chmod -R 755 files/usr/bin`

4. **Marker**: Creates `files/.bootstrap_done` on completion

5. **Subsequent Launches**: Skips download if `.bootstrap_done` exists

## Environment Variables

- `PREFIX=filesDir/usr`
- `HOME=filesDir/home`
- `PATH=$PREFIX/bin:/system/bin`
- `LD_LIBRARY_PATH=$PREFIX/lib`
- `TMPDIR=$PREFIX/tmp`
- `LANG=C.UTF-8`
- `TERM=xterm-256color`

## GitHub Update

The app checks https://api.github.com/repos/termux-learn-crypto/happycoding-termux/releases/latest
for new versions and downloads/install updates automatically.

## Building

```bash
# Build the app
cd Mayra_Source
./gradlew assembleDebug

# Push to GitHub
git init
git add .
git commit -m "Initial commit"
git branch -M main
git remote add origin https://github.com/termux-learn-crypto/happycoding-termux.git
git push -u origin main --force
```

## License

See LICENSE file for details.