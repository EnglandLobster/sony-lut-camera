# LUT Camera: Install and User Guide

[简体中文](USER_GUIDE.md) | **English**

**Tested and working on 24 Sony models**, including the α7 / α7 II series, A5000–A6500, RX100 III–V, RX10 II / III, RX1R II and HX / WX. This guide covers the release **v0.12.4**. After a one-time install over USB, shooting and grading happen entirely inside the camera. [See supported models](../README_EN.md#supported-models)

> **[Download LUT Camera v0.12.4 APK](https://github.com/EnglandLobster/sony-lut-camera/releases/download/v0.12.4/SonyLutCamera-v0.12.4.apk)**
> The [release page](https://github.com/EnglandLobster/sony-lut-camera/releases/tag/v0.12.4) also has the source archive, build info and SHA-256 checksums. Install the `.apk`; `Source code.zip` is source code, not an installer. To build it yourself, see [Build](BUILD.md).

**Overview: get the APK and the installer → set the camera to MTP → connect it to the computer → install the local APK → open LUT Camera on the camera.**

- [What you need and camera settings](#1-what-you-need-and-camera-settings)
- [Installer on Windows](#2-installer-on-windows)
- [Installer on macOS](#3-installer-on-macos)
- [Connect, install and check](#4-connect-the-camera-and-install)
- [First shots](#first-shots) · [Interface language](#interface-language--语言) · [Image Size & Quality](#image-size--quality) · [Importing your own LUTs](#importing-your-own-luts)
- [FAQ](#faq) · [Updating](#updating) · [Exporting a diagnostics report](#exporting-a-report-after-a-problem)

## 1. What you need and camera settings

Have these four things ready:

- A [supported Sony camera](../README_EN.md#supported-models), a well-charged battery and an SD card that reads and writes normally and has free space.
- A Windows PC or a Mac.
- **A Micro-USB cable that carries data.** A charge-only cable means the installer cannot find the camera. For the first install, plug straight into a USB port on the computer.
- The LUT Camera `.apk` file, saved somewhere easy to find, such as your Downloads folder.

Before you plug in the USB cable:

1. Turn the camera on and press `MENU`.
2. Open **Setup** (toolbox icon), find **USB Connection** and choose **MTP**.
3. Go back to the normal camera screen, then connect the computer. If the cable is already in and you cannot use the menu, unplug it, change the setting, then plug it back in.

All 24 models in the README table except the NEX-5R / 5T / 6 (not supported yet) are tested and working; just follow the steps below. Whether a model not on the list can install PMCA apps is shown in the [upstream device list](https://openmemories.readthedocs.io/devices.html).

## 2. Installer on Windows

1. Open the official [Sony-PMCA-RE Releases](https://github.com/ma1co/Sony-PMCA-RE/releases/latest). This is the desktop tool that installs the APK on the camera.
2. Expand **Assets** and pick the Windows GUI file. When this guide was checked the stable release was v0.18: **`pmca-gui-v0.18-win.exe`**. `pmca-console` is the command-line version, which you do not need as a beginner; `Source code` is not the GUI installer either.
3. Double-click the downloaded `.exe` to open the PMCA window. If Windows warns about the source, check that the download came from the official repository above; there is no need to turn off system protection.
4. Continue with [Connect the camera and install](#4-connect-the-camera-and-install).

Upstream notes that a normal MTP install uses the driver built into Windows. This guide **needs no Zadig and no USB driver replacement**; those steps belong to PMCA's service mode.

## 3. Installer on macOS

1. Open the same official [Sony-PMCA-RE Releases](https://github.com/ma1co/Sony-PMCA-RE/releases/latest).
2. Under **Assets** pick **`pmca-gui-v0.18-osx.dmg`** (the stable file name when checked). Open the disk image and find the PMCA GUI app; if it asks you to drag it to Applications, do so, then open the app.
3. If the first launch says the developer cannot be verified, confirm it is the official file, then look in **System Settings → Privacy & Security** for "Open Anyway" and follow the prompt. See [Apple's instructions](https://support.apple.com/en-us/102445). If it says the file is damaged or not supported on your system, stop and note the full message; do not turn off SIP or security checks.
4. Quit apps that may hold the camera's USB connection: Photos, Image Capture and camera transfer tools, and Dropbox, Google Drive or others with photo import turned on.
5. Continue with [Connect the camera and install](#4-connect-the-camera-and-install).

The upstream macOS binaries are tested less than the Windows ones, especially on recent macOS / Apple Silicon, so whether they start depends on your system. If it will not run, install with the Windows GUI instead, or post your macOS version, chip type and the full error to [Issues](https://github.com/EnglandLobster/sony-lut-camera/issues). The Sony Camera Driver mentioned upstream is for **mass storage** communication; this guide uses **MTP** and does not need that driver.

## 4. Connect the camera and install

The buttons in PMCA are the same on Windows and macOS:

| Step | Where | What you should see |
| --- | --- | --- |
| 1 | Camera on, in MTP mode, connected with a data cable | The camera shows its USB connection screen |
| 2 | PMCA **Camera info** tab → **Get camera info** | Camera information is printed; if no device is found, see the connection problems below |
| 3 | Switch to the **Install app** tab | The install options appear |
| 4 | Select **Select an apk** | Uses the APK file on your computer, not the online app list |
| 5 | Click **Open apk...** | Choose the LUT Camera `.apk` in Downloads (or wherever you saved it); its path appears in the box |
| 6 | Click **Install selected app** | The log shows it switching install mode, transferring and installing |
| 7 | Wait for the task to finish | Make sure there is no error, then unplug the USB cable |

**LUT Camera does not need to appear in PMCA's online app list.** Even if the list is empty, use `Select an apk → Open apk...` to choose the local APK you downloaded.

Keep the camera on during the install and do not touch it or unplug the cable. When the log shows it switching install mode and waiting to reconnect, wait for the task to finish; if it finally times out, see the [FAQ](#faq).

After installing:

1. Unplug the USB cable.
2. On the camera open `MENU → Application → Application List → LUT Camera`.
3. The first launch adds the preinstalled LUTs to the SD card; wait for the LUT list to appear.
4. If you see names such as **Fuji C200**, a reference photo on the right, and Up / Down moves through the list, the install and first launch are done.

![The LUT library home screen of LUT Camera in English](images/lut-library-en.png)

*Screenshot of the English interface on a 640×480 emulator with the 10 preinstalled LUTs; the aspect ratio on the camera depends on its screen.*

A normal install and normal use need no ADB, Telnet, "Dev Connect" or Wi-Fi, and OpenMemories: Tweak does not have to be installed first. PMCA's **Tweaks / updater mode / service mode** are not part of this install.

<details>
<summary>Prefer the command line? Install with pmca-console</summary>

Download the console file for your platform from the official PMCA Releases, put the tool and the APK in the same folder and open a terminal there. The APK name below is an example; use the name of your file.

Windows PowerShell:

```powershell
.\pmca-console-v0.18-win.exe install -f ".\SonyLutCamera-v0.12.4.apk"
```

macOS Terminal:

```sh
chmod +x ./pmca-console-v0.18-osx
./pmca-console-v0.18-osx install -f "./SonyLutCamera-v0.12.4.apk"
```

If you use PMCA's Python source, first install Python 3 and the dependencies in `requirements.txt` as its README describes, then run `python3 pmca-console.py install -f "full path to the APK"`. This is not needed for the GUI install.

</details>

## First shots

The first launch adds the 10 preinstalled LUTs and selects Fuji C200; this can take a few seconds. Later launches reuse them. Updates remove the two old mathematical sample LUTs and keep everything else you imported and your current selection. The home screen has three columns: groups on the left, the LUT list in the middle, and the highlighted LUT's reference photo and name on the right. Up / Down or a dial chooses a LUT and the reference photo follows; the center button starts shooting. The app opens on the LUT you are using, so you can press the center button right away.

When shooting starts, the app sets single shooting and JPEG. By default it uses the body's native aspect ratio, size L and the highest JPEG quality. If anything was changed, the screen says what; your settings come back when you leave. If it reports an HDR conflict, leave the app, turn off Auto HDR / HDR Painting in the camera menu and try again.

**Base Look (needed for accurate LUT color):** the photo is not graded from an already compressed JPEG. After the shutter, the camera's hardware develops the RAW into an uncompressed image, the app runs the full LUT over every pixel at the final size, and the JPEG is compressed only once. But the camera develops according to its own **Creative Style** (Black & White, Sepia, Vivid and so on, plus contrast / saturation / sharpness) and **Picture Effect**: set it to Black & White and the LUT gets a black-and-white image. So by default (MENU → App Settings → **Base Look: Standard**) the app temporarily switches to the Standard style with all adjustments at zero and Picture Effect off while shooting, and restores your settings when you leave; live view tells you when it changed something, for example "Creative Style Black & White → Standard". DRO is not changed (it affects brightness, not color style). To keep the camera's style under the LUT, set Base Look to **Camera**; you get one reminder when the style is not Standard. If the app is killed or the battery is pulled, it recognizes this the next time and restores your original style. The A6300, A6500, A7 II, A7R II, A7S / A7S II, RX100 III–V and RX10 II / III have **Picture Profile (PP)**, which the app can neither read nor change: turn PP off in the camera menu before shooting (you get one hint on the first entry).

Live view shows the camera's own colors. Compare looks on the reference photos on the right of the LUT library before shooting; after shooting, review and the gallery show the photo with the full LUT.

Half-press to focus, then press fully to shoot. The camera focuses directly on a half-press, so the live view colors stay the same. When saving is done the LUT photo is shown; half-press to return to live view. Version 0.11.0 and earlier always saved two JPEGs (original and LUT photo); **from 0.11.1** only the LUT photo is saved by default (24 MP JPEG on the A6300). In the LUT library press MENU → **Save Mode** and use the center button to switch between three modes: **LUT only**; **+Original**, which also saves an ungraded JPEG with every press; and **+RAW**, which also saves the camera RAW with the same file number (for example DSC00512.ARW and DSC00512.JPG), just like the camera's own RAW+JPEG. The RAW has no LUT colors, is not shown in the app's gallery, and is opened with software on a computer. LUT only is the fastest: about 0.7–1 s per photo faster on the A6300, and more on bodies without a save-complete notice (A7, A6000 and others); +RAW is close to LUT only on the A6300. The live view info bar shows the current JPEG quality. The top setting depends on the camera: bodies with EXTRA FINE use EXTRA FINE, while some A6000s use FINE.

**From 0.11.1**, bodies with a save-complete notice (such as the A6300 and A6500) can shoot again as soon as the LUT photo is out in LUT only and +RAW; the card write finishes in the background and **Writing** shows at the top right. If you press PLAY or MENU while it is writing, the gallery or the LUT library opens once the write is done; keep the camera on meanwhile. Bodies without that notice (A7, A6000 and others) still waited for each write in 0.11.1; **from 0.12.0** they can also shoot again once the LUT photo is out, and a photo the app cannot recognize 4 s after saving is handed to the camera: it does not appear in the app's gallery, but it is in the camera's own playback. Bodies with the notice do the same when it has not come after 10 s. +Original still waits for each photo, and also hands over the original or the LUT photo when it cannot recognize it in time.

### Interface language / 语言

The app starts in Simplified Chinese. In the LUT library press **MENU**: the first row is **语言 / Language**. Press the center button to switch between 中文 and English; the current screen updates at once and the choice is remembered.

### Image Size & Quality

From 0.12.3, in the LUT library press **MENU → App Settings → Image Size & Quality**. Select **Aspect Ratio**, **Image Size** or **JPEG Quality**, press the center button to open the choices, and press it again to confirm. MENU goes back. The menu shows only what the body supports. L / M / S are the body's own pixel sizes; your choice is remembered and the live view bar shows the actual size.

Bodies with a platform version below 2.10 (such as the A6000, A7, A7R, A7S, A5000, A5100, RX100 III and HX60 / HX400) offer only the native aspect ratio and L, to avoid a firmware save problem when scaling or cropping. An earlier M / S or crop setting goes back to native L automatically; JPEG quality can still be chosen. Bodies on platform version 2.10 or later keep L / M / S, 3:2 / 16:9 / 4:3 / 1:1 and single-slot saving with +Original.

### Exposure, ISO, white balance and focus

- **Mode**: follows the body's mode dial (P / A / S / M). At AUTO, SCN, MR and similar positions the app shoots in P and says so on screen. On bodies without a mode dial, press Down for the settings and change **Exp. Mode** with Left / Right.
- **Dials**: on the A6300 / A6000 both dials set exposure compensation in P; in A the top dial sets the aperture and the control wheel exposure compensation; in S the top dial sets the shutter speed and the control wheel exposure compensation; in M the top dial sets the aperture and the control wheel the shutter speed. In M with a fixed ISO, brightness is set by aperture, shutter and ISO.
- **Exposure compensation**: in P / A / S and in M with ISO AUTO, Down or Fn selects **Exp. Comp.**, the first row of **Shooting Settings**. Left / Right change it in 1/3 EV steps and the center button resets it. Buttons and dials update the readout at once, and the value is written to the camera about 0.25 s after you stop. When a physical exposure compensation dial is away from 0, the row shows **Camera dial**.
- **Bodies with a built-in zoom lens** (RX100, RX10, HX and others): the lens control ring does whatever the camera menu assigns to it (zoom, for example); the app adds no aperture or shutter function to it. The rear dial sets aperture / shutter by mode; when only one dial is detected, the center button swaps between aperture and exposure compensation (aperture and shutter in M). With a zoom lever you can zoom directly in live view. The RX100 V lens is f/1.8–2.8, so the aperture number changes as you zoom to the long end; that is the lens, not the app.
- **α / NEX bodies with a power zoom lens** (such as the 16-50 PZ): the lens lever and ring stay with the camera; on bodies with their own zoom lever, such as the A5000 and A5100, the app uses the lever the body reports.
- **Focal length while zooming**: with a power zoom (a built-in zoom lens, or a PZ lens on α / NEX), a vertical bar and the 35 mm equivalent focal length show on the right of live view while zooming and disappear about 1.5 s after you stop. They are hidden while a settings list, the white balance shift grid or the shooting-start hints are open, and on the clean DISP screen. The conversion goes by sensor size, not by model:

  | Family | Conversion | Example |
  | --- | --- | --- |
  | α7 full frame, RX1R II | 1.0×, the lens focal length | FE PZ 28-135 shows 28–135mm; an APS-C lens on a full-frame body still shows the lens focal length |
  | APS-C α (A5000–A6500), NEX | 1.5× | 16-50 PZ shows 24–75mm |
  | RX100, RX10 (1.0-inch) | 2.727× | RX100 V shows 24–70mm |
  | HX, WX (1/2.3-inch) | Wide end of the lens taken as 24mm equivalent | HX400V shows 24–1200mm |

  Manual zoom and prime lenses show nothing.
- **ISO**: Right opens the list; Up / Down or a dial chooses, and live view previews each value as you move. The center button keeps it, MENU cancels and restores the previous value. In P / A / S the camera compensates, so brightness hardly changes but the shutter or aperture reading does; in M you see the brightness change directly.
- **White balance**: Left opens the list; it works like ISO.
- **White balance shift (A-B / G-M)**: in the white balance list press Right to open the shift grid for the highlighted preset. Left / Right move toward B (blue) / A (amber), Up / Down toward G (green) / M (magenta), the same directions as the camera's own fine-tuning; both dials work too. Live view and the photo follow the shift. The center button confirms, MENU drops this change and returns to the list. In the list, Left resets the highlighted preset's shift. While a shift is set, a reminder such as "A2 G1" shows above the white balance reading at the lower right. Shifts are remembered per preset, and the camera gets its own shift back when you leave. The option is hidden on cameras that do not support it.
- **Color temperature**: in the white balance list select **Color Temp.** and press Right, then adjust in 100 K steps with Up / Down or a dial (typically 2500 K–9900 K). Press Right again for the A-B / G-M fine-tune; the current value, such as `5500K A1 G1`, shows at the top right of live view.
- **Metering and ISO AUTO**: Down opens **Shooting Settings**; when the camera supports them these rows appear (names match the camera menu):
  - **Metering**: Multi, Center, Spot; bodies such as the RX100 V and A6500 may also offer Entire Avg. and Highlight. Whatever the camera lists is shown.
  - **Auto ISO Min** / **Auto ISO Max**: the range the camera chooses from with ISO AUTO (in the camera menu: ISO AUTO Minimum / Maximum). Raising the minimum above the maximum raises the maximum too, and the other way round.
  - **Min Shutter**: how slow the shutter may get under ISO AUTO before the ISO goes up (in the camera menu: ISO AUTO Min. SS). Choose Faster, Fast, Standard, Slow, Slower or a fixed speed such as 1/125. Normally only used in P and A with ISO AUTO.
  - The center button opens the list, Left / Right change it directly; the screen updates at once and the camera gets the value about 0.25 s after you stop. If the camera refuses a value, the app says so and shows the actual one.
  - These settings are remembered, and the camera gets its own metering and ISO AUTO settings back when you leave. On the A7, A7 II, A6000, A5100, NEX and similar bodies the firmware has metering only, so the ISO AUTO range and Min Shutter rows do not appear.
- **Focus and grid lines**, also in **Shooting Settings**:
  - **Focus Mode**: choose among the modes your camera supports: `AF-S` / `AF-A` / `AF-C` / `DMF` / `MF`. Until you pick one here, the app follows the camera; a picked mode is used again next time, and the camera's own mode comes back when you leave. If your camera has a focus mode dial, turn the dial instead; the row is not shown. Cameras without a focus ring (such as the HX60) do not offer `DMF` / `MF`.
  - **Focus Magnifier**: turn the focus ring in `MF`, or in `DMF` hold the half-press after focusing and turn the ring, and the view magnifies. Use the arrows to move, the center button for the next magnification or to exit; MENU, releasing the half-press or a pause also exits, and a full press shoots directly. Whether the ring magnifies, and for how long, follows MF Assist and Focus Magnif. Time in the camera menu.
  - A fully manual lens cannot tell the camera that its ring is turning, so it does not magnify by itself: set Focus Mode to `MF`, then choose Focus Magnifier in ↓ Settings.
  - **Focus peaking colors** are added by the camera; turn on Peaking Level and Peaking Color in the camera's own menu. `MF` hides Focus Area, Move Focus Point, and Face Priority.
  - **Move Focus Point**: press the center button to enter. On bodies with several dials, in Flex Spot you can also press the center button directly in live view. Move with the arrows or a dial; the center button saves, a half-press saves and focuses, MENU cancels.
  - **Focus Area**: the center button opens the list; choose Wide, Center, Flex Spot and so on with Up / Down, and confirm with the center button. Confirming Flex Spot goes straight to moving the focus point. The options depend on the current lens and body.
  - **Face Priority**: the center button opens the list to turn it on or off.
  - **Grid Line**: Off, Rule of 3rds, 3rds + Diag., Square Grid (6×4 squares) or Center Cross; off by default. Grid lines are drawn on live view only, never in the photo, and also show on the clean DISP screen.
  - **Histogram**: on or off, on by default.
  - Every row can also be changed with Left / Right without opening the list.
- **Histogram**: a luminance histogram shows at the lower left of live view (above the hint text), dark on the left and bright on the right. A light red bar on the left or right edge means many pixels are crushed black or clipped. It also shows while the ISO / white balance lists are open, so you can watch it as you choose. In live view it comes from the camera's own analysis of its native signal, before the LUT, so it does not match the LUT photo exactly; it is hidden while shooting. Review and the gallery show a histogram of the image on screen: the LUT photo, or the original after you switch with the center button. It hides with the clean DISP screen, or when Up hides the info in review. On cameras without a live view histogram only the review histogram appears.
- **Focus confirmation**: Center and Flex Spot show a white frame while idle that turns green when focus locks on a half-press. Wide and Zone (where the body offers it) show the camera's green frames when focus locks. Wide shows white corner marks when face detection is off, hidden when it is on. With phase-detect AF through an LA-EA adapter the list is Wide / Center / Local. A green dot lights at the lower left when focus locks, and **Focus failed** shows when the camera reports a miss. The clean DISP screen keeps the focus frame.
- **Remembered settings**: mode, ISO, white balance (with each preset's shift), exposure compensation, aperture / shutter per mode, metering and ISO AUTO settings, focus settings, grid lines and the histogram switch are remembered for next time. When you leave, the camera gets your own settings back (including the Creative Style and Picture Effect temporarily changed by Base Look: Standard), and the mode follows the dial's current position. When the aperture is set by a ring on the lens (such as the RX1R II), the ring wins and the app neither changes nor restores it (from 0.11.1); once the app detects this it shows **Aperture set on the lens**, the dial sets the shutter speed in M and exposure compensation in A. ISO, white balance, aperture and shutter changed in Sony's own camera after you left are used next time, not overwritten by the app's remembered values.

DISP changes the information display.

## Importing your own LUTs

1. Open [lutcamera.com/rename](https://lutcamera.com/en/rename/), add your `.cube` files and download them renamed (it works on a phone and nothing is uploaded). Or rename by hand: up to 8 **uppercase** letters or digits, then **`.CUB`**, for example `FUJI3513.CUB`, without changing the contents. Then copy the files directly into `LUTS/` at the root of the SD card (`LUT/` works too; keep the folder name uppercase), not into a subfolder.
2. Back in the app's LUT library press MENU → **App Settings** → **Import LUTs** → **Scan LUTS folder**, then import all or a single file.
3. After importing, select the LUT and shoot. Duplicate contents are recognized, and the source files are not overwritten.

When you **Import all** again, files imported before whose name, size and modification time have not changed show **Already in library** at once without being read again, so adding one new file to `LUTS/` stays fast. If a file's contents changed but its name, size and time happen to be the same, select that file on its own in the scan list and import it.

When renaming is needed: on cards of 64 GB and up (exFAT) the camera cannot open long names, the `.cube` extension or lowercase names; the scan page lists such files and tells you how to fix them. Cards of 32 GB and below (FAT32) usually need no renaming, and the scan page shows a short form such as `CV-FUJ~1.CUB`. For the reasons, see [the notes on card file names](SD_FILE_NAMES.md) (Chinese). Renaming does not reduce or compress the LUT.

### The name shown in the library

The scan list shows the file names on the SD card. After importing, the name in the LUT library is chosen in this order:

1. The file starts with `TITLE "name"` and it is a real name → the TITLE is shown, free of the 8.3 limit.
2. The TITLE is only default text written by the exporting software → the file name (without `.CUB`) is shown. Common ones are DaVinci Resolve's `Generated by Resolve`, and `Generated by …`, `Created with …`, `Exported from …`, `Untitled`, `3D LUT` and so on.
3. The file has no TITLE → the file name (without `.CUB`) is shown.

| Original file | File name on the camera | TITLE in the file | Shown in the library |
|---|---|---|---|
| `CV-Fuji-3513-V1.cube` | `FUJI3513.CUB` | `Generated by Resolve` | FUJI3513 |
| `CV-Fuji-3514.cube` | `FUJI3514.CUB` | `Generated by Koji Cubev.taobao.com` | FUJI3514 |
| `warm_chrome.cube` | `WCHROME.CUB` | `warm_chrome` | warm_chrome |
| `my-look.cube` | `MYLOOK.CUB` | none | MYLOOK |

So LUTs exported from DaVinci Resolve and similar software show the 8-character file name you chose. Pick recognizable names such as `FUJI3513` or `PORTRA4` rather than `LUT1`, `LUT2`. The letter case shown is the case the camera reads; all uppercase is recommended.

**Duplicate names:** when two LUTs with different contents end up with the same name, the one imported later gets its file name appended, for example `Fuji · FUJIB`; if that still clashes, a 6-character content ID is added too. A file with identical contents is imported only once.

**Your own display name:** for a longer name, open the CUBE file in a text editor on your computer and change only the TITLE line, for example:

```
TITLE "Fuji 3513 Film"
```

- Put it at the start of the file (within the first 64 lines), beginning with uppercase `TITLE` and the name in straight double quotes; if the file has no TITLE, add this as the first line.
- Up to 80 characters are shown. Save as **UTF-8** (non-ASCII characters saved as ANSI by Windows Notepad turn into garbage).
- Do not change any other line; the colors are not affected. Rename the file as described above.
- For the app the edited file is new content: importing it adds a new entry and the old one stays in the library; remove it as described in [Deleting a LUT](#deleting-a-lut).

**Names after importing:** the name is fixed at import time; renaming the file on the SD card later does not change it. To change the name, edit the TITLE and import again. Photo records keep the LUT name used when the photo was taken, so later imports do not affect review. Built-in LUT names are fixed.

**Fixing names from older versions:** older versions used the exporter's default text as the name, so several LUTs could all show "Generated by Resolve". Put the original, unmodified file back in `LUTS/` and import it again: the name changes to the file name without creating a duplicate, and your selection and live view settings are kept. Only entries showing that kind of default text are corrected.

Standalone CUBE files from 2³ to 65³ and up to 64 MiB are supported. Choose creative LUTs made for normal, already developed photos; Log conversion LUTs need a matching input and are not regular photo filters just because the extension is the same.

## Groups and favorites

The left column of the LUT library holds the groups: All, Recent, ★ Favorites, Film, Cameras and Custom; the number on the right is how many LUTs each holds. Empty groups are hidden, so a new install shows only All / Film / Cameras.

- Left enters the group column (the current group gets an amber frame); Up / Down or a dial changes group, and the list and reference photo switch to it at once.
- Right or the center button returns to the LUT list; choose a LUT with Up / Down and press the center button to shoot.
- In the LUT list, Right opens this LUT's options (right column): Favorite / Unfavorite, and delete for LUTs you imported. Up / Down choose, the center button runs it, Left or MENU goes back to the list.
- MENU holds the app settings: Language / 语言, Text Size, Import LUTs, Gallery, Save Mode, Image Size & Quality, Base Look, Fast grading, Quick capture, Animations, Export Diagnostics, How to Use, Exit App. PLAY also opens the gallery directly.
- **Fast grading**: **Off** by default, using exact bit-identical per-pixel lossless grading. In MENU → **App Settings** → **Fast grading**, pressing the center button switches it **On** to use a smaller color table: the LUT is applied faster with a slight loss of color detail. Neutral grays keep a neutral color, but their brightness can be off by a few levels, and a faint dot pattern may be seen in flat areas when zoomed in. LUTs that do not suit this method use lossless grading automatically. The choice is remembered and can be switched back to **Off** at any time.
- **Quick capture**: **Off** by default (standard developing animation and post-shot review). Switching it **On** in MENU → **App Settings** → **Quick capture** (for single-JPEG or +RAW save modes) skips developing animation, review sampling, and full-screen review to stay on the live viewfinder with a top-right status dot: **red** = capturing/grading, **yellow** = saving/rearming, **green** = live view is back, ready for the next shot (with the camera's Auto Review on, a half press ends the review early). Press PLAY any time to inspect saved photos in the gallery; the choice is remembered and can be switched back to **Off** at any time.
- **Text Size**: if the small print is hard to read, press the center button on MENU → Settings → Text Size to change it to Large. The library, settings, viewfinder, shooting settings and messages all get larger, with fewer rows per screen. The choice is remembered; press again for Standard.
- **Lists run round**: ↑ on the first row goes to the last one, and ↓ on the last row returns to the first. Holding a key or turning a dial stops at the ends.
- **Animations**: moving the selection, opening LUT options and changing pages use a short slide and fade (about 0.15 s), as do the ISO, white balance and shooting settings lists, the white balance shift grid and the Original / LUT photo switch in review. Animations never slow the buttons: repeated presses and the center button to start shooting do not wait for them, and a half or full shutter press ends them at once. If they feel slow or you do not like them, MENU → **App Settings** → **Animations** → center button switches them **Off** and every screen changes instantly; the choice is remembered for live view and the gallery too. When the camera cannot keep up, live view turns animations off for that session without changing the setting.
- On touch-screen bodies (A5100, NEX-5R / 5T): tap a group to switch, tap again to return to the list; tap a LUT once to select it and again to start shooting; tap the photo or info card on the right to open the LUT's options.

- **Film**: built-in Fuji, Kodak and Ilford film-style LUTs. **Cameras**: built-in Ricoh GR body-color LUTs. **Custom**: LUTs you imported.
- **Recent**: LUTs you last shot with, newest first, up to 12.
- **Favorites**: select a LUT in the list and press Right; the first row is **Favorite**. Press the center button and a ★ appears before the name and the ★ Favorites group appears on the left. Press it again (the row now says **Unfavorite**) to remove it. On most bodies DISP is the Up button, so there is no separate shortcut for favorites.
- The app always opens on All, on the LUT you are using. When a group becomes empty after deleting or unfavoriting, it goes back to All. After importing or coming back from shooting, it also goes back to All if the current group does not contain that LUT.
- Favorites and Recent are stored in `SONYLUT/LIBRARY/FAVS.DAT` and `RECENT.DAT`. A damaged file only clears these two lists; the LUTs themselves are not affected.

## Deleting a LUT

In the LUT library select the LUT with Up / Down, press Right to open its options, choose **Delete this LUT** and confirm. Built-in LUTs do not have this row. **Cancel** is selected by default, so pressing the center button by mistake does not delete anything.

- Only LUTs you imported can be deleted; the 10 built-in LUTs come back on every launch.
- Deleting the LUT you are using switches back to Fuji C200.
- Photos you already took are not affected. The source file in `LUTS/` on the SD card is not deleted and can be imported again; delete it on your computer if you no longer want it.
- Do not delete folders inside `SONYLUT/LIBRARY/` on your computer; delete LUTs inside the app.

The app library is in `SONYLUT/LIBRARY/`, the photo pairing index in `SONYLUT/PHOTOS/`, and the actual photos in `DCIM/`. To copy photos just read the SD card. Do not edit `TABLE.BIN` in the library by hand.

## Review and leaving the app

- PLAY: the app's gallery. **From 0.11.1**, pressing PLAY while shooting opens the gallery over live view without closing the camera, starting with the photo you just took. The first time after updating from an old version it builds an index, which can take 10+ s with many photos; after that about 1 s.
- Left / Right: older / newer photo.
- Center button: compare original and LUT photo (only for photos saved with an original).
- Zoom works in two ways depending on the buttons the body has, without changing what any of the buttons above do:
  - **Bodies with a zoom lever** (RX100, RX10, HX, WX; on the A5000 and A5100 the body lever as reported by firmware): the lever zooms in or out, 20% per step, and continuously when held for more than about half a second.
  - **Bodies without a zoom lever but with an AEL or AF/MF button** (all α7, A6000, **A6300**, A6500, NEX-6, RX1R II; the button with the magnifier icon in Sony's playback): each press steps through 200%, 300%, 400%, and the next press returns to 100%. If nothing happens on your body, please export a report and tell us.
  - **Bodies with neither** (NEX-5R, NEX-5T): no zoom in the gallery; everything else works.

  100% fits the whole photo on the screen; the maximum is 400%. When zoomed, the arrows move the view (↑ up, ↓ down, ← left, → right) and stop at the edges; the center button returns to 100%, and only then does the center button switch between original and LUT photo. While zoomed, only the zoom level at the lower left and "● Reset" at the lower right remain ("Press again to zoom  ● Reset" when zooming with AEL/AF-MF), and arrows at the edges show where more of the photo is. Changing photos returns to 100%. The first zoom switches to the large preview embedded in the photo (about 1616×1080), taking about 0.2–0.4 s without the framing jumping; this magnifies the screen preview, not the 1:1 original, so it cannot show fine focus on a 24 MP photo. When memory is tight it stays on the normal (slightly soft) preview; shooting is not affected.
- Down: delete this photo. **Cancel** is selected by default; choose **Delete** with Up / Down and press the center button. The LUT photo, the RAW with the same number and the matching original are deleted together and cannot be recovered. Deleting goes through the camera's own photo index, just like deleting in Sony's playback. **From 0.11.1**, deleting in the gallery opened from live view first closes the live view in the background (the screen shows "Closing the camera, please wait"), then deletes; you stay in the gallery, and a half-press back to shooting reopens live view, which takes a few seconds.
- Photos deleted in Sony's playback or on a computer drop out of the list the next time the gallery opens.
- Half-press: back to shooting (full press possible after about 0.6 s). PLAY in the gallery also returns to live view.
- MENU: in the gallery, back to the LUT library; in the LUT library, opens **App Settings**, where **Exit App** returns to Sony's own shooting screen.
- Delete button (trash can): in live view or the LUT library, one press leaves the app and returns to Sony's own shooting screen, the same as Exit App; while shooting or writing to the card it waits for the write first, so keep the camera on. It does nothing while the gallery is open over live view (delete photos with Down there); half-press back to live view first.

If an error appears, note the text on screen, the app version, camera model, firmware and what you did. Wait for the card-write indicator to finish before leaving; never remove the card while saving. If you cannot leave the app, connect USB so that Sony's USB mode takes over, then disconnect normally.

When [reporting a problem](https://github.com/EnglandLobster/sony-lut-camera/issues), do not attach Wi-Fi passwords, LUTs you have no permission to share, or private photos; text and a redacted log are a good start.

## What's new

**v0.12.4**

- **Ready for the next shot sooner**: LUT grading is faster, and there is no more waiting for the camera's Auto Review to finish once the photo is saved. Your camera menu setting is not changed. Measured on an A7R II (42 MP), the time from pressing the shutter to live view coming back went from about 7.9 s to 6.5 s on average. The default image quality is unchanged.
- **Fast grading and Quick capture** (optional, Off by default): turn them on in MENU → App Settings. Fast grading applies the LUT faster with a slight loss of color detail. Quick capture skips the developing animation and the review after the shot; when the dot in the top right corner turns green, you can take the next shot. With both on, live view came back after about 4.4 s on average on an A7R II.
- **Focus mode and focus magnifier**: press ↓ and switch between AF-S / AF-A / AF-C / DMF / MF in Shooting Settings (the modes your camera supports). Turn the focus ring while focusing manually and the view magnifies. With a fully manual lens, choose Focus Magnifier in the same list.
- **+RAW with an XMP**: open the RAW in Lightroom or Camera Raw and the same LUT is applied, with an adjustable amount. The color is close to the in-camera photo, not identical.
- **Text Size**: if the menus are hard to read, set MENU → App Settings → Text Size to Large. The menus and the LUT list also run round from the last item to the first.
- **No longer stuck on "Still checking the last photo"**: when the camera never says the save is complete, the app stops waiting after about 10 seconds; check the last photo in the camera's playback. If the camera itself is stuck, you still need to turn it off and on.
- **Settings are harder to lose**: app settings are also kept on the memory card and come back if the camera returns to old settings after a restart. The copy starts after you change a setting once in this version.
- **LUT import**: the input range written in `.cube` files exported from DaVinci Resolve is supported. When the camera cannot open a file name, the app lists the file and shows how to rename it; [lutcamera.com/rename](https://lutcamera.com/en/rename/) can do it for you.
- **Clearer messages**: storage errors tell you whether the camera body is full, the memory card is full or the card is write-protected, and the current step is shown while shooting mode opens.
- **English**: new users choose Chinese or English on the first start, and there is an English install and user guide.
- Installs over v0.12.3 and every v0.12.4 beta, keeping your settings, LUTs and photos.

About the speed numbers: A7R II, +RAW, three shots each, from pressing the shutter to live view coming back. The new numbers come from a development build, and the LUT and ISO were not exactly the same in the two sessions, so take them as a guide. Speed varies by model.

**v0.12.4-beta.4** (pre-release)

- **Stuck on "Still checking the last photo" after a shot**: when the camera never says the save is complete, the app now stops waiting after about 10 seconds and you can keep shooting. If this happens, check the last photo in the camera's playback. If the camera itself is stuck, you still need to turn it off and on.
- **Text Size**: if the menus are hard to read, set MENU → App Settings → Text Size to Large. The LUT library, settings and shooting screens all get larger. The default is Standard.
- **Lists run round**: in the menus and the LUT list, ↑ on the first item goes to the last one and ↓ on the last item returns to the first. Holding the key stops at the end.
- Installs over v0.12.3 and v0.12.4-beta.3, keeping your LUTs and photos.

**v0.12.4-beta.3** (pre-release)

- **Ready for the next shot sooner**: live view returns once the photo is handed to the camera, without waiting for the camera's Auto Review to finish. Your camera menu setting is not changed. Measured on an A7R II from pressing the shutter to being ready again: about 5.3 s down to 4.4 s with Quick capture and Fast grading on, and about 6.6 s down to 6.1 s in the standard mode. The two sessions were not shot under exactly the same conditions, so take this as a guide.
- **Focus mode and focus magnifier**: switch between AF-S / AF-A / AF-C / DMF / MF in ↓ Settings (the modes your camera supports). Turn the focus ring in MF, or during a half-press in DMF, and the view magnifies. With a fully manual lens, choose Focus Magnifier in the same list.
- **Better quality in Fast grading**: the fine dot pattern in flat areas is fainter. LUTs that do not suit this method use lossless grading automatically.
- **Settings are harder to lose**: Save Mode, Image Size & Quality and other app settings are also kept on the memory card. Some cameras go back to old settings after a restart; the app now restores yours when it opens. The copy starts after you change a setting once in this version.
- **Know why a LUT does not import**: when the camera cannot open a file name, the scan page lists the file and shows how to rename it. [lutcamera.com/rename](https://lutcamera.com/en/rename/) can do it for you.
- **Clearer storage messages**: the app tells you whether the camera body is full, the memory card is full or the card is write-protected, and says so when it cannot tell, instead of always blaming the card.
- Photos at the default quality are unchanged. Installs over v0.12.3 and v0.12.4-beta.2, keeping your LUTs and photos.

**v0.12.4-beta.2** (pre-release)

- **Ready for the next shot sooner**: LUT grading is faster and the default image quality is unchanged. Measured on an A7R II (42 MP), the time from pressing the shutter to being able to take the next shot went from 7.1 s to 5.8 s on average. Speed varies by model.
- **Fast grading** (optional, Off by default): faster LUT grading with a slight loss of color detail. Turn it on in MENU → App Settings.
- **Quick capture** (optional, Off by default): skips the developing animation and the review after the shot; when the dot in the top right corner turns green, you can take the next shot. With Fast grading also on, live view came back about 5.3 s after pressing the shutter on average on an A7R II.
- **LUT import**: the input range written in `.cube` files exported from DaVinci Resolve (`LUT_3D_INPUT_RANGE`) is supported.
- **More accurate ready prompt**: if the camera is not back to live view after a half press, "Live view is coming back…" is shown until it is; the Quick capture dot also turns green only when live view is back. With +Original, Quick capture has no effect: the animation and review stay.
- Installs over v0.12.3 and v0.12.4-beta.1, keeping your LUTs and photos.

**v0.12.4-beta.1** (pre-release)

- **+RAW with an XMP for Lightroom**: each RAW gets a `.XMP` with the same file number, so Lightroom Classic and Photoshop (Camera Raw) can apply the LUT to it, with an adjustable amount. The color is close to the in-camera photo but not identical: in the camera the LUT runs on Sony's developed image, on the computer on Adobe's. The same LUTs are in `SONYLUT/LOOKS/PROFILES/` for importing into Lightroom by hand, for example for a RAW whose file name the camera did not report in time. Deleting a photo in the app's gallery deletes its XMP; deleting it in Sony's playback leaves the XMP on the card.
- **Start-up steps**: the screen before live view shows the current step and its number.
- **Language question**: a new user is asked once for 简体中文 or English. After an update, a card swap or formatting, the app does not ask again.
- English install guide and built-in LUT list.
- Installs over v0.12.3, keeping your LUTs and photos.

**v0.12.3**

- **Chinese and English**: the interface switches between Chinese (default) and English at once (first MENU row, 语言 / Language), and there is a README in each language. LUT names and file names are not translated.
- **Native-color live view and reworked focus**: live view shows the camera's own colors, without color differences or a color change on half-press, and half-press focus starts about 0.5 s sooner. Focus frames, moving the Flex Spot and flipped-screen mirroring follow Sony's own behavior.
- **Image Size & Quality, and faster throughout**: aspect ratio, L / M / S size and JPEG quality as the body supports them (from PF 2.10, hardware scaling before grading makes it faster; older platforms stay on native L for stability). LUT import, reference photos, the gallery, returning to the LUT library and logging while shooting are faster.
- **Closer to the body's own controls**: custom white balance color temperature (Kelvin and shift), physical EV dials, `Fn` for quick settings, and a P / A / S / M menu on bodies without a mode dial. Settings changed in Sony's camera win over remembered ones, and the dials adapt to lenses with an aperture ring.
- **Fixes**: "Could not start shooting" with Multi Frame NR on (turned off while shooting, restored when you leave), recognition of older `FORMAT.INI` files, and single-slot saving with +Original.
- Installs over v0.12.2 and every v0.12.3 beta, keeping your LUTs and photos.

**v0.12.3-beta.11** Fixes "Could not start shooting" when the camera has Multi Frame NR on: the app turns Multi Frame NR off while shooting and restores it when you leave.

**v0.12.3-beta.10** Lighter logging while shooting, so slow memory cards add less wait before the photo appears.

**v0.12.3-beta.9** Older bodies use the native aspect ratio and size L automatically, avoiding restarts while scaling or cropping in bursts. Bodies on platform version 2.10 or later keep the full Image Size & Quality options, and M / S save about 0.3–0.6 s of extra wait per frame again. Includes every useful change from beta.1–beta.8 and installs over v0.12.2 or any earlier beta of this series, keeping your imported LUTs and photos.

**v0.12.3-beta.8** Added a card-write wait after scaling or cropping. On an A6000 (firmware 3.21, PF 2.4) the camera still restarted while saving a scaled photo during that wait. Please update straight to [v0.12.3-beta.9](https://github.com/EnglandLobster/sony-lut-camera/releases/tag/v0.12.3-beta.9).

**v0.12.3-beta.7** Fixes an occasional hang with the lens extended when powering off in live view, and a hang while saving with +Original at M / S or 16:9. Keeps the exposure settings made in Sony's camera before opening the app, and adapts the dials when a physical aperture ring is detected. Updated Wide corner marks, the focus frame on a flipped screen and the Zone / Local options, and fixed a false report on older cards after the first update. Includes beta.1–beta.6 and installs over v0.12.2 or any earlier beta of this series.

**v0.12.3-beta.6** Native-color live view with direct half-press focus, without the extra ~0.5 s of older versions. Center and Flex Spot show a white frame while idle that turns green on focus. On bodies with several dials the center button moves the Flex Spot, and a half-press saves it and focuses. In P / A / S and M with ISO AUTO, Down or Fn goes straight to exposure compensation. The library still shows reference photos, and review works as before. Includes beta.1–beta.5 and installs over v0.12.2 or any earlier beta of this series.

**v0.12.3-beta.5** A short press of `MENU` in live view shows "Back to the LUT library…" at once and returns faster. Installs over v0.12.2 or any earlier beta of this series.

**v0.12.3-beta.4** New [Image Size & Quality](#image-size--quality): hardware scaling and cropping before grading where needed, and faster review and histogram. On an A7R II (42 MP) at size M the 3D LUT takes about 0.9–1.4 s, and in continuous shooting it is about 3.5–4.9 s from shutter press to ready again. Installs over v0.12.2 or v0.12.3-beta.3, keeping imported LUTs and photos.

## Updating

**From 0.9.0-beta.9 or earlier to 0.9.1 or later:** 0.9.1 changed the app's package name, so it cannot install over the old version; installing anyway gives you two LUT Camera apps with the same name and icon. Remove the old one first:

1. In the camera's application list open **Application Management → Manage and Remove** and delete LUT Camera.
2. Install the new version as described above; your LUT library is there when you open it.

Removing the app does not delete `SONYLUT/` on the SD card (imported LUTs, photo records, diagnostics logs), the files in `LUTS/` or your photos. Only old diagnostics records kept inside the camera do not carry over; the copy on the SD card stays. If you already have two and cannot tell which is old, remove both and install the new version again.

Between 0.9.1 and later versions: leave LUT Camera, wait for the card write to finish, then install the new APK with the same MTP steps. **Versions with the same signature and package name install over each other** without uninstalling; your imported LUTs and photos are kept.

If the installer reports a signature conflict, check that the new APK comes from the same source as before. **A build you made yourself has a different signature from the official releases**: remove the installed LUT Camera first (your SD card data stays), then install. Do not clear app data or format the SD card to get around a signature problem. Before removing or migrating, back up `DCIM/` and `SONYLUT/` with a card reader.

## FAQ

| Problem | Check in this order |
| --- | --- |
| The Releases page only has source code, no APK | Open the v0.12.4 release link at the top of this page, expand Assets and pick the `.apk`; do not rename a source archive to `.apk`. |
| PMCA cannot find the camera | Camera on → unplug and check USB Connection is MTP → try a data cable → plug straight into the computer → quit programs holding the camera → click Get camera info again. |
| The camera menu does not respond with the cable in | Unplug the USB cable, set MTP, then connect again. |
| No SD card drive appears in Finder / Explorer | MTP is not a USB stick mode; what matters is whether PMCA can read the camera info. Use a card reader to copy LUTs or photos. |
| PMCA's online list is empty or has no LUT Camera | Choose Select an apk, then Open apk... to pick the local APK; the online list is not needed. |
| Switching install mode times out | Wait for the task to end, check that the camera reconnected and run it again; if it still fails, close PMCA, unplug and reconnect following the MTP steps. Keep the full error from the log. |
| The installer says the camera does not support apps | Check your model against the upstream PMCA device list. Do not continue this guide with firmware updates or service mode. |
| macOS says the developer cannot be verified | After confirming the official source, follow Apple's Privacy & Security steps above; damaged / incompatible messages are a separate problem. |
| Installed, but the app is not there | Unplug USB first, then open the camera's application list; if it is still missing, check that the PMCA log really finished the install. |
| The first launch is slow | It is adding the preinstalled LUTs to the SD card. Wait for the list; if an error appears, note the text and check the card's free space and that it is writable. |
| The import page does not find my LUT | Check it is directly in `LUTS/` (uppercase) at the SD root and named with at most 8 uppercase letters or digits and `.CUB`, such as `FUJI3513.CUB`; [lutcamera.com/rename](https://lutcamera.com/en/rename/) does it for you; not an unextracted ZIP or a subfolder. The library name comes from the TITLE and may differ from the file name. |
| The screen says "Turn HDR off first" | Press MENU, leave the app, turn off Auto HDR / HDR Painting in the camera menu and enter again. |
| No EXTRA FINE | No need to force it. The app picks the highest JPEG quality the firmware supports, and the live view bar shows the quality actually used. |
| After formatting or swapping the card, opening the app reports "Action not completed" and "CHOICE.TMP (No such file or directory)" | Fixed from 0.12.1-beta.2: when the app notices the card was formatted or changed, it reopens the LUT library, recreates `SONYLUT` and restores the built-in LUTs. Formatting also clears favorites, Recent and your imported LUTs, which need importing again; putting the original card back keeps everything. On older versions, pull the battery and reopen. |
| Stuck preparing to shoot, failing to start or quitting unexpectedly | Keep the error text; reopen the app, use MENU → Export Diagnostics and post REPORT.ZIP with the steps to reproduce to Issues. |
| "Could not start shooting" with Multi Frame NR | Fixed from v0.12.3-beta.11 (the app turns it off while shooting). If it still appears, press MENU, turn off Multi Frame NR (ISO menu), continuous shooting, bracketing and HDR, then enter again. |
| Back to the first menu page after exporting | After a successful export you stay in App Settings; keep pressing Up to go through the pages, or MENU to go straight back to the LUT library. |
| Sony's camera is set to Black & White / Sepia / Vivid and LUT Camera photos have that style too | The camera hardware develops with its Creative Style and Picture Effect, and the LUT can only work on that image. MENU → App Settings → **Base Look** → **Standard** (default) temporarily switches to Standard with Picture Effect off while shooting and restores your settings afterwards. **Camera** keeps the camera's style. Live view shows the chosen base, and the LUT is applied on top of it. |
| Picture Profile (PP) is on and the base colors are wrong | No body firmware exposes PP as a readable / writable setting, so the app cannot turn it off. Set PP to Off in the camera menu before opening LUT Camera. The A7R, A7, A6000, A5000, A5100, NEX and HX / WX have no PP. |
| How is this different from applying the LUT to the RAW on a computer? | The base image is the camera's developed 8-bit 4:2:2 image with its tone curve already applied (not a 14-bit linear RAW), so highlights the camera clipped cannot be recovered, and strong LUTs may band; the upside is no second JPEG compression. The camera's CPU and memory are not enough to redevelop a 36 MP RAW inside the body. If you need the RAW, use **Save Mode: +RAW**. |
| Live view colors differ from the photo | Live view shows the camera's own colors; the full LUT is applied after the shot. Compare looks on the reference photos in the LUT library before shooting. |

If problems remain, post on [Issues](https://github.com/EnglandLobster/sony-lut-camera/issues): camera model and firmware, Windows / macOS version (on a Mac also Intel or Apple chip), PMCA version, LUT Camera version, the step where it failed and the full error. You can mask personal details such as the camera serial number in logs first.

## Sources and scope of this guide

Installer file names and button names were checked on 2026-10-31 against the [PMCA upstream instructions](https://github.com/ma1co/Sony-PMCA-RE#installation), the [v0.18 release assets](https://github.com/ma1co/Sony-PMCA-RE/releases/tag/v0.18) and the [installer GUI source](https://github.com/ma1co/Sony-PMCA-RE/blob/v0.18/pmca-gui.py). The macOS source confirmation follows [Apple's documentation](https://support.apple.com/en-us/102445).

LUT Camera is tested and working on the 24 models listed under [Supported models](../README_EN.md#supported-models) (NEX-5R / 5T / 6 not supported yet). The screenshots show the real in-camera interface; the PMCA table is a text guide, and the installer may look slightly different on your Windows / macOS version: go by what the PMCA window shows.

## Exporting a report after a problem

Reopen LUT Camera and in the LUT library press **MENU → Export Diagnostics**. When the export is done, take out the SD card with a card reader and send **`SONYLUT/DIAG/REPORT.ZIP`** to the developer together with what happened on screen and what you did before. Dev Connect is not needed, and the report contains no photos or LUT files. If the app does not open at all, send the `SONYLUT/DIAG/LOGS/` folder instead. See the [diagnostics notes](DIAGNOSTICS.md) (Chinese). After a successful export you stay in the settings menu; Up / Down keep moving through the pages and MENU returns to the LUT library.

## When saving takes long

While the screen shows **Checking the saved photo**, the photo is being written to the SD card: keep the camera on and do not remove the card. After waiting more than 30 s you can press MENU to go back to the LUT library first; the app finishes writing in the background and you can shoot again afterwards. From v0.12.4, if no save-complete notice comes about 10 s after the photo was handed to the camera, the app stops waiting by itself; check the last photo in the camera's playback. If the camera itself is stuck and nothing recovers, wait for the card access lamp to go out, then turn the camera off and on normally; there is no need to keep entering and leaving shooting to retry.

When reporting, please give the **camera model, firmware version, app version, what you did before the problem and which screen it stopped on**, plus `SONYLUT/DIAG/REPORT.ZIP` exported from the menu. The log contains no photos or LUT contents.
