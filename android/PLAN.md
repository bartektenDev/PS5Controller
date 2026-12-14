# Android port of PS5Controller

## Decisions
- Personal use only, installed as an APK. The source is GPL v3; so is this port.
- Kotlin and Jetpack Compose. All logic without a screen (network, fan safety checks, backup order, queue) goes in a plain Kotlin module `protocol` (testable without a phone). Only screens go in `app`.
- Look as close to the iOS app as possible, including the rotary menu and animated background.
- Behaviour copies the iOS app. The Swift files in `../PS5Controller/` are the specification, except where "Fixes carried into the port" below says otherwise.
- The 12 payloads listed in `EssentialsScreen.swift` bundled in the APK, taken from `../PS5Controller/extras/` (not `ftpsrv-ps4.elf`).
- The controller disconnects when the app leaves the foreground.
- Phone: OnePlus 12, OxygenOS 13.1 (Android 13). Request `ACCESS_LOCAL_NETWORK` only on Android 17+ (not needed on this phone).
- PS5: firmware 11.60. 13.60 is a goal but stays "untested" until each payload is checked. The console must not be updated without the owner deciding to.
- Build without Android Studio or an emulator. JDK and SDK installed under the home folder; disk space is tight (about 5 GB free at the start).

## Fixes carried into the port
From an audit of the iOS app. The port does these instead of copying the Swift.
1. (step 2) `uploadELF` refuses data that does not start with the ELF magic bytes `7F 45 4C 46` and reports "That isn't an ELF file." Every sender (uploader, packages, queue) goes through it.
2. (step 2) The uploader screen has no IP field. A PS5 is selected only in Scan.
3. (step 3) No button remapping: do not port `pressRawBit`, `mappingChanged`, the `Ghostpad.bits` setter, `resetBits`, the UserDefaults store, or `aliases`. Button bits are the constant `defaultBits`. Do not port `RotationLock.isLandscape` or `ConsoleLink.myIP`.
4. (step 4) Do not port the `AutoloadItem.delay` migration. The queue item has `kind`, `name`, `seconds` only.
5. (step 5) When `CWD` fails for a listing entry that is a symlink, show it as a file (View/Download) instead of an error.
6. (step 5) Copy and Duplicate refuse a file bigger than the phone's free space, before any transfer.
7. (step 6) `keepOriginal` returns the snapshot it took and `backUp` reuses it. `loadBackups` after a change does not call `keepOriginal` again. After a successful backup, delete all but the newest 20 dated copies; never the original.

8. (step 2) Owner's console runs Payload Manager (pldmgr 0.6.6, HTTP on 8084). Its loader and OnionHEN's bind 127.0.0.1 only, so no ELF loader is reachable on 9021 until the standard `elfldr` is loaded. When 9021 is refused and 8084 answers, the app offers "Start ELF loader" which calls the Payload Manager API (header `X-PLDMGR-Request: 1`; `POST /repository_install?id=elfldr` if the slot `repo/elfldr@…` is missing in `GET /list_payloads`, then `POST /loadpayload:<slot>`), then re-probes 9021. Everything else stays on 9021 as on iOS.

## Console setup (owner, FW 11.60)
Each boot: exploit, then elfldr (9021), from Payload Manager or any loader. That is all the app needs. OnionHEN and etaHEN are not required. kstuff-ng is normally already loaded on the console; the bundled copy is an extra for consoles without it, never a second load on the same boot. The app sends ftpsrv (2121) and ps5upload (9180) itself for steps 5 and 6. etaHEN experimental for 11.60 has no 9021 loader and FTP on 1337: not supported.

## Roles
- Supervisor (main session, Fable): hands out one step at a time, reviews, commits.
- `ps5-coder` (Sonnet): writes the code.
- `ps5-tester` (Opus): writes the tests first, then audits.

## Workflow for one step
1. Tester, from the Swift files and the fixes above: writes failing tests in `protocol/src/test/` and a manual checklist for the real PS5. → verify: `./gradlew :protocol:test` compiles and the new tests fail.
2. Coder: makes the tests pass and builds the screens. → verify: `./gradlew :protocol:test assembleDebug` passes.
3. Tester: audits the diff against the Swift and the fixes above. → verify: verdict PASS, or FAIL with file and line.
4. Owner: installs the APK and runs the checklist on the PS5 (step 0: the APK installs and opens). → verify: owner says it works.
5. Supervisor: one commit on branch `android`. Never push.

Protocol tests that must exist by the end of each step: step 1 discovery reply parser; step 3 the 32-byte frame equals a known byte array; step 5 listing parser, PASV parser, `freeName`; step 6 `FanSetting` range (45–85, "v2 90" is console default).

## Working rules (Karpathy guidelines, skill `andrej-karpathy-skills:karpathy-guidelines`)
- Think before coding: state assumptions in the report. If the Swift is ambiguous or two readings exist, name them and stop; do not pick silently.
- Simplicity first: the minimum code that matches the iOS behaviour. No options, abstractions, or error handling for cases the Swift does not have.
- Surgical changes: touch only files the step needs. Do not reformat or "improve" other files. Mention unrelated problems; do not fix them.
- Goal-driven: every step starts with a short "do → verify" plan and ends with the real command output, not a claim.

## Steps
| # | Step | Swift reference |
|---|------|-----------------|
| 0 | Toolchain, project skeleton, empty APK that installs | |
| 1 | Main menu and Find PS5 | MainShell, MainMenuScreen, ScanScreen, PS5Detector, ConsoleLink |
| 2 | Send payloads and bundled packages | ELFSender, ConsoleLink, ELFUploaderScreen, EssentialsScreen |
| 3 | Controller | ConsoleLink, PS5ControllerApp, ControllerScreen, ControllerParts, PadSender, Ghostpad, RemoteGate |
| 4 | Queue | Autoloader, AutoloaderScreen |
| 5 | FTP | FTPClient, FTPBrowser, FTPScreen, FTPSheets |
| 6 | Fan control | FanController, FanWeb, FanStore, FanScreen |

## Build
```
source ~/android-tools/env.sh
cd PS5Controller/android && ./gradlew assembleDebug
```
Debug APK: `android/app/build/outputs/apk/debug/app-debug.apk`
