<div align="center">

# LUT Camera

**在 Sony 相机里直接完成 3D LUT 调色：按下快门，机内直出 LUT 成片。**

不需要手机、电脑或联网。

**24 款 Sony 机型实测可用**：α7 / α7 II 系列、A5000–A6500、RX100 III–V、RX10 II / III、RX1R II、HX / WX。[查看支持机型](#支持机型)

[![最新正式版](https://img.shields.io/github/v/release/EnglandLobster/sony-lut-camera?label=%E6%9C%80%E6%96%B0%E6%AD%A3%E5%BC%8F%E7%89%88&color=d4a24c)](https://github.com/EnglandLobster/sony-lut-camera/releases/latest)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
[![Platform: Sony PMCA](https://img.shields.io/badge/platform-Sony%20PMCA-black)](docs/compatibility/README.md)

**[⬇ 下载 v0.12.2 APK](https://github.com/EnglandLobster/sony-lut-camera/releases/download/v0.12.2/SonyLutCamera-v0.12.2.apk)** · [发行说明](https://github.com/EnglandLobster/sony-lut-camera/releases/tag/v0.12.2) · [安装教程](docs/USER_GUIDE.md) · [反馈问题](https://github.com/EnglandLobster/sony-lut-camera/issues)

测试版 [v0.12.3-beta.6](https://github.com/EnglandLobster/sony-lut-camera/releases/tag/v0.12.3-beta.6) · [下载 APK](https://github.com/EnglandLobster/sony-lut-camera/releases/download/v0.12.3-beta.6/SonyLutCamera-v0.12.3-beta.6.apk)。原色取景，半按直接对焦，对焦框和曝光补偿更好用。

<img src="docs/images/lut-library.png" alt="LUT Camera 的 LUT 库首页" width="640">

</div>

## 特性

- **真正的完整 3D LUT 成片**：在相机里对成片的每个像素计算完整 LUT 网格。
- **保存方式三选一**：仅成片（默认）、＋原片（另存未套 LUT 的 JPEG）、＋RAW（另存同编号的相机 RAW）。
- **默认全尺寸、最高画质**：使用本机原生比例的最大尺寸（A6300 为 6000×4000），自动选择机身支持的最高 JPEG 档位。全画幅机身在 APS-C 画幅下按 APS-C 尺寸保存（如 A7 II 为 3936×2624）。
- **导入自己的 LUT**：支持 2–65³ 的 `.cube`，单个文件最大 64 MiB，按内容去重。
- **预装 10 个胶片风格 LUT**：Fuji、Ilford、Kodak、Ricoh，默认 Fuji C200，见[内置 LUT](docs/BUILTIN_LUTS.md)。
- **手动曝光与对焦**：档位跟随机身 P/A/S/M 转盘，拨轮调光圈、快门和曝光补偿，可选 ISO、白平衡、对焦区域和自由点位置，半按合焦后显示绿框；设置会记住，退出后相机恢复原来的设置。
- **取景网格线**：九宫格、九宫格＋对角线、方形网格、中心十字，只画在取景上，不进照片。
- **原色取景**：进入取景即可半按对焦。选 LUT 时从库里的参考照片看效果，拍后查看完整 LUT 成片。
- **应用内相册**：拍摄时按播放键直接打开，半按回到拍摄；可删除照片，保存了原片时可切换原片和成片对比。

## 安装

1. 从[发行页](https://github.com/EnglandLobster/sony-lut-camera/releases/tag/v0.12.2)下载 `SonyLutCamera-v0.12.2.apk`。注意选 `.apk`，`Source code` 压缩包不是安装包。
2. 相机 USB 连接设为 MTP，用 [Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE) 安装这个 APK。
3. 在相机的应用程序列表里打开 **LUT Camera**。第一次打开时会把预装 LUT 写入 SD 卡，稍等片刻。

第一次安装建议看 **[新手安装与使用教程](docs/USER_GUIDE.md)**：里面有 Windows / macOS 工具下载、相机设置、逐步截图和常见问题。新版本可以直接覆盖安装，LUT 库和照片都会保留。

## 支持机型

下面 **24 款机型都已实测可用**，装上就能拍：

| 系列 | 机型 | 状态 |
| --- | --- | --- |
| 全画幅 α7 | A7、A7 II、A7R、A7R II、A7S、A7S II | ✅ 实测可用 |
| APS-C α | A5000、A5100、A6000、A6300、A6500 | ✅ 实测可用 |
| RX | RX100 III、RX100 IV、RX100 V、RX10 II、RX10 III、RX1R II | ✅ 实测可用 |
| HX / WX | HX60、HX60V、HX90、HX90V、HX400、HX400V、WX500 | ✅ 实测可用 |
| NEX | NEX-5R、NEX-5T、NEX-6 | ⏸ 暂未支持 |

- 默认按机身的原生比例、最大尺寸和最高 JPEG 画质出片。少数按键功能随机身硬件而定，例如有变焦拨杆的机身可以用拨杆变焦和放大回放。
- **NEX-5R / 5T / 6 暂停适配**：这三款的拍摄适配还没有完成，等待持有实机的开发者提交 PR 一起推进。
- A68、A77 II、A99 II、RX100 II、初代 RX10 目前没有确认能安装 PMCA 应用，暂不在支持范围内。

使用中有任何问题或建议，欢迎[反馈](#反馈问题)。开发者可参考[机型适配资料](docs/compatibility/README.md)。

## 使用

在 LUT 库选好 LUT，按中央键进入取景。之后像平常一样半按对焦、全按拍照，处理完成后屏幕会显示成片，半按快门回到取景。

| 页面 | 按键 | 作用 |
| --- | --- | --- |
| LUT 库 | 上 / 下、拨轮 | 选择 LUT，右侧参考图同步显示效果；在左边分组栏里则是换分组 |
| | 中央键 | 进入拍摄（在分组栏里是回到列表） |
| | 左 | 进入左边分组栏（在 LUT 选项里是回到列表） |
| | 右 | 打开当前 LUT 的选项：收藏，导入项还可删除（在分组栏里是回到列表） |
| | 播放键 | 应用内相册 |
| | MENU | 应用设置：导入 LUT、相册、保存方式、界面动效（开／关）、诊断日志、使用说明、退出应用 |
| 取景 | 半按 / 全按快门 | 对焦 / 拍摄 |
| | 模式转盘 | P / A / S / M，跟随机身转盘 |
| | 拨轮 | 按档位调光圈、快门或曝光补偿（见下表） |
| | 右 | ISO 列表 |
| | 左 | 白平衡列表 |
| | 下 / Fn | 打开拍摄设置，P／A／S 与 M＋ISO AUTO 的首项是曝光补偿 |
| | 中央键 | 多拨轮机身在自由点下直接移动对焦点。共用拨轮的机身用中央键切换拨轮功能。其他情况下可将软件曝光补偿归零 |
| | DISP | 切换信息显示 |
| | 播放键 | 打开应用内相册 |
| 相册 | 左 / 右 | 较早 / 较新的照片 |
| | 中央键 | 切换原片和成片 |
| | 半按快门 | 返回拍摄 |

A6300 / A6000 这类「上拨盘 + 控制轮」的机身，拨轮按档位分工：

| 档位 | 上拨盘 | 控制轮 |
| --- | --- | --- |
| P | 曝光补偿 | 曝光补偿 |
| A | 光圈 | 曝光补偿 |
| S | 快门 | 曝光补偿 |
| M | 光圈 | 快门 |

有前后拨轮的机身（如 A7 系列），控制轮另外调 ISO。没有模式转盘的机身在「下 → 曝光模式」里选择档位。转盘在 AUTO、SCN、MR 等位置时按 P 拍摄，屏幕会提示。M 档固定 ISO 时不使用曝光补偿。

P／A／S 与 M＋ISO AUTO 下，按 ↓ 或 Fn 即选中首行「曝光补偿」，用 ←／→ 每次调 1/3 EV。按键和拨轮立即更新读数，停手约 250 ms 后合并写入相机。实体曝光补偿转盘拨离 0 时由机身转盘控制。

列表里用上 / 下或拨轮选择，中央键确定，MENU 返回。ISO 和白平衡列表在选择时就实时预览，中央键确定使用，MENU 取消并恢复原值。对焦设置里，中央键打开该项的选项列表，左 / 右可以不打开列表直接切换；在对焦区域里选「自由点」并确定后，直接进入移动对焦点。移动对焦点时用方向键或拨轮移动方框，中央键保存，半按快门保存并对焦，MENU 取消。「网格线」可选九宫格、九宫格＋对角线、方形网格或中心十字，默认关，DISP 切到纯净画面时也显示。中间和自由点待机显示白框，半按合焦后变绿，左下角亮绿点。档位、ISO、白平衡、软件曝光补偿（仅无实体 EV 转盘的机身）、各档的光圈 / 快门、对焦设置和网格线会记住，下次进入时恢复；退出应用时相机恢复你原来的设置，模式跟随转盘当前位置。

要回到 Sony 原生拍摄，按 MENU 回到 LUT 库，再选 **应用设置 → 退出应用**。

## 导入自己的 LUT

> [!IMPORTANT]
> **复制到相机前，先把文件名改成 DOS 8.3 格式**：主名 1–8 个字符，扩展名用 `.CUB`，建议只用大写字母和数字。
> 例如 `CV-Fuji-3513-V1.cube` → `FUJI3513.CUB`。文件名过长，或者用了 4 个字符的 `.cube` 扩展名，相机都会扫描不到。只需要改文件名，不要改文件内容。

1. 把改好名的文件直接放进 SD 卡根目录的 `LUTS/` 文件夹（`LUT/` 也可以，大小写不限），不要放在子文件夹里。
2. 在 LUT 库按 MENU → 应用设置 → 导入 LUT，扫描后选择全部导入或单个导入。
3. 导入完成后选中即可拍摄。库里显示的名字来自文件内的 TITLE，可能和文件名不同。

适合使用面向普通照片的风格 LUT；Log 转换类 LUT 需要匹配的 Log 输入，直接套在普通照片上颜色会不对。

## 须知

- **取景显示相机原色，成片应用完整 LUT。** LUT 库右侧的参考图可在拍摄前比较色彩，拍后回看和相册可查看成片。
- 每张照片在机内处理几秒钟，时间取决于机身和 SD 卡速度，适合一张一张拍，不适合连拍。
- “＋原片”保存的是未套 LUT 的 JPEG；要 RAW 请选“＋RAW”。
- 目前只做照片，不支持视频 LUT。
- 正常拍摄不需要“测试连接”、ADB 或 Wi-Fi，这些只用于开发。

## 反馈问题

出现异常时，在应用里选 **MENU → 导出诊断日志**，SD 卡上会生成 `SONYLUT/DIAG/REPORT.ZIP`。请把它和下面这些信息一起发到 [Issues](https://github.com/EnglandLobster/sony-lut-camera/issues)：

- 机型、固件版本、应用版本
- 出问题前做了什么、停在哪个画面

日志不包含照片和 LUT 内容，也不会自动上传。详见[诊断日志说明](docs/DIAGNOSTICS.md)。

## 版本动态

**v0.12.3-beta.6**（预发行测试版）

- **原色取景，半按直接对焦。** 拍摄页改用相机原色，进取景无需等 LUT 拟合，半按时色彩保持一致，省去旧版约 0.5 秒的额外对焦起步等待。安装包也更小。LUT 库首页仍可看参考图，拍后照常显影、回看和浏览相册。
- **对焦框更清楚，操作更直接。** 「中间」和「自由点」待机常驻白框，半按合焦变绿，支持 16:9、网格和纯净画面。对焦区域按镜头传感器自动分组，修复部分机身切换「广域／区」时被相机拒绝的问题。多拨轮机身在自由点下按中央 OK 键即可移动对焦点，操作和索尼「对焦标准」一致，半按即保存并对焦。
- **曝光补偿更顺手。** P／A／S 和 M＋ISO AUTO 下，按 ↓ 或 Fn 就选中拍摄设置首行「曝光补偿」。拨轮即时更新读数，连转后合并写入相机，仍支持带刻度的实体 EV 转盘。
- 包含 beta.1–beta.5 的全部更新。可从 v0.12.2 或本系列任意较早测试版直接覆盖升级，保留导入的 LUT 和照片。

**v0.12.3-beta.5**（预发行测试版）

- **取景时按 `MENU` 更快回到 LUT 库，退出和取景切换也更快。** 短按后立即显示「正在返回 LUT 库…」。修复了直通快门停止回调被同一线程的等待卡住、白等约 1 秒的问题，适用于 A7R II、A7 II、A7S II、A6300 等机身。退出时跳过未改动的设置，并合并可一起恢复的相机参数。
- 包含 beta.1–beta.4 的照片规格（画幅比例、L／M／S 像素、JPEG 画质，相机硬件可在调色前缩放）、自定义白平衡色温（K 值）、实体 EV 转盘、`Fn` 快捷设置，以及 LUT 导入、参考图和相册提速。可从 v0.12.2 或本系列任意较早测试版直接覆盖升级，保留已导入的 LUT 和照片。

**v0.12.3-beta.4**（预发行测试版）

- **新增「照片规格」**。在 LUT 库按 MENU → 应用设置 → 照片规格，按机身支持的档位选择画幅比例、L／M／S 像素尺寸和 JPEG 画质。
- **更快拍下一张**。相机会在套用 3D LUT 前按需用硬件缩放和裁切，拍后回看和直方图也更快。A7R II（42 MP）实测，M 档的 3D LUT 调色约 0.9–1.4 秒，连续拍摄时从按下快门到可再拍约 3.5–4.9 秒。
- 包含 beta.1–beta.3 的自定义白平衡色温、实体 EV 转盘、Fn 快捷设置，以及 LUT 导入、参考图和相册加载提速。可从 v0.12.2 或 v0.12.3-beta.3 直接覆盖升级，保留导入的 LUT 和照片。

**v0.12.3-beta.3**（预发行测试版）

- 模拟器基准中，`.cube` 导入提速约 3.5–5.3 倍，首页 LUT 参考图渲染提速约 3.4 倍，相册打开提速约 1.4 倍。测试样本的成片像素逐字节一致。
- 包含前两版的自定义白平衡色温、实体 EV 转盘、`Fn` 拍摄设置和无实体模式转盘识别，可从 v0.12.2 直接覆盖升级。

**v0.12.3-beta.2**（预发行测试版）

- 带实体曝光补偿转盘的机身可直接拧转盘调 EV，归零后可用软件调节。取景时按 `Fn` 打开拍摄设置。
- 改进 A5000／A5100 等机身的模式转盘识别，无实体转盘时显示 P/A/S/M 菜单。感谢 [@yangwenbo99](https://github.com/yangwenbo99)（[PR #13](https://github.com/EnglandLobster/sony-lut-camera/pull/13)）。
- 包含 beta.1 的自定义白平衡色温调节，可从 v0.12.2 直接覆盖升级。

**v0.12.3-beta.1**（预发行测试版）

- **自定义白平衡色温**。取景时打开白平衡列表，选中「色温」后按 →，用上下键或拨轮以 100K 一档调整（常见范围 2500K–9900K）。再按 → 可微调 A-B／G-M 偏移，取景右上角会显示当前值，如 `5500K A1 G1`。
- 数值随按键即时更新，停手后自动合并写入相机。退出时恢复相机原来的色温，异常中断后在下次进入时自动尝试恢复。机身不支持自定义色温时，列表会自动隐藏这一项。

**v0.12.2**

- 三栏 LUT 库、分组收藏、导入提速和界面动效。取景新增实时直方图、白平衡偏移、测光与自动 ISO 设置。
- 默认采用「拍摄底色：标准」，支持按硬件能力使用电动变焦和回放放大。换卡或格式化后自动重开 LUT 库。
- 回撤 beta.4–beta.6 的 NEX 实验性快门改动。欢迎持有 NEX-5R／5T／6 的开发者提交 PR 推进实机兼容。

**v0.12.1-beta.3**（预发行测试版）

- 修复 NEX-5R／5T／6 的画质设置启动错误（#9）。机身缺少画质列表时使用当前档位。
- 新增「拍摄底色」标准／跟随相机选项和原生风格恢复，支持 PP 的机型首次进入拍摄时显示提示。

**v0.12.1-beta.2**（预发行测试版）

- 修复：退回原生相机格式化存储卡或换卡后再打开应用，选 LUT 报「操作未完成」「CHOICE.TMP (No such file or directory)」。现在应用发现卡变了会自动重新打开 LUT 库并恢复内置 LUT。
- 电动变焦机身（PR #16）：RX100、RX10、HX 等内置变焦镜头的控制环交还相机；有变焦拨杆的机身在取景页用拨杆变焦；电动变焦镜头变焦时显示 35mm 等效焦距（按机型的传感器尺寸换算）。
- 相册放大：有变焦拨杆的机身用拨杆；α7 全系、A6000／A6300／A6500、NEX-6、RX1R II 用 AEL 或 AF/MF 键 200%／300%／400% 逐级放大。

**v0.12.1-beta.1**（预发行测试版）

- LUT 库首页改为三栏（分组｜LUT｜参考图）：← 进分组栏，→ 打开当前 LUT 的选项（收藏，导入项还可删除），MENU 改为「应用设置」，相册用播放键。
- 新增 LUT 分组（常用、收藏、胶片、仿机型、自定义）、白平衡偏移（A-B / G-M）、亮度直方图、测光模式与 ISO AUTO 上下限／最低快门。
- ISO、白平衡列表按键即时响应；「全部导入」跳过已导入的文件（PR #15）；首页和拍摄页加入可关闭的界面动效；安装包小约 0.85 MB。

**v0.12.0**

- 新增删除键（垃圾桶）一键退出：在拍摄页或 LUT 库按一下，安全退出回到索尼原生拍摄（PR #12）。
- 修复拍摄失败后相机卡死、只能拔电池：出错时已显影的照片按未调色补存，相机正常放开；提示改为「拍摄未完成」并说明存下了什么。
- 修复 A7R 等老机身久不开机后第一张停在「正在核验照片保存」。
- 没有保存完成通知的老机身不再为核验卡住：出成片后就能拍下一张，认不出的照片 4 秒后交给相机。

**v0.11.1**

- 保存方式三选一：仅成片（默认，出片更快）、＋原片、＋RAW。
- 有保存完成通知的机型（如 A6300、A6500）出成片后马上能拍下一张，写卡在后台完成。
- 拍摄时按播放键，相册直接盖在取景上；相册里可以删除照片。
- 修复：光圈环机身（如 RX1R II）按 MENU 要等 7–8 秒；拍摄页相册删除卡死；A7、A7R、A6000 等删掉最新一张后再拍停在「正在核验照片保存」；关机再开提示「拍摄会话意外结束」；全画幅机身开 APS-C 画幅一拍就「拍摄未完成」。

**v0.11.0**

- 新增取景网格线：下键打开设置 →「网格线」。
- 半按合焦每次都显示绿框，不再有时只亮左下角绿点。
- 包含 v0.10.1 测试版的修复：成片提速；在应用里待机或关机后相机设置被还原；退出后原生相机按快门不拍；在应用里调的光圈、快门等退出后不恢复。

**v0.10.0**

- 新增手动曝光：档位跟随机身 P/A/S/M 转盘，拨轮按档位调光圈、快门、曝光补偿。
- 新增 ISO（→）、白平衡（←）列表和对焦设置（↓）：移动对焦点、对焦区域、人脸优先。
- 半按合焦后对焦框或合焦区域变绿，左下角亮绿点。
- 档位、ISO、白平衡和对焦设置会记住；退出应用后相机恢复原来的设置。
- 取景时左右键不再调曝光补偿，改用拨轮。

**v0.9.1**

- 新增删除自己导入的 LUT：LUT 库选中后按 MENU → 更多 → 删除当前 LUT。
- 修复导入不同 LUT 后名称全都一样（例如都显示「Generated by Resolve」）。
- 应用包名改为 `io.github.englandlobster.lutcamera`：安装后新版不会覆盖旧版，需要删除旧版，见[发行说明](docs/RELEASE.md)。

**v0.9.0-beta.9**（预发行测试版）

- 修复 A6000 等旧机型在相机回放里删掉最新照片后，回到应用拍第一张仍停在“正在核验照片保存”的问题（[#7](https://github.com/EnglandLobster/sony-lut-camera/pull/7)）。

**v0.9.0-beta.8**

- 修复 A6000 等旧机型在照片索引与卡上文件不一致时，仍停在“正在核验照片保存”的问题（[#6](https://github.com/EnglandLobster/sony-lut-camera/pull/6)）。
- 修复拍完立刻导出诊断日志时，第一次总是失败的问题（[#3](https://github.com/EnglandLobster/sony-lut-camera/issues/3)）。
- 补充 LUT 文件名必须符合 DOS 8.3 的说明。

历史版本见 [CHANGELOG](CHANGELOG.md) 和[发行记录](docs/RELEASE.md)。

## 开发

原始代码采用 GPL-3.0-only。已验证的构建主机为 macOS 和 Linux x86_64，需要 JDK 17、Android SDK 36 和 NDK r16b；外部依赖由脚本按固定版本获取。

```sh
python3 scripts/bootstrap_dependencies.py
bash scripts/build_host.sh
python3 scripts/test_offline.py
bash scripts/test_product_ui.sh
bash scripts/build_android.sh --release
```

[构建说明](docs/BUILD.md) · [架构](docs/ARCHITECTURE.md) · [页面与操作规则](PRODUCT_UI.md) · [当前状态](docs/STATUS.md) · [贡献规范](AGENTS.md)

| 目录 | 内容 |
| --- | --- |
| `android/` | 产品页面、拍摄、预览、存储与 Sony 接口（`app`、`capture`、`storage`、`ui`、`platform`） |
| `native/` | C++ 完整 LUT、UYVY、JPEG 与缓存 |
| `android-assets/` | 预装 LUT、参考缩略图、字体及来源说明 |
| `android-tests/`、`scripts/` | 测试、构建与维护脚本 |
| `android/diagnostics/`、`native/probes/` | 开发诊断，发行 APK 不包含 |
| `dev-connect/` | 可选的开发连接工具，拍摄不依赖它 |
| `docs/` | 用户指南、构建、架构、机型适配与发行记录 |

## 许可与致谢

本项目原始代码以 [GPL-3.0](LICENSE) 发布；预装 LUT、字体、照片和外部配置分别遵循[资源许可说明](ASSET_LICENSES.md)与[第三方清单](THIRD_PARTY_NOTICES.md)。

感谢 [OpenMemories](https://github.com/ma1co/OpenMemories-Framework)、[Sony-PMCA-RE](https://github.com/ma1co/Sony-PMCA-RE) 和 [libjpeg-turbo](https://libjpeg-turbo.org/)。感谢 latteye 修复 API10 显影动画崩溃（[#2](https://github.com/EnglandLobster/sony-lut-camera/pull/2)），以及 luwei15 用 A6000 真机定位并修复保存确认与日志导出问题（[#5](https://github.com/EnglandLobster/sony-lut-camera/pull/5)、[#6](https://github.com/EnglandLobster/sony-lut-camera/pull/6)）。

本项目是第三方应用，与 Sony 无关。
