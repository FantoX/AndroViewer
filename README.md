<div align="center">

<img src=".github/images/logo.png" width="128" alt="AndroViewer logo">

# AndroViewer

**Your PC on your phone. Your phone on your PC.**<br>
The real UltraViewer, running on Android, in both directions.

[Website](https://androviewer.shubhapratimbiswas.tech/) · [Download](https://github.com/FantoX/AndroViewer/releases/latest) · [How it works](#how-it-works) · [Get started](#get-started) · [Build it](#build-it)

<img src=".github/images/demo.gif" width="860" alt="Sliding on the phone moves the pointer on the PC. Then clicks on the PC open apps on the phone.">

</div>

UltraViewer is a remote control program for Windows, and it has no official Android app. AndroViewer puts it on Android, so that a phone can be on either end:

- **Control a PC.** Type the ID and password that UltraViewer shows on the PC, then see its screen and use it by touch.
- **Share your phone.** Someone with ordinary UltraViewer types the ID and password of your phone. After you agree, they see its screen, and they can tap and type if you allow that.

The other side needs nothing but UltraViewer. The phone needs no root and no second app.

> [!IMPORTANT]
> **AndroViewer is unofficial.** It is an independent project, not made, approved or supported by the maker of UltraViewer. When you use it, you use UltraViewer, so its terms apply to you.
>
> UltraViewer's own pages: [Website](https://www.ultraviewer.net/en/) · [Download for Windows](https://www.ultraviewer.net/en/download.html) · [Terms of Service](https://www.ultraviewer.net/en/tos.html) · [Privacy Policy](https://www.ultraviewer.net/en/privacy.html)

## What it looks like

### Someone uses your phone

<p align="center">
<img src=".github/images/visit-asks.webp" width="23%" alt="A notification over the home screen: Asha wants to see this phone. Decide, or Don't allow.">
<img src=".github/images/visit-answer.webp" width="23%" alt="AndroViewer asks: Let them see and control, Only show my screen, or Don't allow">
<img src=".github/images/visit-control.webp" width="23%" alt="Someone at a PC has typed the word display into the search field of the phone's settings">
<img src=".github/images/visit-end.webp" width="23%" alt="The tab at the edge of the screen lists Asha with a Disconnect button">
</p>

1. **They connect.** They have typed your ID and password into UltraViewer on their PC.
2. **You decide.** See and control, only see, or neither. Until then they see nothing of the phone.
3. **They click and type.** A click is a tap, and their keyboard types on the phone.
4. **You end it.** The tab at the edge shows who is connected, whichever app you are in.

### You use a PC

<img src=".github/images/gestures.webp" alt="The help that opens with the first session. Slide to move the pointer, tap to click, hold to right-click, slide two fingers to scroll. At the side are Keyboard, Keys, Mouse, Scroll up, Scroll down, More and Disconnect.">

The PC's screen fills the phone, and your finger moves its pointer. This help opens with your first session. **Keyboard**, **Keys**, **Mouse**, the two **Scroll** buttons and **Disconnect** stay at the side.

## How it works

AndroViewer runs the unchanged Windows version of UltraViewer on your Android phone. UltraViewer handles the connection at both ends. AndroViewer translates between touch, mouse and keyboard input without a server of its own.

### From phone to PC

In *Mouse* mode, slide your finger until the pointer reaches Photos on the PC's taskbar. Tap once. AndroViewer presses and releases the left mouse button at the pointer. Photos opens on the PC, and UltraViewer sends the updated screen back to your phone.

<picture>
  <source media="(prefers-reduced-motion: reduce)" srcset=".github/images/control-pc.svg?view=still#still">
  <img src=".github/images/control-pc.svg" width="960" alt="A tap on Android sends a left click to the PC. Photos opens on Windows, then the same photo appears on the phone.">
</picture>

### From PC to phone

Asha enters your phone's ID and password in UltraViewer. Her PC shows **Waiting for the phone** until you choose **Let them see and control** and confirm sharing with Android. When she clicks Photos in her UltraViewer window, AndroViewer's accessibility service taps the icon on your phone.

<picture>
  <source media="(prefers-reduced-motion: reduce)" srcset=".github/images/share-phone.svg?view=still#still">
  <img src=".github/images/share-phone.svg" width="960" alt="The PC waits for your approval in AndroViewer and Android. Asha then clicks Photos in the shared screen, and the app opens on your phone.">
</picture>

### What becomes what

| On the phone | On the PC | | On the PC | On the phone |
|---|---|---|---|---|
| Slide | Pointer moves | | Click | Tap |
| Tap, tap twice | Click, double-click | | Press and move | Slide |
| Hold, or tap with two fingers | Right click | | Mouse wheel | Scroll |
| Hold, then slide | Drag | | Right click, or Esc | Back |
| Slide two fingers, or the Scroll buttons | Mouse wheel | | Middle click | Recent apps |
| Keyboard and key bar | Keys | | Windows key | Home |
| Pinch | Zooms the picture | | Keyboard | Types in the field you tapped |

If you would rather tap things directly, change *Mouse* to *Touch* at the side of the picture.

### How a Windows program runs on a phone

UltraViewer and .NET run unchanged inside AndroViewer. Wine provides the Windows functions they call, and Box64 translates x86 instructions for the phone's ARM processor. Wine's server runs locally on the phone.

<picture>
  <source media="(prefers-reduced-motion: reduce)" srcset=".github/images/runtime.png">
  <img src=".github/images/runtime.gif" width="960" alt="AndroViewer's drivers pass the picture and sound through its native library to Android. Touch and keyboard input travel back through Wine to UltraViewer.">
</picture>

Wine 10.10, Box64 and the C library are built from source with changes that UltraViewer needs on a phone. [runtime/README.md](runtime/README.md) lists each change and what goes wrong without it.

## Get started

You need a phone with Android 8 or newer, a 64-bit ARM processor and about 2 GB of free space.

1. Install [AndroViewer.apk](https://github.com/FantoX/AndroViewer/releases/latest/download/AndroViewer.apk) and open it.
2. Tap **Download and install**. The app gets UltraViewer from its maker and .NET Framework 4 from Microsoft, and sets both up. Keep the phone charging. This happens once.
3. To **control a PC**, type its ID and password under *control a pc* and tap **Connect to partner**.
4. To **share the phone**, read out the ID and password under *this phone*. When someone connects, tap **Let them see and control**, or **Only show my screen**, and confirm Android's own question.

The first time you let someone control the phone, Android wants AndroViewer turned on in its accessibility settings. The app takes you there and goes on by itself afterwards. If the switch is grey, open the phone's Settings, Apps, AndroViewer, tap ⋮ and choose **Allow restricted settings**. Android does that with apps that don't come from a store.

## Features

- **A floating key bar** with Esc, Tab, Ctrl, Alt, Win, arrows and F keys. It comes when you tap *Keys*. Drag it by its dots to where it suits you, or fold it up with the arrow at its end.
- **A tab at the edge of the screen** while a connection is open. It brings you back to the PC, or lists who is connected to your phone and disconnects them.
- **A question every time.** Nobody sees your phone before you allow it, even with the right password.
- **Zoom** with two fingers, for small text on large screens.
- **Copied text** from the other side arrives in the phone's clipboard.

## Good to know

- It has been tested on one phone so far, with Android 14. If yours behaves differently, please [open an issue](https://github.com/FantoX/AndroViewer/issues).
- One APK fits all supported phones. There is none for 32-bit phones or Intel processors.
- Whoever sits at the PC goes first. Their mouse and keyboard keep working, and while they move the mouse, UltraViewer ignores clicks from the phone.
- The phone can be reached only while UltraViewer is running in the app. Its notification closes it.
- Screens that Android protects, such as the lock screen or banking apps, stay black for the other person.
- Tools that show the phone on a PC through USB, such as scrcpy, can interrupt the sharing on Android 14 and newer. Close them first.

## Build it

The runtime is built on Ubuntu 22.04 or in Docker, the app on Linux or in Git Bash on Windows. The app needs Android platform 36, build tools 36.0.0, NDK 27.1.12297006 and a JDK.

```sh
bash runtime/build.sh    # Wine, Box64 and the C library from source, about half an hour and 8 GB
bash app/build.sh        # .local/AndroViewer.apk
```

The first build of the app creates a signing key in `.local/signing`. Keep it: Android installs an update only if it is signed with the same key.

| Folder | Content |
|---|---|
| [app](app) | The Android app: screens, touch and keyboard, first setup, sharing |
| [runtime](runtime) | Build script of the Windows runtime, our drivers, and our changes to Wine, Box64 and the C library |
| [docs](docs) | The website, androviewer.shubhapratimbiswas.tech |

### Releases

Every push to `main` builds the APK and publishes it as a new release, see [release.yml](.github/workflows/release.yml). It needs two secrets under *Settings, Secrets and variables, Actions*:

| Secret | Value |
|---|---|
| `SIGNING_KEY` | `base64 -w0 .local/signing/app.jks` |
| `SIGNING_PASSWORD` | the content of `.local/signing/password.txt` |

The last number of the version counts up by itself. The first two are in [AndroidManifest.xml](app/AndroidManifest.xml). A push whose last commit message contains `[skip ci]` makes no release. The first run also builds the runtime, which takes a few hours. Later runs reuse it until something in `runtime` changes.

## Security

[SECURITY.md](SECURITY.md) says what the app can see, what it never does, and how to report a weakness.

## Licence

AndroViewer is free software under the [GNU General Public License 3](LICENSE) or later. The folder [runtime](runtime) is under the [LGPL 2.1](runtime/LICENSE) or later, like the Wine it extends, except for the changes to Box64, which are under its MIT licence. The app lists all parts and their licences under *More*, *About AndroViewer*.

UltraViewer and .NET Framework are not part of this project. The app downloads them from their makers, and their terms apply, see UltraViewer's [Terms of Service](https://www.ultraviewer.net/en/tos.html). UltraViewer and its name belong to its maker, DucFabulous. AndroViewer is not made by or connected with them.

Built by [Shubha Pratim Biswas](https://github.com/FantoX).
