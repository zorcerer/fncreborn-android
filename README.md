> [!IMPORTANT]
> This repository is **no longer maintained** and is being archived because of
> time constraints. For an actively maintained fork with many fixes, use
> [henroids/fisticuffs](https://github.com/henroids/fisticuffs).

<p align="center"><img src="docs/icon.png" width="128" alt="FNC Reborn Android icon"></p>

# FNC Reborn Android

An unofficial Android (ARM64) port of **Fight Night Champion** (Xbox 360,
2011), based on [FNC Reborn by Whompay](https://github.com/whompay/FNCReborn).
The game's PowerPC code is statically recompiled with the
[ReXGlue SDK](https://github.com/rexglue/rexglue-sdk) and runs as a native app
with a Vulkan renderer, not under an emulator.

**This repository contains no game code or data, and the APK contains no game
assets.** You need your own disc: the app installs the game's files from it.

> [!IMPORTANT] 
> A Snapdragon 8 Gen 2 class device (Adreno 740 with a Mesa
> Turnip driver) runs the game at the default settings, 30 fps in the ring.
> Mid-range Adreno 7-series devices currently sit around 15 to 20 fps in fights,
> and Mali GPUs are not optimized yet. Details in
> [Requirements](#requirements).

> FNC Reborn Android is a fan project. It is not affiliated with, endorsed by or
> sponsored by Electronic Arts, EA Sports, Microsoft or Whompay.

For the Windows version, use [FNC Reborn](https://github.com/whompay/FNCReborn).

**[Known issues](#known-issues)** · [Installing](#installing) ·
[Building](#building) · [Playing](#playing) · [Settings](#settings)

## Status

Tested on a Retroid Pocket 6. Gameplay runs fine.

## Known issues

> [!WARNING]
> Read these before reporting a bug.

| Issue | What to do |
|---|---|
| Now and then Android shows "FNC Reborn isn't responding" while the game keeps playing normally. | Tap **Wait**. The game is not affected. |
| Above 30 fps the fight logic runs more often than it was made for, and knockouts happen noticeably more often. | Keep **Frame rate limit** at 30. |
| The sound is occasionally 1.5 to 2 seconds behind the picture. A fix is being tested. | Restart the game if it happens. |
| With **Texture readback: fast**, the fighters and the ring ropes can disappear for a moment. | Use **careful**, the default. |
| Uninstalling the app also removes the installed game files. | Select your disc image again after reinstalling. |
| The Settings screen has no **DISPLAY** tab. | On Android the display settings are in the launcher (see [Settings](#settings)). FNC Reborn is a port of the original game, not a gameplay or roster mod. |

## Requirements

- Your own Fight Night Champion (Xbox 360) disc, dumped to an `.iso` file, and
  its files extracted to a folder (the one with `default.xex` and `databigs`).
  `tools/xiso_extract` can extract them.
- A 64-bit Linux PC with clang, CMake, Ninja, Git, a JDK (17 or newer), curl
  and unzip. About 20 GB of free disk space.
- An ARM64 Android 13 (or newer) device with Vulkan. An Adreno GPU with a
  Mesa Turnip driver is what the port is tested with.
- A GPU from roughly the last few years: **Adreno 6xx or newer, or Mali-G610
  or newer.** The GPU emulation is heavy, and entry-level GPUs such as the
  Mali-G57 MC2 (Helio G99) run the game at only a few frames per second.
- Snapdragon 8 Gen 2 class hardware (Adreno 740 with Turnip) runs the game at
  the default settings, 30 fps in the ring. Mid-range Adreno 7-series devices
  sit around 15 to 20 fps in fights; slower hardware needs lower settings or
  is not playable yet.
- Mali GPUs are not tuned yet: the system driver may not start the game, and
  speed is low. A PanVK driver installed with **Install GPU driver (.zip)**
  usually works. Mali work is in progress, so this is subject to change.

### Checking your disc

The port only works with one version of the game: Fight Night Champion
(USA, Europe), disc version. To check your dump before building:

```sh
sha256sum your-disc.iso
sha1sum default.xex
```

| File | Expected |
|---|---|
| `.iso` (SHA-256) | `75e9d3eaa8440a24bfe1052b6e051f2a29df189ddbe854969c1406e31d2e8242` |
| `default.xex` (SHA-1) | `498796af783f0d598bbda166b6bc8d518edf8428` |
| `default.xex` (size) | 16,887,808 bytes |

The `.iso` hash only matches a dump made the same way (a full disc dump and a
trimmed XISO of the same disc give different hashes). If yours differs, check
`default.xex` instead: that is what the build and the app check.

## Installing

Download `FNCReborn-android.apk` from the
[latest release](https://github.com/zorcerer/fncreborn-android/releases/latest)
and install it, or build it yourself (below). Then follow [Playing](#playing).

## Building

```sh
scripts/setup-linux.sh /path/to/game-folder   # SDK, patches, recompiled game
scripts/install-android-sdk.sh                # Android SDK and NDK, once
scripts/build-android.sh                      # the APK
```

`install-android-sdk.sh` accepts the
[Android SDK licence agreements](https://developer.android.com/studio/terms) on
your behalf; read them first. Everything is downloaded into `build`. Finished
steps are skipped when you run a script again.

The APK ends up in `dist/FNCReborn-android-debug.apk`. Install it with
`adb install dist/FNCReborn-android-debug.apk`.

### Release builds

`scripts/build-android.sh release` builds a release APK. To sign it with your
own key, keep the key outside the repository and point `FNC_SIGNING_PROPERTIES`
at a properties file describing it:

```properties
storeFile=/path/to/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

```sh
FNC_SIGNING_PROPERTIES=~/keys/fncreborn.properties scripts/build-android.sh release
```

Without it the APK is left unsigned (`dist/FNCReborn-android-release.apk`).

## Playing

1. Open FNC Reborn and tap **Allow file access**.
2. Tap **Select disc image (.iso)** and pick the `.iso` of your own disc. The
   app copies the game files (about 5.5 GB) into its private storage, which
   Android reads faster than shared storage. Only the disc version this port
   was made with is accepted.
3. Optional: tap **Install GPU driver (.zip)** to use a Turnip driver package
   (the format other Android emulators use).
4. Tap **Start game**.

A controller works best. Without one, on-screen touch controls appear. The
movement stick and the punch stick appear where your thumbs land in the lower
left and lower right. Lean / Body, Push, Power and Block sit along the top edge
for your index fingers. **Hide** at the top hides them.

Saves, settings and the log (`FNCReborn.log`) are in the `FNCReborn` folder.

Uninstalling the app removes the game files with it; select your disc image
again after reinstalling. Versions up to 0.1.1 put the game files in
`FNCReborn/game`. After updating, select your disc image once more, then delete
that folder to free the space.

### Settings

The launcher sets the most useful ones. All of them are also in
`FNCReborn/FNCReborn.toml`.

| Launcher button | Effect |
|---|---|
| Frame rate limit | 30 (the original, recommended), 40, 50, 60 or 120 fps |
| Rendering resolution | 1280 x 720 or 2560 x 1440 |
| Upscaling | FSR 1, CAS or bilinear |
| Texture readback | Careful (default), fast or full. Fast can make fighters and the ring ropes disappear for a moment; off breaks clothing and skin |
| Touch controls | Auto (shown when no controller is connected, hidden once one is used), on or off |
| Touch vibration | A short vibration on each touch button press, on (default) or off |
| Controls | Remap buttons, or switch to a Nintendo layout (A/B and X/Y swapped) |
| Frame rate counter | Shows the frame rate above the game |
| Performance hints | On (default): asks Android for higher clocks when frames run late |
| Audio buffer | Larger values fix crackling sound and add delay |

Frame rates above 30 can be buggy or not work at all. Keep the limit at 30
unless you want to experiment. The game's fight logic was made for 30 updates
per second; above that it runs more often, and knockouts happen noticeably
more often than they should.

### DLC

DLC fighters come from your own Xbox 360 content packages: the `LIVE` or
`PIRS` files of Fight Night Champion's DLC, copied from your console or its
hard drive (for example with a USB drive or a tool such as Velocity). FNC
Reborn doesn't include or download DLC.

Use **Install DLC package** in the launcher. The package is copied into the
`FNCReborn/dlc` folder and installed when the game next starts; you can also
put packages in that folder yourself. The log says what happened to each
package (`[FNC-DLC]` lines), and packages that could not be installed stay in
the folder with `.not-installed` added to their name.

## How it works

This repository is FNC Reborn with an Android build added. On top of
Whompay's sources it adds:

| Path | Contents |
|---|---|
| `android` | The Android app: launcher, disc installer, settings, controls, GPU driver loading |
| `patches/rexglue-sdk-posix-vulkan.patch` | Runs the SDK on Linux and Android with Vulkan |
| `patches/rexglue-sdk-android.patch` | Android platform support, button remapping and audio settings |
| `patches/rexglue-sdk-vulkan-*.patch` | Faster Vulkan rendering and texture readback |
| `patches/rexglue-sdk-fsr1.patch` | FSR 1 and CAS upscaling |
| `patches/rexglue-sdk-utility-drives.patch` | Mounts the `cache:` and `scratch:` drives the game needs for instant replays |
| `patches/rexglue-sdk-optional-vertex-stores.patch` | Runs on GPUs without `vertexPipelineStoresAndAtomics` (the stock Mali drivers) |
| `patches/rexglue-sdk-frame-generation.patch` | Lets the app add frame generation (lsfg-vk) to the Vulkan presenter |
| `patches/rexglue-sdk-android-idle-waits.patch` | Lets the main and GPU threads sleep while idle instead of spinning |
| `patches/rexglue-sdk-early-submission.patch` | Experimental: hands work to the GPU in smaller parts (launcher: GPU submission) |
| `patches/rexglue-sdk-vulkan-message-limit.patch` | Stops drivers that repeat a message every draw from flooding the log |
| `patches/rexglue-sdk-vulkan-transfer-area.patch` | Profiles transfer and clear bounds against their backing images |
| `patches/rexglue-sdk-android-perf-defaults.patch` | Android defaults: no host occlusion queries, no shader/pipeline storage writes |
| `project/src/fnc_android_jni.cpp` | What the app reads from the game, such as the frame rate |
| `project/src/fnc_perf_log.cpp`, `fnc_profiler_posix.cpp` | Performance log and profiler for Linux and Android |
| `scripts/*.sh` | The Linux and Android build scripts |

The Windows files from FNC Reborn (`installer`, `setup.bat`,
`scripts/setup.ps1`) are kept as they are. See
[docs/HOW_IT_WORKS.md](docs/HOW_IT_WORKS.md) for the game fixes.

## Contributing

Bug reports and fixes are welcome. See [CONTRIBUTING.md](CONTRIBUTING.md).
Include your device, GPU and driver, and attach `FNCReborn/FNCReborn.log`.

## Legal

This repository contains only original source code, configuration files and
patches to the BSD-licensed ReXGlue SDK. Neither the repository nor the release
APKs include any game assets: no disc images or game files. You must provide
the files from your own legally acquired copy of the game. Requests for or
links to game files will be removed.

FNC Reborn Android is a work based on **FNC Reborn by Whompay** and, like it,
is released under the [Apache License 2.0](LICENSE). The [NOTICE](NOTICE) file
lists what this project added and changed; keep it if you share or build on
this project, and credit both **FNC Reborn by Whompay** and **FNC Reborn
Android by zorcerer**. The SDK and the libraries downloaded during the build
are covered by their own licenses; see
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). "Fight Night" and "Fight
Night Champion" are trademarks of their owner and are used here only to name
the game this project works with.

## Credits

- **FNC Reborn by Whompay**: the port this project is based on.
- [ReXGlue SDK](https://github.com/rexglue/rexglue-sdk) by Tom Clay and
  contributors.
- [rexglue-skate3-android](https://github.com/Buku313/rexglue-skate3-android)
  by Buku313, for the SDK's Android platform code.
- [libadrenotools](https://github.com/bylaws/libadrenotools) by Billy Laws, for
  loading custom GPU drivers.
- [Xenia](https://xenia.jp) by Ben Vanik and contributors, which the SDK is
  derived from.
- illusion, for the Fight Night Champion "Unlock FPS" patch in
  [xenia-canary/game-patches](https://github.com/xenia-canary/game-patches).
- EA Canada, for the game.
