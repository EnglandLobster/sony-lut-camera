<div align="center">

[简体中文](README.md) | **English**

# LUT Camera

**3D LUT color grading inside your Sony camera: press the shutter, get the graded JPEG straight out of the camera.**

As far as we know, the only app that computes a **full 3D LUT** natively inside older Sony bodies. It does not imitate a look with Creative Style or a "recipe"; like grading software on a computer, it runs your `.cube` through every pixel of every photo. No phone, computer or internet needed.

**Tested and working on 24 Sony models**: α7 / α7 II series, A5000–A6500, RX100 III–V, RX10 II / III, RX1R II, HX / WX. [See supported models](#supported-models)

[![Latest release](https://img.shields.io/github/v/release/EnglandLobster/sony-lut-camera?label=latest%20release&color=d4a24c)](https://github.com/EnglandLobster/sony-lut-camera/releases/latest)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
[![Platform: Sony PMCA](https://img.shields.io/badge/platform-Sony%20PMCA-black)](docs/compatibility/README.md)

**[Website: lutcamera.com](https://lutcamera.com/en/)** · **[⬇ Download v0.12.4 APK](https://github.com/EnglandLobster/sony-lut-camera/releases/download/v0.12.4/SonyLutCamera-v0.12.4.apk)** · [Release notes](https://github.com/EnglandLobster/sony-lut-camera/releases/tag/v0.12.4) · [Install guide](docs/USER_GUIDE_EN.md) · [Report a problem](https://github.com/EnglandLobster/sony-lut-camera/issues)

<img src="docs/images/lut-library-en.png" alt="The LUT library home screen of LUT Camera in English" width="640">

</div>

## Features

- **A true full 3D LUT on the final photo**: the camera evaluates the complete LUT grid for every pixel. Creative Style, Picture Effect or "film recipes" can only approximate a look with the few controls the body offers; a full 3D LUT reproduces the whole grade a colorist built, matching what you get when you apply the same LUT on a computer.
- **Optional Fast grading and Quick capture (both Off by default)**: turn them on in MENU → App Settings. **Fast grading** applies the LUT faster with a slight loss of color detail. **Quick capture** skips the developing animation and the review after the shot and stays on live view; when the dot in the top right corner turns green, you can take the next shot.
- **Three save modes**: LUT photo only (default), +Original (also saves a JPEG without the LUT), +RAW (also saves the camera RAW with the same file number).
- **Full size, highest quality by default**: the body's native aspect ratio at its largest size (6000×4000 on the A6300) and the highest JPEG quality the body supports. Full-frame bodies in APS-C mode save at the APS-C size (3936×2624 on the A7 II).
- **Bring your own LUTs**: `.cube` files from 2³ to 65³, up to 64 MiB each, de-duplicated by content.
- **10 film-style LUTs preinstalled**: Fuji, Ilford, Kodak, Ricoh, with Fuji C200 as the default. See [Built-in LUTs](docs/BUILTIN_LUTS_EN.md).
- **Manual exposure and focus**: follows the body's P/A/S/M dial; the dials set aperture, shutter speed and exposure compensation; choose ISO, white balance, focus area and the Flexible Spot position; the frame turns green when focus locks. Your settings are remembered, and the camera gets its own settings back when you leave.
- **Grid lines**: Rule of 3rds, 3rds + Diagonals, Square Grid, Center Cross. Drawn on live view only, never in the photo.
- **Native-color live view**: half-press to focus as soon as live view opens. Compare looks on the reference photos in the library before shooting; review shows the full LUT result afterwards.
- **Built-in gallery**: press PLAY while shooting to open it, half-press to go back to shooting. Delete photos, and flip between original and LUT photo when the original was saved.
- **Chinese / English interface**: Simplified Chinese by default. Press MENU in the LUT library: the first row is **语言 / Language**. Press the center button to switch between 中文 and English; the screen updates at once and the choice is remembered.

## Installation

1. Download `SonyLutCamera-v0.12.4.apk` from the [release page](https://github.com/EnglandLobster/sony-lut-camera/releases/tag/v0.12.4). Pick the `.apk`; the `Source code` archives are not installers.
2. Set the camera's USB connection to MTP and install the APK with [Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE).
3. Open **LUT Camera** from the camera's application list. The first launch writes the preinstalled LUTs to the SD card, so give it a moment.

For a first install, the **[step-by-step install and user guide](docs/USER_GUIDE_EN.md)** covers the Windows / macOS tools, camera settings, screenshots and common questions. New versions install over the old one; your LUT library and photos are kept.

## Supported models

All **24 models below are tested and working**. Install and shoot:

| Series | Models | Status |
| --- | --- | --- |
| Full-frame α7 | A7, A7 II, A7R, A7R II, A7S, A7S II | ✅ Tested, working |
| APS-C α | A5000, A5100, A6000, A6300, A6500 | ✅ Tested, working |
| RX | RX100 III, RX100 IV, RX100 V, RX10 II, RX10 III, RX1R II | ✅ Tested, working |
| HX / WX | HX60, HX60V, HX90, HX90V, HX400, HX400V, WX500 | ✅ Tested, working |
| NEX | NEX-5R, NEX-5T, NEX-6 | ⏸ Not supported yet |

- Photos use the body's native aspect ratio, largest size and highest JPEG quality by default. A few button functions depend on the hardware; for example, bodies with a zoom lever can zoom with it and magnify in playback.
- **NEX-5R / 5T / 6 support is paused**: capture support for these three is not finished yet. Developers who own one are welcome to send a PR so we can move it forward together.
- The A68, A77 II, A99 II, RX100 II and the original RX10 are not confirmed to install PMCA apps, so they are not supported for now.

Questions or ideas are always [welcome](#report-a-problem). Developers can start from the [model support notes](docs/compatibility/README.md) (Chinese).

## Using the app

Pick a LUT in the LUT library and press the center button to open live view. Then shoot as usual: half-press to focus, press fully to take the picture. When processing finishes the LUT photo is shown; half-press to return to live view.

| Screen | Button | Action |
| --- | --- | --- |
| LUT library | Up / Down, dial | Choose a LUT; the reference photo on the right follows. In the group column on the left, change group |
| | Center | Start shooting (in the group column: back to the list) |
| | Left | Go to the group column (in LUT options: back to the list) |
| | Right | Options for this LUT: favorite, and delete for imported LUTs (in the group column: back to the list) |
| | PLAY | Built-in gallery |
| | MENU | App settings: 语言 / Language, Text Size, Import LUTs, Gallery, Save Mode, Image Size & Quality, Base Look, Fast grading (on / off), Quick capture (on / off), Animations (on / off), Export Diagnostics, How to Use, Exit App |
| Live view | Half / full shutter press | Focus / shoot |
| | Mode dial | P / A / S / M, follows the body's dial |
| | Dials | Aperture, shutter speed or exposure compensation depending on the mode (see below) |
| | Right | ISO list |
| | Left | White balance list |
| | Down / Fn | Shooting settings; in P/A/S and M with ISO AUTO the first row is Exp. Comp. |
| | Center | On bodies with several dials, moves the focus point directly in Flex Spot. On bodies that share a dial, swaps the dial's function. Otherwise resets the software exposure compensation |
| | DISP | Change the information display |
| | PLAY | Open the built-in gallery |
| Gallery | Left / Right | Older / newer photo |
| | Center | Switch between original and LUT photo |
| | Half-press | Back to shooting |

On bodies with a top dial and a control wheel, such as the A6300 / A6000, the dials split the work by mode:

| Mode | Top dial | Control wheel |
| --- | --- | --- |
| P | Exposure comp. | Exposure comp. |
| A | Aperture | Exposure comp. |
| S | Shutter speed | Exposure comp. |
| M | Aperture | Shutter speed |

On bodies with front and rear dials (such as the α7 series), the control wheel also sets ISO. Bodies without a mode dial choose the mode under "Down → Exp. Mode". With the dial at AUTO, SCN, MR and similar positions the app shoots in P and says so on screen. In M with a fixed ISO, exposure compensation is not used.

In P/A/S and M with ISO AUTO, Down or Fn selects the first row, Exp. Comp.; Left / Right change it in 1/3 EV steps. Buttons and dials update the readout at once, and the change is written to the camera about 250 ms after you stop. When a physical exposure compensation dial is set away from 0, the body's dial is in control.

In lists, choose with Up / Down or a dial, confirm with the center button, MENU goes back. The ISO and white balance lists preview live as you move; the center button keeps the value, MENU cancels and restores the previous one. In the focus settings the center button opens the options for a row, and Left / Right change it without opening the list. Choosing Flex Spot in Focus Area takes you straight to moving the focus point: move the frame with the arrows or a dial, the center button saves, a half-press saves and focuses, MENU cancels. Grid Line offers Rule of 3rds, 3rds + Diag., Square Grid or Center Cross; it is off by default and also shows on the clean DISP screen. Center and Flex Spot show a white frame while idle that turns green when focus locks, with a green dot at the lower left. Mode, ISO, white balance, software exposure compensation (bodies without a physical EV dial only), aperture / shutter per mode, focus settings and grid lines are remembered for the next session; when you leave the app the camera gets your own settings back, and the mode follows the dial's current position.

To return to Sony's own shooting screen, press MENU to go back to the LUT library and choose **App Settings → Exit App**.

### Interface language / 语言

The app starts in Simplified Chinese. In the LUT library press **MENU**: the first row of the app settings is **语言 / Language** (shown as **Language / 语言** once English is on). Press the center button to switch between **中文** and **English**. The current screen updates at once, and live view, the gallery and every message after that use the new language, with no restart. The choice is stored on the camera and used the next time you open the app. LUT names and file names are shown as they are and never translated.

## Importing your own LUTs

> [!IMPORTANT]
> **The easy way: open [lutcamera.com/rename](https://lutcamera.com/en/rename/), add your `.cube` files and download them with names the camera can open.** It works on a phone, nothing is uploaded, the color data stays the same, and the original name still shows in the camera.
> You can also rename by hand: up to 8 **uppercase** letters or digits, then `.CUB`, for example `CV-Fuji-3513-V1.cube` → `FUJI3513.CUB`.
> Cards of 64 GB and up (exFAT) need this. Cards of 32 GB and below (FAT32) usually import without renaming. For the reasons, see [the notes](docs/SD_FILE_NAMES.md) (Chinese).

1. Put the renamed files directly in the `LUTS/` folder at the root of the SD card (`LUT/` works too; keep the folder name uppercase), not in a subfolder.
2. In the LUT library press MENU → App Settings → Import LUTs, scan, then import all or a single file. LUTs whose names the camera cannot open are listed there, with how to fix them.
3. After importing, select the LUT and shoot. The name in the library comes from the TITLE inside the file and may differ from the file name.

Creative LUTs made for regular (Rec.709) photos work best. Log conversion LUTs expect a matching Log input; applied to a regular photo, the colors will be off.

## Good to know

- **Live view shows the camera's own colors; the saved photo gets the full LUT.** Use the reference photos in the library to compare looks before shooting; review and the gallery show the LUT photo afterwards.
- Each photo takes a few seconds to process in camera, depending on the body and the SD card. The app suits shooting one frame at a time rather than bursts.
- "+Original" saves a JPEG without the LUT; choose "+RAW" if you want the RAW.
- Photos only; video LUTs are not supported.
- Normal shooting does not need Dev Connect, ADB or Wi-Fi. They are for development only.

## Report a problem

If something goes wrong, choose **MENU → Export Diagnostics** in the app. The SD card then holds `SONYLUT/DIAG/REPORT.ZIP`. Please attach it to an [issue](https://github.com/EnglandLobster/sony-lut-camera/issues) together with:

- Camera model, firmware version and app version
- What you did before the problem and which screen it stopped on

The log contains no photos or LUT contents and is never uploaded automatically. See the [diagnostics notes](docs/DIAGNOSTICS.md) (Chinese).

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
- Installs over v0.12.3 and v0.12.4-beta.1, keeping your LUTs and photos.

**v0.12.4-beta.1** (pre-release)

- **+RAW with an XMP**: open the RAW in Lightroom or Camera Raw and the same LUT is applied, with an adjustable amount. The color is close to the in-camera photo, but an exact match is not guaranteed.
- **Start-up steps**: the current step is shown while shooting mode opens.
- **Language on the first start**: new users choose Chinese or English, with Chinese as the default. Existing users are not affected by the update.
- English install and user guide, and an English list of the built-in LUTs.
- Installs over v0.12.3, keeping your LUTs and photos.

**v0.12.3**

- **Bilingual interface and docs**: instant Chinese (default) / English switching inside the app (first MENU item `语言 / Language`), plus a bilingual README. LUT names and file names are not translated.
- **Native live view and refactored focus display**: live view uses the camera's own colors, removing the color shift and about 0.5 s of half-press focus lag; focus frames, Flexible Spot movement and flipped-screen mirroring follow Sony's native behavior.
- **Photo format and speed**: aspect ratio, L / M / S size and JPEG quality as the body supports them (hardware scaling before grading on PF 2.10 and later; older platforms stay on native L for stability), plus faster `.cube` import, reference photos, gallery, return to the LUT library and shot logging.
- **Closer to the camera's own controls**: custom Kelvin white balance and shift, physical EV dials, the `Fn` shortcut and a P/A/S/M menu on bodies without a mode dial; settings changed in the native camera take priority over remembered ones, and lenses with a manual aperture ring free the dial.
- **Stability fixes**: Multi Frame NR is turned off while shooting and restored on exit, fixing "Could not start shooting"; also fixes recognition of older `FORMAT.INI` files and single-slot saving with "+Original".
- Installs over v0.12.2 and every v0.12.3 beta, keeping your LUTs and photos.

**v0.12.3-beta.11** (pre-release)

- Fixes "Could not start shooting" when the camera has Multi Frame NR on: the app turns Multi Frame NR off while shooting and restores it when you leave.

**v0.12.3-beta.10** (pre-release)

- Lighter logging while shooting, so slow memory cards add less wait before the photo appears.

**v0.12.3-beta.9** (pre-release)

- **Older bodies use the native aspect ratio and size L automatically, avoiding restarts while scaling or cropping in bursts.** First-generation BIONZ X bodies (PF below 2.10, such as the A6000, A7, A7R, A7S, A5000, A5100, RX100 III, HX60 / HX400) offer only the native aspect and L in Image Size & Quality. Updating moves an earlier M / S or cropped choice back to native L; JPEG quality can still be chosen.
- **Bodies on PF 2.10 or later keep the full Image Size & Quality options.** The A7 II, A7R II, A7S II, A6300, A6500, RX1R II, RX100 IV / V, RX10 II and others still offer L / M / S and 3:2 / 16:9 / 4:3 / 1:1, and keep single-slot saving with "+Original".
- **M / S burst speed restored on PF 2.10 and later.** The extra card-write wait from beta.8 is gone, saving about 0.3–0.6 s per frame, while the key save and live-view diagnostics stay.
- **Hardened memory mapping and error fallback.** Image handles, physical addresses and memory ranges are checked again before mapping, and the scaling path keeps a valid image buffer if an error follows the release of the source image.
- Includes every useful change from beta.1–beta.8. Installs over v0.12.2 or any earlier beta of this series, keeping your imported LUTs and photos.

**v0.12.3-beta.8** (pre-release)

- beta.8 added a card-write wait and diagnostics after scaling and cropping. On an A6000 (firmware 3.21, PF 2.4) the camera still restarted while saving a scaled photo during that wait. Please update straight to [v0.12.3-beta.9](https://github.com/EnglandLobster/sony-lut-camera/releases/tag/v0.12.3-beta.9).

**v0.12.3-beta.7** (pre-release)

- **Fixed a freeze at power-off and a hang with "+Original" at small sizes.** Turning the power switch off in live view no longer occasionally hangs with the lens extended; `MENU` still returns quickly to the LUT library. With "+Original" at M / S size or a 16:9 crop, both files are saved at the chosen size, fixing a hang while saving.
- **Keeps your camera exposure settings and supports physical aperture rings.** ISO, white balance, aperture and shutter speed set in the camera before opening the app carry over. When the aperture is set on the lens (such as the RX1R II or FE lenses with an aperture ring), the dial sets shutter speed in M and exposure compensation in A.
- **Clearer focus display and better compatibility with older cards.** With face detection off, Wide shows Sony-style corner marks, hidden when it is on. Fixed a misplaced focus frame with a flipped screen, single-axis Flexible Spot moves and the Zone / Local options. Older cards no longer falsely report "The memory card was changed or formatted" on the first update. More save and shutter details are logged to help with rare exits during small-size bursts and half-press focus on a few older models.
- Includes all of beta.1–beta.6. Installs over v0.12.2 or any earlier beta of this series, keeping your imported LUTs and photos.

**v0.12.3-beta.6** (pre-release)

- **Native-color live view, half-press focuses right away.** Live view now shows the camera's own colors, so there is no wait for LUT fitting, the colors stay consistent on half-press, and the extra ~0.5 s focus start-up of older versions is gone. The APK is smaller too. The library still shows reference photos, and developing, review and the gallery work as before.
- **Clearer focus frames, more direct controls.** Center and Flexible Spot keep a white frame on screen that turns green when focus locks, including 16:9, grid lines and the clean screen. Focus areas are grouped by the lens and sensor, fixing bodies that refused a switch between Wide and Zone. On bodies with several dials, the center button moves the focus point in Flexible Spot, matching Sony's "Focus Standard"; a half-press saves it and focuses.
- **Easier exposure compensation.** In P/A/S and M with ISO AUTO, Down or Fn selects the first shooting setting, Exposure Comp. The dials update the readout at once and are written to the camera together after you stop; physical EV dials with markings still work.
- Includes all of beta.1–beta.5. Installs over v0.12.2 or any earlier beta of this series, keeping your imported LUTs and photos.

**v0.12.3-beta.5** (pre-release)

- **`MENU` in live view returns to the LUT library faster, and exiting and switching live view are faster too.** A short press shows "Back to the LUT library…" at once. Fixed a wait of about 1 s when the direct-shutter stop callback was blocked by a wait on the same thread, on bodies such as the A7R II, A7 II, A7S II and A6300. Exiting skips unchanged settings and restores camera parameters together where possible.
- Includes Image Size & Quality from beta.1–beta.4 (aspect ratio, L / M / S size and JPEG quality, with hardware scaling before grading), custom white balance color temperature (K), physical EV dials, `Fn` quick settings, and faster LUT import, reference photos and gallery. Installs over v0.12.2 or any earlier beta of this series, keeping your imported LUTs and photos.

**v0.12.3-beta.4** (pre-release)

- **New Image Size & Quality.** In the LUT library press MENU → App Settings → Image Size & Quality to choose the aspect ratio, L / M / S size and JPEG quality the body supports.
- **Faster to the next shot.** The camera scales and crops in hardware where needed before applying the 3D LUT, and review and the histogram are faster. On an A7R II (42 MP) at size M, the 3D LUT takes about 0.9–1.4 s, and in continuous shooting it is about 3.5–4.9 s from shutter press to ready again.
- Includes the custom white balance color temperature, physical EV dials, Fn quick settings, and faster LUT import, reference photos and gallery from beta.1–beta.3. Installs over v0.12.2 or v0.12.3-beta.3, keeping your imported LUTs and photos.

**v0.12.3-beta.3** (pre-release)

- In emulator benchmarks, `.cube` import is about 3.5–5.3× faster, library reference photos render about 3.4× faster and the gallery opens about 1.4× faster. The test LUT photos are byte-for-byte identical.
- Includes the custom white balance color temperature, physical EV dials, `Fn` shooting settings and mode-dial detection for bodies without one from the previous two betas. Installs over v0.12.2.

**v0.12.3-beta.2** (pre-release)

- Bodies with a physical exposure compensation dial can set EV with it; at 0, software EV takes over. Press `Fn` in live view to open the shooting settings.
- Better mode-dial detection on bodies such as the A5000 / A5100; without a physical dial a P/A/S/M menu appears. Thanks to [@yangwenbo99](https://github.com/yangwenbo99) ([PR #13](https://github.com/EnglandLobster/sony-lut-camera/pull/13)).
- Includes the custom white balance color temperature from beta.1. Installs over v0.12.2.

**v0.12.3-beta.1** (pre-release)

- **Custom white balance color temperature.** Open the white balance list in live view, select Color Temp. and press →, then adjust in 100 K steps with Up / Down or a dial (typically 2500 K–9900 K). Press → again to fine-tune the A-B / G-M shift; the current value, such as `5500K A1 G1`, shows at the top right of live view.
- Values update as you press and are written to the camera together after you stop. Leaving the app restores the camera's own color temperature, and after an interrupted session it is restored the next time you enter. Bodies without custom color temperature hide the option.

**v0.12.2**

- Three-column LUT library, groups and favorites, faster import and interface animations. Live view adds a live histogram, white balance shift, metering and ISO AUTO settings.
- "Base look: Standard" by default; power zoom and playback magnification where the hardware supports them. The LUT library reopens by itself after a card change or format.
- Rolled back the experimental NEX shutter changes from beta.4–beta.6. Developers who own an NEX-5R / 5T / 6 are welcome to send a PR to move real-camera support forward.

**v0.12.1-beta.3** (pre-release)

- Fixed a JPEG quality start-up error on the NEX-5R / 5T / 6 (#9). Bodies without a quality list use the current setting.
- New "Base look" option (Standard / Camera) with the camera's own style restored on exit; models with Picture Profile show a hint on first entry.

**v0.12.1-beta.2** (pre-release)

- Fixed: after formatting or swapping the card in the native camera and reopening the app, choosing a LUT reported "Action not completed" and "CHOICE.TMP (No such file or directory)". The app now notices the card change, reopens the LUT library and restores the built-in LUTs.
- Power zoom bodies (PR #16): the control ring on built-in zoom lenses (RX100, RX10, HX and others) goes back to the camera; bodies with a zoom lever zoom with it in live view; power zoom lenses show the 35 mm equivalent focal length while zooming (from each model's sensor size).
- Gallery magnification: bodies with a zoom lever use the lever; the whole α7 range, A6000 / A6300 / A6500, NEX-6 and RX1R II step through 200% / 300% / 400% with AEL or AF/MF.

**v0.12.1-beta.1** (pre-release)

- The library home screen has three columns (groups | LUTs | reference photo): ← enters the groups, → opens the options for the current LUT (favorite, plus delete for imported LUTs), MENU now opens the app settings and PLAY opens the gallery.
- New LUT groups (Recent, Favorites, Film, Cameras, Custom), white balance shift (A-B / G-M), a luminance histogram, metering mode and ISO AUTO min. / max. / min. shutter speed.
- ISO and white balance lists respond to buttons at once; "Import all" skips files already imported (PR #15); the home screen and live view gain interface animations you can switch off; the APK is about 0.85 MB smaller.

**v0.12.0**

- New one-press exit with the Delete (trash) button: in live view or the LUT library, it returns safely to Sony's own shooting screen (PR #12).
- Fixed the camera locking up after a failed shot, needing the battery pulled: a photo already developed is now saved without the LUT and the camera is released normally; the message reads "Shot not completed" and says what was saved.
- Fixed older bodies such as the A7R stopping at "Checking the saved photo" on the first shot after a long power-off.
- Older bodies without a save-complete notice no longer wait on the check: you can shoot again once the LUT photo is out, and an unrecognized photo is handed to the camera after 4 s.

**v0.11.1**

- Three save modes: LUT photo only (default, faster), +Original, +RAW.
- Models with a save-complete notice (such as the A6300 and A6500) can shoot again as soon as the LUT photo is out; the card write finishes in the background.
- Press PLAY while shooting to open the gallery over live view; photos can be deleted there.
- Fixed: MENU taking 7–8 s on bodies with an aperture ring (such as the RX1R II); deleting in the live-view gallery hanging; the A7, A7R, A6000 and others stopping at "Checking the saved photo" after deleting the newest photo; "Shooting session ended unexpectedly" after turning the camera off and on; full-frame bodies in APS-C mode reporting "Shot not completed" on every shot.

**v0.11.0**

- New grid lines: Down opens the settings → Grid Line.
- A green frame shows every time focus locks on a half-press, instead of sometimes only the green dot at the lower left.
- Includes the fixes from the v0.10.1 betas: faster LUT photos; camera settings restored after standby or power-off in the app; the native camera not firing after leaving the app; aperture, shutter and other settings changed in the app not restored on exit.

**v0.10.0**

- New manual exposure: modes follow the body's P/A/S/M dial, and the dials set aperture, shutter speed and exposure compensation by mode.
- New ISO (→) and white balance (←) lists and focus settings (↓): Move Focus Point, Focus Area, Face Priority.
- After a half-press locks focus, the focus frame or area turns green, with a green dot at the lower left.
- Mode, ISO, white balance and focus settings are remembered; the camera gets its own settings back when you leave the app.
- Left / Right in live view no longer change exposure compensation; use the dials.

**v0.9.1**

- Delete LUTs you imported: select one in the LUT library and press MENU → More → Delete current LUT.
- Fixed imported LUTs all showing the same name (for example "Generated by Resolve").
- The package name is now `io.github.englandlobster.lutcamera`: the new version does not replace the old one, so remove the old app first; see the [release notes](docs/RELEASE.md) (Chinese).

**v0.9.0-beta.9** (pre-release)

- Fixed older models such as the A6000 stopping at "Checking the saved photo" on the first shot after deleting the newest photo in the camera's playback (#7).

**v0.9.0-beta.8**

- Fixed older models such as the A6000 stopping at "Checking the saved photo" when the photo index and the files on the card disagree (#6).
- Fixed exporting diagnostics right after a shot always failing the first time (#3).
- Documented that LUT file names must follow DOS 8.3.

Older versions are in the [CHANGELOG](CHANGELOG.md) and the [release records](docs/RELEASE.md) (Chinese).

## Development

The original code is GPL-3.0-only. Verified build hosts are macOS and Linux x86_64 with JDK 17, Android SDK 36 and NDK r16b; the scripts fetch external dependencies at pinned versions.

```sh
python3 scripts/bootstrap_dependencies.py
bash scripts/build_host.sh
python3 scripts/test_offline.py
bash scripts/test_product_ui.sh
bash scripts/build_android.sh --release
```

[Build](docs/BUILD.md) · [Architecture](docs/ARCHITECTURE.md) · [Screens and controls](PRODUCT_UI.md) · [Status](docs/STATUS.md) · [Contribution rules](AGENTS.md) (all in Chinese)

| Folder | Contents |
| --- | --- |
| `android/` | Product screens, capture, preview, storage and Sony interfaces (`app`, `capture`, `storage`, `ui`, `platform`) |
| `native/` | C++ full LUT, UYVY, JPEG and caches |
| `android-assets/` | Preinstalled LUTs, reference thumbnails, font and their sources |
| `android-tests/`, `scripts/` | Tests, build and maintenance scripts |
| `android/diagnostics/`, `native/probes/` | Development diagnostics, not in the release APK |
| `dev-connect/` | Optional development connection tool; shooting does not depend on it |
| `docs/` | User guide, build, architecture, model support and release records |

Interface text: the Chinese text in the code is the key, and `android/ui/I18n.java` holds the English for each one. `scripts/check_ui_text.py` (run by `test_product_ui.sh`) fails when a Chinese text has no English or a glyph is missing from the bundled font.

## License and thanks

The original code is released under [GPL-3.0](LICENSE); the preinstalled LUTs, font, photos and external configuration follow the [asset licenses](ASSET_LICENSES.md) and [third-party notices](THIRD_PARTY_NOTICES.md).

Thanks to [OpenMemories](https://github.com/ma1co/OpenMemories-Framework), [Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE) and [libjpeg-turbo](https://libjpeg-turbo.org/). Thanks to latteye for fixing the API10 develop animation crash ([#2](https://github.com/EnglandLobster/sony-lut-camera/pull/2)), and to luwei15 for tracking down and fixing the save check and log export on a real A6000 (#5, #6).

This is a third-party app and is not affiliated with Sony.
