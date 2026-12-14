# PS5Controller

- [iPhone version](#iphone-version-original), the original by @mrcreator1
- [Android version](#android-version), by Chokalp

---

# iPhone version (original)

An all-in-one iPhone tool for a jailbroken PS5: send payloads, run them in order, browse files, control the fan, use your phone as a controller, and install handy packages.

Developed by [@mrcreator1](https://x.com/mrcreator1)

<p align="center">
  <img src="docs/images/menu.jpg" width="260" alt="Main menu">
</p>

## Features

- **Rotary menu.** Put a finger on a tile, drag it round the dial into *Connect Here*, and let go to open it.
- **Scan Network.** Auto detect your PS5 or ping its IP, then confirm before anything connects. If the ELF loader isn't running, the app tells you to jailbreak first.
- **ELF Uploader.** Send any `.elf` to the loader on port 9021.
- **Autoloader.** Build a list of ELFs, drag them into order, and add **time delays** (set the seconds yourself) between steps or before the first one.
- **FTP.** Browse the PS5's files with a built-in FTP client. Touch and hold a file for View, Download, Rename, Duplicate, Copy, Move, Delete and more.
- **Remote.** Use the phone as a PS5 controller. The app asks before starting the remote service (`ps5-client.elf`).
- **Essential Packages.** Recommended payloads come bundled in the app, one tap to send.
- **Fan Control.** Live CPU/SoC temperature, fan speed and target, with Eco, Normal, Ultra Cool and custom targets. A backup of the fan file is saved before every change, with Undo and Restore Original.

## Screenshots

<p align="center">
  <img src="docs/images/autoloader.jpg" width="220" alt="Autoloader with time delays">
  <img src="docs/images/packages.jpg" width="220" alt="Essential packages">
  <img src="docs/images/packages-more.jpg" width="220" alt="More packages">
</p>
<p align="center">
  <img src="docs/images/ftp.jpg" width="220" alt="FTP browser">
  <img src="docs/images/ftp-options.jpg" width="220" alt="FTP file options">
  <img src="docs/images/remote.jpg" width="220" alt="Remote prompt">
</p>

The ELF loader on the PS5 receiving a payload from the app:

<p align="center">
  <img src="docs/images/ps5-loader.jpg" width="420" alt="PS5 showing the ELF loader bootstrapping">
</p>

## How to install (easy guide)

This app isn't on the App Store, so you install it yourself. This is called **sideloading**. It takes about 10 minutes and it's free.

**You need:** an iPhone on iOS 26.5 or newer, a computer (Windows or Mac), a USB cable, and your own Apple ID (the account you use for the App Store). If you're young, ask a parent or guardian before you start.

### Step 1: Download the app
Go to the [Releases page](https://github.com/bartektenDev/PS5Controller/releases/latest) and download **PS5Controller-1.0.ipa** to your computer. Only download it from this page.

### Step 2: Turn on Developer Mode on your iPhone
1. Open **Settings → Privacy & Security**.
2. Scroll to the bottom and tap **Developer Mode**.
3. Switch it **on**, then tap **Restart**.
4. After it restarts, tap **Turn On** and enter your passcode.

(Apple's own page about it: [Enabling Developer Mode](https://developer.apple.com/documentation/xcode/enabling-developer-mode-on-a-device).)

### Step 3: Put the app on your iPhone
Pick **one** of these free tools. They sign the app with your Apple ID so your iPhone will run it.

| Tool | Works on | Good to know |
|------|----------|--------------|
| [Sideloadly](https://sideloadly.io) | Windows and Mac | Easiest to start with. Plug in the iPhone, drag the `.ipa` in, type your Apple ID, press **Start**. |
| [AltStore](https://altstore.io) | Windows and Mac | Can refresh the app for you automatically every week. [Help and FAQ](https://faq.altstore.io). |
| [SideStore](https://sidestore.io) | Windows, Mac and Linux | Like AltStore, but it refreshes without needing your computer. [Docs](https://docs.sidestore.io). |

### Step 4: Trust the app and open it
1. Open **Settings → General → VPN & Device Management**.
2. Tap your Apple ID under **Developer App** and tap **Trust**.
3. Open **PS5 Controller** from your home screen.
4. When it asks to find devices on your local network, tap **Allow**. The app can't find your PS5 without this.

### Good to know
- With a free Apple ID, the app stops opening after **7 days**. Just run the tool again to refresh it (AltStore and SideStore can do this for you).
- Sideloading tools may change the app's name slightly behind the scenes. That's normal.
- This app only works with a PS5 that is **already jailbroken**.

### Video help
Videos change often, so here are YouTube searches that show the newest tutorials:
- [How to sideload an IPA with Sideloadly](https://www.youtube.com/results?search_query=how+to+sideload+an+ipa+with+sideloadly)
- [How to install AltStore](https://www.youtube.com/results?search_query=how+to+install+altstore)
- [How to install SideStore](https://www.youtube.com/results?search_query=how+to+install+sidestore)
- [How to turn on Developer Mode on iPhone](https://www.youtube.com/results?search_query=how+to+turn+on+developer+mode+iphone)

## Getting started

1. Jailbreak your PS5 and start the ELF loader (port 9021).
2. Open the app, tap **Scan** and drag it into *Connect Here*, then pick your PS5.
3. Open any tool the same way.

**Fan Control** talks to PS5 Upload, so send *PS5 Upload* from Essential Packages first, then on the PS5 open PS5 Upload → Settings and turn on **Allow other devices on the network**. Backups are saved over FTP, so start the FTP server too.

## Bundled packages

Payload Manager, kstuff-ng 1.04, FTP Server, ShadowMount+, PS5 Upload, BFpilot, Remote Service, Ghosttooth, GTA 6 Mods Loader, AirPlay, LiveShell and the YouTube mod (ytps5). They live in `PS5Controller/extras/` and belong to their respective authors.

## Build

Open `PS5Controller.xcodeproj` in Xcode (iOS 26.5 or newer), choose your own signing team and bundle identifier, and run it on your iPhone.

---

# Android version

Android version by [Chokalp](https://github.com/Chokalp), a port of the iPhone app (Android 10 or newer). Tested on a OnePlus 12 (Android 13) with a PS5 on firmware 11.60. Other phones and firmware versions are untested.

## Video demo

[Watch the Android app in action](https://photos.app.goo.gl/iLiUkkGdqsieuYef9).

## Install

1. On your phone, download **ps5controller-android-1.0.1.apk** from the [1.0.1 release](https://github.com/Chokalp/PS5Controller/releases/tag/v1.0.1).
2. Open the file. When Android asks, allow your browser to install apps, then tap **Install**.
3. Open **PS5 Controller**.

## Before you open the app

1. Jailbreak your PS5 and **launch elfldr.elf**. Do this again after every reboot.
2. Put the phone and the PS5 on the same Wi-Fi.
3. In the app, open **Scan** and pick your PS5.

kstuff-ng is normally already loaded on a jailbroken console: do not send it a second time on the same boot.

## FTP and Fan Control

- **FTP:** send **FTP Server** from Packages.
- **Fan:** send **PS5 Upload** from Packages, then on the PS5 open PS5 Upload → Settings → turn on **Allow other devices on the network** (only on a network you trust). Also send **FTP Server**: the app backs up your fan setting before any change. The fan is real hardware: try a slightly cooler target first.

## Differences from the iPhone app

- A green **Sent** button in Packages shows what the app has already sent.
- The Autoloader can also add the payloads that come with the app.
- Replacing a file over FTP keeps the old file if the upload fails. The PS5 needs room for both.
- Copy, Duplicate and Download are refused when the phone does not have enough free space.
- The fan's original setting is read back before it is kept, and the newest 20 dated backups are kept.

## Build the APK yourself

You need JDK 17 and the Android SDK (platform 37.1).

```
cd android
./gradlew :protocol:test assembleDebug
```

## Run the unit tests

```
cd android
./gradlew :protocol:test
```

You need JDK 17 and the Android SDK. No phone or PS5 is needed. The HTML report is in `android/protocol/build/reports/tests/test/index.html`.

GitHub Actions runs the tests and builds the APK on each push and pull request that changes `android/` ([workflow](.github/workflows/android-tests.yml)).

## Run the CI

- It starts by itself when you push a change in `android/`, or open a pull request with one. It runs the tests, then builds the APK.
- To run it again, open the **Actions** tab, click a run, then **Re-run all jobs**.
- In a new fork, enable workflows in the **Actions** tab first.

## Publish a release

### 1. Create the signing key (once only)

Skip this if you already have `~/.android/debug.keystore`: phones only accept an update signed with the same key. Back the file up, and never commit it.

```
mkdir -p ~/.android
keytool -genkeypair -keystore ~/.android/debug.keystore -storepass android -keypass android \
  -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
```

The workflow only publishes APKs signed with the key of the existing releases. With a new key, put its SHA-256 fingerprint (lower case, no colons) in the signature check of [the workflow](.github/workflows/android-tests.yml):

```
keytool -list -v -keystore ~/.android/debug.keystore -storepass android | grep SHA256:
```

The workflow also publishes only in `Chokalp/PS5Controller`. In another fork, change that name too.

### 2. Add the key to GitHub (once only)

Print the key as text (on macOS, use `base64 -i` instead of `base64 -w0`):

```
base64 -w0 ~/.android/debug.keystore
```

In **Settings → Secrets and variables → Actions**, create a secret named `ANDROID_KEYSTORE_BASE64` and paste the text. Do not share it anywhere else.

### 3. Release

Raise `versionCode` and `versionName` in `android/app/build.gradle.kts`, commit, then push a tag that matches `versionName`:

```
git tag v1.0.2
git push <remote> android v1.0.2
```

GitHub Actions tests, builds, signs and publishes the release. Then update the download link under **Install**.

---

## Notes

Made for use on your own console. The app only talks to the address you choose, and nothing connects until you confirm.
