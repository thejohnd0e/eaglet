<img src="design/eaglet-1024.png" width="96" align="right" alt="Eaglet icon">

# Eaglet

[![Build](https://github.com/thejohnd0e/eaglet/actions/workflows/android-ci.yml/badge.svg?branch=master)](https://github.com/thejohnd0e/eaglet/actions/workflows/android-ci.yml)
[![Latest release](https://img.shields.io/github/v/release/thejohnd0e/eaglet?sort=semver&label=release)](https://github.com/thejohnd0e/eaglet/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/thejohnd0e/eaglet/total?label=downloads&logo=github)](https://github.com/thejohnd0e/eaglet/releases)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](#requirements)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

**Your Eagle library on a tablet or phone, straight from the PC at home.** Eaglet is a free Android app that shows the library open in [Eagle](https://eagle.cool) on your computer: the same sections, folders, sorting and rows of whole pictures, over your own Wi-Fi. No cloud, no account, no copy of the library on the device.

[Website](https://eaglet-app.pages.dev) · [Download](https://github.com/thejohnd0e/eaglet/releases/latest) · [Set up](#set-up) · [Report an issue](https://github.com/thejohnd0e/eaglet/issues)

![Eaglet on a tablet: Eagle's sidebar on the left, rows of whole pictures on the right](design/screenshots/tablet.webp)

*The pictures in the screenshots are made up for the demo.*

## Features

- **Looks like Eagle.** All, Uncategorized, Untagged, Trash and the folder tree sit in a sidebar; pictures keep their proportions in Eagle's Justified rows, and a slider changes their size. On a phone the sidebar slides in; on a tablet it can hide by itself while you scroll.
- **Large libraries.** The first pictures appear while the rest of the list is still being read. Eaglet remembers where you stopped in each library.
- **Search, filters, sorting.** Search by name or tag, filter by file type and tags, and sort by the fields Eagle has: date added, modified or created, title, extension, size, dimensions, rating, duration, or at random.
- **Viewer.** Swipe through the current selection with a filmstrip below, pinch or double-tap to zoom, see the tags, size and dimensions.
- **Every file type.** Pictures open in full. For PSD, video, fonts and everything else the device cannot show, Eaglet displays Eagle's cover and offers **Open With…**, which passes a temporary copy to another app.
- **Sorting into folders.** Press and hold a tile, then draw your finger over the next ones to select a whole run, or take everything with **Select All**. Pick a folder from the tree, by search or from the ones you used last. As in Eagle, files opened in a folder move out of it, and files from the other sections are added to the new folder. Undo is one tap.
- **Trash with Undo.** Move the selected files to Eagle's trash after one confirmation, undo at once or restore them later from Trash. The confirmation can be turned off in **Preferences**. Nothing can be deleted for good from Eaglet.
- **Switching libraries.** Pick another library from the shared folder; Eagle on the computer switches to it as well.
- **Updates from GitHub.** Eaglet checks this repository's releases, downloads the new APK, verifies its SHA-256 and signature, and asks before installing. It can be turned off in **About Eaglet**.
- **Locked folders stay locked.** Eagle's API also returns files from password-protected folders. Eaglet hides them everywhere: in lists, counts, search and Trash.

<p>
<img src="design/screenshots/phone-grid.webp" width="24%" alt="The grid on a phone">
<img src="design/screenshots/phone-sidebar.webp" width="24%" alt="The sidebar on a phone">
<img src="design/screenshots/phone-folders.webp" width="24%" alt="Choosing a folder for the selected files">
<img src="design/screenshots/phone-viewer.webp" width="24%" alt="The viewer with its filmstrip">
</p>

## Requirements

- Android 8.0 or newer, phone or tablet.
- A Windows PC running Eagle, in the same home network as the device. Libraries on a Mac are not supported.
- The folder with your libraries shared over SMB. Read-only access is enough: Eaglet never writes to the share.

Eaglet is developed and tested with Eagle 4.0.0 (build 20260401). Browsing should work with other builds that have the same Web API. Changing folders and moving files to the trash work only with builds on which they were checked, so with any other build Eaglet refuses and says why.

So far it has been used on one tablet and tested on an Android 15 emulator. If something looks wrong on your phone or an older Android, please [report it](https://github.com/thejohnd0e/eaglet/issues).

## Install

Download `Eaglet-<version>.apk` from the [latest release](https://github.com/thejohnd0e/eaglet/releases/latest) and open it on the device. Android asks once to allow installing from that app. Later versions install from inside Eaglet.

## Set up

Eaglet gets the list of files from Eagle's Web API and reads the files themselves from a shared folder, so it needs both.

### 1. Copy the token from Eagle

In Eagle open **Preferences → Developer** and copy the API token. The port is normally `41595`.

### 2. Share the folder with your libraries

Share the folder that *contains* the `.library` folders. A separate Windows user that can only read is the safest choice. For libraries in `D:\Eagle`, run this in PowerShell as administrator:

```powershell
$password = Read-Host "Password for the new user" -AsSecureString
New-LocalUser -Name eaglet -Password $password -PasswordNeverExpires
New-SmbShare -Name Eagle -Path D:\Eagle -ReadAccess "$env:COMPUTERNAME\eaglet"
```

The user also needs permission to read the folder itself (Properties → Security), and the Windows firewall has to let Eagle and File and Printer Sharing through on your private network.

### 3. Fill in the form on the device

| Field | Example | What it is |
|---|---|---|
| Computer IP address | `192.168.0.5` | The PC's address in the home network. `ipconfig` shows it |
| Eagle port | `41595` | From Eagle's preferences |
| Eagle API token | | From Eagle's preferences |
| Folder on the computer | `D:\Eagle` | The shared folder as the PC sees it |
| Network share name | `Eagle` | Its name in the network, without the address |
| Folder inside the share | | Only when the libraries are deeper inside the share |
| SMB user and password | `eaglet` | The user from step 2 |

**Check connection** tests Eagle, the folder mapping and reading files one after another, and names the step that failed.

It is worth reserving the PC's address in the router, so that it does not change.

### If it does not connect

| Message | What to check |
|---|---|
| The computer is not responding | The PC is on, in the same network, and the address is right |
| The computer is reachable, but the port is closed | Eagle is running and the port is right |
| The token was rejected | Copy the token from Eagle again |
| The open library is outside the specified folder | "Folder on the computer" must contain the library now open in Eagle |
| The network folder did not accept the user or password | The Windows user and password from step 2 |
| The network folder has no files of this library | The share name points to the same folder as "Folder on the computer" |

## Privacy and safety

- Eaglet connects to the computer you set up, which must have a private home network address (`10.*`, `172.16–31.*`, `192.168.*`), and to GitHub to check for updates. There are no ads, accounts, analytics or trackers.
- Eagle serves its API over plain HTTP and expects the token in the request. Use Eaglet only in a network you trust.
- The token and the password are encrypted with the Android Keystore, left out of backups and never logged. The connection screen cannot be captured in a screenshot.
- Small previews are cached on the device under names that say nothing about your files. Copies made for other apps are deleted after a day. **Forget connection** removes everything.
- The only things Eaglet ever changes in a library are the folders and the trash state of the files you choose. Each request is sent once and checked by reading the file again; if the outcome is unclear, Eaglet stops and says so instead of retrying.

## Known limits

- Animated GIF, WebP and APNG show their first frame.
- There is no editing of tags, ratings or notes, and folders themselves cannot be created or renamed.
- When a folder in Eagle adds tags to its files by itself, files put there from Eaglet do not get those tags: Eagle's API neither adds nor reports them.
- One Eagle, one open library at a time: that is how Eagle's API works.

## Build

Requirements: JDK 17 and the Android SDK (the Android Gradle plugin downloads the missing platform). Put `sdk.dir` in `local.properties`.

```sh
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
# Instrumented tests on an emulator. They uninstall the app afterwards, so do not run them on a device you use
./gradlew :app:connectedDebugAndroidTest
```

The tests use a fake Eagle and a fake share and need neither Eagle nor a network.

### Release builds

`assembleRelease` is signed only from the environment variables `EAGLET_KEYSTORE_FILE`, `EAGLET_KEYSTORE_PASSWORD`, `EAGLET_KEY_ALIAS` and `EAGLET_KEY_PASSWORD`; without them it stops instead of falling back to a debug key. Pushing a tag `v<versionName>` runs [`release.yml`](.github/workflows/release.yml), which signs with repository secrets and publishes the APK with `SHA256SUMS.txt`; a tag with a hyphen (`v0.3.0-beta1`) becomes a pre-release. Raise `versionCode` for every release.

### Website

[eaglet-app.pages.dev](https://eaglet-app.pages.dev) is the folder `site/`: one static page and a redirect to the newest APK on Cloudflare Pages. `npx wrangler pages dev public` in that folder serves it locally.

## Built with

Kotlin, Jetpack Compose, [OkHttp](https://square.github.io/okhttp/), [SMBJ](https://github.com/hierynomus/smbj), kotlinx.serialization, DataStore and ExifInterface.

## License

[MIT](LICENSE). Eaglet is an independent project, not affiliated with or endorsed by the makers of Eagle.
