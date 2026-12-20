# Built-in LUTs

[简体中文](BUILTIN_LUTS.md) | **English**

10 LUTs, with Fuji C200 selected by default. Updates remove the old "sample grade" and "original color" entries by their exact content digest and clear their caches; other imported LUTs and a valid selection are kept, and a removed selection falls back to the default. New assets are de-duplicated by content digest.

| Name | Group | Grid | Bundled file | Original file / source |
| --- | --- | --- | --- | --- |
| Fuji C200 (default) | Film | 25³ | `FJC200.CUB` | `Fuji C200.cube` |
| Fuji Pro 400H | Film | 25³ | `FJ400H.CUB` | `Fuji Pro 400H.cube` |
| Fuji Provia 100F | Film | 25³ | `FJPROV.CUB` | `Fuji Provia 100F.cube` |
| Ilford Delta 400 | Film | 25³ | `ILDEL400.CUB` | `Ilford Delta 400.cube` |
| Kodak Portra400 | Film | 25³ | `KDPOR400.CUB` | `Kodak Portra400.cube` |
| Kodak Ultramax400 | Film | 25³ | `KDULT400.CUB` | `Kodak Ultramax400.cube` |
| Kodak5207 | Film | 25³ | `KD5207.CUB` | `Kodak5207.cube` |
| Ricoh GR3X NEG | Cameras | 33³ | `GR3XNEG.CUB` | `Ricoh_GR3X_NEG.cube` |
| Ricoh GR3X POSI | Cameras | 33³ | `GR3XPOS.CUB` | `Ricoh_GR3X_POSI.cube` |
| Ricoh GR4 CinemaGreen | Cameras | 33³ | `GR4CINE.CUB` | `Ricoh_GR4_CinemaGreen.cube` |

The files come from the maintainer's own asset library. The bundled copies only have Sony-SD-compatible 8.3 file names; the contents are kept byte for byte, without resampling or changing titles or color spaces. The internal TITLE of the first seven files is `ORI`, so the display names come from the catalog. The two Ricoh GR3X files are labeled sRGB and GR4 CinemaGreen Rec.709; the tables keep their original meaning.

Built-in and imported LUTs are both evaluated over their full grid. Your own standalone CUBE files from 2³ to 65³ go into `LUTS/` at the root of the SD card and are imported in the app.

The catalog is `android-assets/CATALOG.JSN`; the build checks SHA-256, grid size, data line count, a single default and the groups. `group` is the filter in the left column of the LUT library: film emulations are "Film" (胶片), Ricoh GR body colors are "Cameras" (仿机型), and an empty value means "Built-in" (预装). The Chinese values are the keys in the file and are shown translated in the English interface. Sources and licenses are in [ASSET_LICENSES.md](../ASSET_LICENSES.md).
