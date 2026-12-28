# 仓库说明

## 这份文件的定位

本文件记录仓库结构、构建方法、所有者明确做过的决定，以及在真机上观察到的事实。

2026-11-15 之前的版本里有大量“必须／禁止”式的拍摄、保存、恢复细则。那些是 AI 助手自己写的，所有者没有提出过，已全部删除。代码、测试和 `docs/` 里仍有按那些细则实现的行为，见下方“当前实现”。它们是现状，不是要求：有证据或有明显收益时可以改，改的时候同步更新测试和文档。

不要再往这里添加所有者没说过的限制。工程上的顾虑写成“观察到什么、代价多大”，由所有者决定取舍。

## 范围与结构

本仓库是 Sony PMCA 相机上的 LUT Camera，以及可选的测试连接工具。改动行为前先读 `README.md`、`PRODUCT_UI.md`、`docs/STATUS.md`、`docs/ARCHITECTURE.md`。本地的 `HANDOFF.md` 和 `results/` 不入库。

- Java 在 `android/{app,capture,preview,storage,ui,platform,diagnostics}/`，所有类同属一个包。
- C++/JNI 在 `native/`，Java 测试在 `android-tests/`，资源在 `android-assets/` 和 `android-res/`。
- 测试连接工具在 `dev-connect/`。
- `PreJpegProbeActivity` 名字像探针，实际是正式拍摄流程的基类。
- 机型支持资料在 `docs/compatibility/`，内存映射的来源记录在 `config/capture-maps.json`，日志导出的说明在 `docs/DIAGNOSTICS.md`。

工作区里的规范位置是 `apps/sony-pmca/lut-camera/`。仓库单独克隆到别处也要能构建，所以不通过相对路径引用同级应用或参考仓库。

## 构建与测试

依赖和工具链见 `docs/BUILD.md`。在仓库根目录运行：

```sh
python3 scripts/bootstrap_dependencies.py --check
bash scripts/build_host.sh
python3 scripts/test_offline.py
bash scripts/test_product_ui.sh
bash scripts/test_lut_cache.sh
bash scripts/test_preview_fit.sh
bash scripts/build_android.sh
```

相机运行环境是 Java 7 / API 10，native 用 C++11。改了拍摄流程跑 `scripts/test_capture_pipeline.sh`，改了映射、缓存或画幅跑 `scripts/test_capture_compatibility.sh`。测试素材用数学生成的图，不用用户的照片或 LUT。

汇报结果时分清主机测试、构建、上机和实拍四种，不把前一种说成后一种。

## 所有者的决定

- 默认一次快门只保存调色成片；LUT 库 → MENU（应用设置）→ 保存方式 可选「＋原片」（另存未调色 JPEG，两个独立保存）或「＋RAW」（显影时打开 RAW 文件保存，唯一一次成片保存同时写出同编号 ARW）。2026-11-20 所有者决定：用户主要用直出；ARW 和原片都不额外回读核验，等用户反馈。此前的决定是每次都存两个文件。成片用完整 LUT 处理全尺寸图像，取景预览是近似。
- 成片速度是产品指标。2026-11-15：多机型上 10 多秒不符合预期，A6300 是 4 秒左右。
- 自有代码 GPL-3.0-only。素材授权另记在 `ASSET_LICENSES.md` 和 `THIRD_PARTY_NOTICES.md`。
- 包名从 v0.9.1 起是 `io.github.englandlobster.lutcamera`，测试连接工具保持 `io.github.englandlobster.sonydevconnect`。
- 所有者明确要求发布某个版本时，就把这次发布做完：构建并校验发布包，发布 GitHub Release 及 APK、源码包、校验和，确认公开下载可用，更新下载和安装链接。不需要逐步再次确认。没有所有者指示不撤下已发布的版本。
- 小红书宣传材料（`docs/promo/` 等）留在本地，不入库。
- 2026-11-27：核验照片保存不应该卡住用户（所有者问“为什么要去核验它”，同意按此修改）。没有保存完成回调的老机身，仅成片／＋RAW 也在保存调用返回后放行下一张；认不出文件就交给相机，不再等到关机。「＋原片」同样不能无限等（所有者同日「都修理掉」）：原片、成片到点交出。有回调的机型不变。2026-11-28：交出时限由 10 秒改为 4 秒（A6300 测试中「＋原片」两个文件都认不出时一张要 25 秒，所有者认为不可接受）。

## 日常做法

- 维护者（EnglandLobster 本人及代为提交的助手）提交前把仓库本地的 `user.name` 设为 `EnglandLobster`，`user.email` 设为 `93986837+EnglandLobster@users.noreply.github.com`，`core.hooksPath` 设为 `.githooks`，并运行 `python3 scripts/check_git_identity.py`。这个身份只给维护者用：外部贡献者请用自己的 GitHub 用户名和自己的 noreply 邮箱（`<id>+<用户名>@users.noreply.github.com`），否则提交会被算到维护者名下。合并外部 PR 时保留原作者的提交（如 PR #15 的 `3775543`），不要改写作者。
- 提交信息用 `fix(preview): …` 这类聚焦的写法。
- SDK、APK、日志、用户照片、用户的 LUT 收藏、凭据和签名文件不入库。
- 不清空 `out/`：`out/test.keystore` 是已安装应用的签名身份，丢了用户就得卸载重装。
- 对外分发用 `build_android.sh --release`，不用默认的调试包。说明哪个 APK 上过机。
- 往相机装包前，先退出拍摄页，让测试连接工具在前台。
- 可能损坏相机或丢失用户照片的操作（例如改固件）先问所有者。

## 真机观察

这些是事实记录，括号里是来源。新的观察按同样方式补充。

- Android 的 `Build.MODEL` 在多数机身上是 `ScalarA`，真实型号要读 Sony 的 `PROP_MODEL_NAME`（用户日志的会话头）。
- 内存映射随平台、像素数和修订号不同，取自相机固件里对应的文件；A6300 用 `MAP24R1`（`config/capture-maps.json`）。
- 有的机身保存完成时会回调文件名，例如 A6300 2.01、A6500 1.05。有的没有，例如 A7 3.20，目前靠预测下一个 DCF 文件名确认（2026-11 用户日志）。
- 完成回调里的整数是回执编号，不是状态码，会出现 0 以外的值（A6300 连拍日志、A6500 日志）。
- 一次声明保存两个文件时，相机可能在两个文件都写完后才更新索引（A6000，issue #4）。
- Sony 的存储卡文件系统不允许读一个正在被写入的文件，会报 EBUSY（issue #3）。
- 第一次保存前 `DCIM` 可能不存在，相机会自己创建（rc.8）。
- 从卡上读文件约 5 MB/s。整文件校验一张 10 MB 的 JPEG 约 2 秒，20 MB 以上约 4.5 秒（A6500 issue #8、A7 的 NAS 报告，2026-11-15 分析）。
- A6300 写出的 JPEG：主图之后附一张预览图，再用 0 补齐到 32768 字节的整数倍；最后的非零字节是 EOI（本地 14 张实拍文件）。其他机身的文件尾没有样本。
- Sony 自家拍摄应用在离开检视状态时调用 `cancelAutoPictureReview()`，检视时间对应相机参数 `auto-review-time`（`vendor/sony-picture-effect-plus` 里的 `AutoReviewState`、`ShootingExecutor`）。
- A6300 2.01 上验证过两件事：`storeImage` 返回后编码器不再读源图像，所以 LUT 可以和原片保存同时进行；完成回调到达时文件已写完。
- A7R II 4.01：朋友的专版（`references/sony/a7r2-film-camera`，从本仓库 beta.5 分出）正式拍摄一直是“保存调用返回即开始 LUT + 回调后只核对文件头”，不分机型判断；所有者 2026-11-16 转述其用户反馈没有问题。这是实际使用的证据，不是逐像素核对。
- 其他有回调的机身（A6500、RX1R II 等）与上面两台同代、同一套保存接口，重叠是按这两台推广的，没有各自验证。
- A7 3.20 上，重新应用取景预览的调用总是在成片保存调用返回后 9.8–10.0 秒才完成，与文件大小无关（同一用户 11 张，NAS 报告，2026-11-15）。原因未查明；一个待验证的猜测是相机自己的“自动检视”时间。v0.10.1-beta.1 曾在会话内把它关掉，但没有收到 A7 的回传日志，这个等待是否消失未知。A6300 上没有这个固定等待。
- 自动检视与取景恢复的先后（A6300 2.01，2026-11-16，同为 M 档 ISO 800）：用 `CameraEx.AutoPictureReviewControl` 把检视时间设为 0 时，相机在快门后 0.10–0.18 秒就发出取景恢复通知，早于显影和两次保存（7 张）；保持相机原来的 2 秒时，相机自己的通知不早于快门后约 5 秒，在成片保存调用返回之后（6 张）。两种情况下显影耗时（961–984 ms）和存完用时没有差别。
- 自动检视开着时，A6500 1.05（issue #8，0.9.0-beta.9）和 A7 II 4.01（NAS `298007`，0.10.0）上，相机自己的取景恢复通知都在成片保存调用返回后约 1.8 秒。
- v0.10.1-beta.1 的两份问题报告（NAS，2026-11-16，原件在 `results/beta1-field-reports-20261116/`）：A7 II 4.01 按快门后显示“拍摄未完成”，存储卡灯常亮，电源开关无效，只能拔电池，共 4 次，后 2 次已装回 0.10.0；这台相机此前用 0.10.0 有多次正常拍摄的日志。A6500 1.06 拍照后一待机就显示“正在修复数据”，电源开关无效，每次待机都出现；没有说明 0.10.0 上是否也这样。出问题的拍摄都没有留下日志（A7 II 存储卡上对应的日志文件是 0 字节，A6500 没有附应用日志），原因没有确定。后来同一位 A7 II 用户（NAS「298007」）查明：只在打开 APS-C 画幅或装 APS-C 镜头（索尼 16-50）时发生，关闭就正常，见下一条。
- ILCE-7M2 4.01 在 APS-C 画幅下：`picture-size` 仍读回 6000×4000，显影输出是 3936×2624（canvas 4016×2624，memory-size 48 MiB），这个尺寸在 `picture-size-values` 里。0.11.1-beta.3 以前应用的尺寸检查在这里抛出 `capture geometry changed` 中止拍摄；中止时直通快门停止没有确认（`shutter_handback direct_shutter_was_running=true stopped=false`），相机带着快门锁被释放。用户随后看到原生相册黑屏、关机再开黑屏，只能拔电池；0.10.x 时还有存储卡灯常亮、电源开关无效（NAS「298007」，2026-11-16、11-17、11-23，原件在 `results/298007-field-report-20261123/`）。拔电池是哪一步造成的没有确定。A6300 2.01 的参数里有 `apsc-mode=on`、`apsc-mode-supported=false`（2026-11-24）。
- A7R（初代）1.01：用户（昵称“饿棍”）反馈进入拍摄模式后假死，所有按键无效，镜头有对焦动作但没有合焦提示，快门不释放，电源开关无效，只能拔电池；把机身固件升级到 3.02 后问题消失（所有者 2026-11-17 转述，应用版本未说明，没有日志）。由此判断是旧固件的问题，具体原因没有查。
- RX100 V（DSC-RX100M5，v0.11.1 用户反馈，2026-12-01，没有日志）：镜头控制环在相机菜单里设为变焦；在应用的取景页转动它时光圈和焦距同时变化，变焦拨杆在应用里无效。
- RX100 V（DSC-RX100M5，2026-12-02，贡献者 cheicro 用 PR #16 的 v0.11.2-beta.2 测试包实测，没有附日志）：环交给相机后只变焦，光圈读数不再被应用改动；后拨轮调光圈/快门；变焦拨杆按住 610/611 变焦、645 停止，轻拨也有响应。
- RX100 V（DSC-RX100M5，2026-12-02，贡献者 cheicro 用 PR #16 的 v0.11.2-beta.3 测试包实测）：`CameraEx$FocalLengthChangeListener` 报的是实际焦距 ×10（广角 88、长焦 257，即 8.8–25.7mm），不是 35mm 等效值；`LensInfo.FocalLength` 与它同一单位。
- A6300 2.01 装 Sony 16-50 PZ 套头：参数里一直是 `max-zoom-speed=8`、`focal-length-notify-supported=true`、`zoom-supported=false`（`results/a6300-settings-20261101` 等 8 个目录共 109 处，2026-12-03 PR #16 评审时统计）。所以 `getMaxZoomSpeed()>0` 不代表机身有变焦拨杆。镜头拨杆是否向应用发 610/611 没有测过。
- 光圈快门的存放和读回（A6300 2.01，2026-11-19 探测程序，Sony 16-50 套头）：A 与 M 共用一个手动光圈，S 与 M 共用一个手动快门，切到 P 再回来不变；P 档的光圈和快门、A 档的快门、S 档的光圈是测光值。单档增减后 120–340 ms 读回才变。写 `scene-mode` 后档位立即读回，光圈快门要再过 100–355 ms 才一起变成新档位的值，之前读到的是上一个档位的值（11-12 的会话日志里也有这种过时读数）。释放 CameraSequence 之后单档增减仍然有效。
- “拍摄未完成”只在抛出异常且当时没有保存在等待确认时显示；保存等待中的问题显示的是“正在核验照片保存”（`PreJpegProbeActivity.failure`）。
- 显影之后出错、本次拍摄声明的记录（`RECORD_COUNT`）没有存满时，按 MENU 退出会永远卡在 `CameraEx.release`：mediaserver 停在 `CameraHardwareDiadem::release → SDComIPC::sendSync`，主固件不回复，只能断电（A6300 2.01，2026-11-29，用测试开关 `--es store_test fail_after_develop` 在「＋原片」下复现，Java 和 native 栈在 `results/fail-after-develop-20261129/`）。NAS「俯瞰风景」（ILCE-7RM2 4.00，0.11.0）和「298007」（ILCE-7M2 4.01）在 APS-C 下拍摄失败后要拔电池，日志都停在 `release_begin CameraEx`。现在出错时把手上已显影的图像原样补存进缺的记录（`completeDeclaredRecords`，日志 `failure_record_stored`）；A6300 上「＋RAW」补 1 条、「＋原片」补 2 条后退出都约 0.1 秒释放完。显影之前出错（RAW 已到、还没显影）没有补存，也没有测过会不会卡。
- 固件提示“未正确完成写入存储卡。要修复数据吗？”之后是“正在修复数据。请稍候...”，取消时提示不修复可能无法正常记录或播放（A7 3.20 字符串表 `string_simplifiedchinese.uxc`）。
- 待机、关机与日志文件（A6300 2.01，2026-11-14 与 2026-11-17，记录在 `results/power-off-backup-20261114/`，以及相机 `/tmp/PW2_T1`–`T4`）：
  - 相机待机或关机时先把内存盘 `/data/data`、`/data/system` 备份到闪存。有进程开着这两处或存储卡上的文件时，备份失败，相机改为冷启动，并从上一次成功的备份恢复。
  - 冷启动的后果：
    - 上次备份后改过的相机设置被还原，包括 C2 分配和省电开始时间（10 秒变回 30 分钟）。
    - 应用的私有目录被清空。
    - 存储卡上当时开着的日志变成 0 字节。
  - 两种触发方式的表现不同：
    - 按电源关机：直接关掉。
    - 自动待机：电源开关仍在 ON，黑屏约 10 秒后自己亮起，回到原生取景。
  - 0.10.1-beta.1 及以前的版本，LUT 库进程和拍摄进程在内存盘和存储卡上开着的只有各自的日志文件（`/proc/<pid>/fd` 实测）。
  - 从拍摄页退回原生相机后，LUT 库进程不会退出，会继续开着它的日志。
  - 三次冷启动前拍的照片都完整，没有出现修复数据的提示。
  - 测试连接开着时待机也会冷启动，因为助手的 adbd 占着 `/android/data`。
- 自动待机时，相机先暂停当前页面，约 1.7 秒后向各进程发出 `com.android.server.SyncAndroidService.SUSPEND`。唤醒时，应用没有收到 `RESUME`，也没有收到屏幕开关的广播。`Settings.getAutoPowerOffTime()` 平时返回以秒计的设置值（10、1800），在 SUSPEND 时返回 0（A6300 2.01，2026-11-17）。
- 自动待机会让拍摄页暂停并关闭会话。唤醒后相机打开的是 LUT 库，暂停的拍摄页没有被销毁，所以拍摄进程留在后台（A6300 2.01，2026-11-17）。
- 带着快门锁（`CameraSequence.setReleaseLock(true)`）释放相机后，原生相机半按能对焦、全按不拍照，菜单和参数调整正常，关机再开机才恢复。0.10.1-beta.2 在 LUT 色彩取景里拍一张后按 MENU 退出即可复现，日志里释放前的状态是 `direct_shutter=false native_lock=true`（A6300 2.01，2026-11-17；RX1R II 等几位用户反馈同样的现象）。Sony 自带拍摄程序释放前先停直通快门并等回调，快门锁保持打开（`vendor/sony-picture-effect-plus` 的 `SpinalExecutor`、`ImagingAdapterImpl`）。
- 全按快门的按键事件会排在恢复原色取景之后才被处理（A6300 2.01，2026-11-16）。按下和松开都发生在相机解锁快门之前的 5 次全按（事件时间戳比处理时刻早 0.36–1.08 秒），相机都没有释放快门，也没有任何回调；按住到解锁之后的，相机正常释放或回调“已取消”。

- 应用开着相机时（`CameraEx` 已打开），Sony 的缩略图接口 `AvindexGraphics.getScreenNail` 总是返回空，StillPlayHAL 报 `errCd 0x1004`；同时查照片索引、`getImageInfo` 正常。实验了三种状态都失败：刚打开相机、还没注册 RAW 序列和内存映射；序列注册后取景在运行；取景停掉后（A6300 2.01，2026-11-22，`exp/screen-nail`）。没测过“取景停掉且没有序列”的组合。照片文件里自带 MPF 大缩略图（1616×1080，约 300–500 KB，紧跟主图之后），直接读文件不受影响，读约 0.1–0.17 秒、解码约 0.35–0.6 秒。
- 应用开着相机时调用 `AvindexStore.Images.Media.deleteImage`：ILCE-7M2 4.01 上一直不返回，界面停在「正在删除」，用户只能重启；拍摄页被暂停、释放 `CameraEx` 后约 0.3 秒才返回成功（issue #11，v0.11.1-beta.2 日志：958.7 s 暂停、961.5 s 释放完、961.8 s 删除返回）。暂停的起因日志里看不出来（没有 SUSPEND）。ILCE-7R 3.20 上同样，两次都是用户拨电源开关才脱身：beta.2 141.6 s 释放完、141.8 s 删除返回、142.1 s SUSPEND；beta.3 480.6 s 释放完、480.7 s 删除返回、481.0 s SUSPEND（NAS「a7r1」，2026-11-23，原件在 `results/a7r1-field-report-20261123/`）。ILCE-7M2 4.01 另一位用户（NAS「298007」，beta.3，原件在 `results/298007-field-report-20261123/`）三次删除也都是拍摄页暂停、相机释放时才返回（暂停 → 删除返回：158.3 → 160.3 s；265.9 → 267.7 s；642.5 → 644.6 s，这次从第一次点删除到暂停约 2.6 分钟）；其中两次第一次删除时，按 DCF 编号查索引得到 2 条记录，被应用拒绝，同一张再删一次只查到 1 条。那几次进相册时，相册里的照片只有 1 张进了索引（2 张、3 张中）。现在的做法（先释放相机，再到不带相机的相册里删）2026-11-24 在 A6300 2.01 上走通：确认删除到相机释放完约 2.0 s，不带相机的相册列出后删除（查询 76 ms、删除 471 ms，同编号 ARW 一起删掉），共约 4.2 s；删完停在上一张，半按（adb 注入的按键）约 5 s 回到可拍。没有在 A6300 上试过相机开着时删除会不会卡。
- ILCE-7R 3.20 没有保存完成回调，照片索引不会在会话内发布应用存的照片（成片保存 15 秒后相册里 6 张只有 5 张进了索引）。保存前查到的索引最新一条常常在卡上找不到文件，相机把新照片写成这一条本身的编号：最新一条 4087（卡上最大 4086）写出 4087，最新一条 4089（卡上最大 4088）写出 4089。在相册删掉刚拍的 4089 后，最新一条变成 4090、卡上最大 4088，这次保存 70 秒内 4089、4091 和下一文件夹的候选都没出现，用户说照片存好了，文件名没有确认（同上报告）。最新一条为什么领先卡上文件，原因未查明。A6000 3.21 在同样情况下写的是这一条的前一号（PR #7）。
- ILCE-7R 3.20 关机（拨电源开关，开机编号不变）再开机后回到的是暂停前的拍摄页，不像 A6300 自动待机那样打开 LUT 库；同时 LUT 库进程被重新启动（同上报告，beta.3：481.0 s SUSPEND，489.2 s 拍摄页恢复后结束，490.2 s LUT 库新进程）。
- 退回原生相机后格式化或换卡，再打开应用：Sony 恢复原来的 LUT 库页面（只 `onResume`），应用用格式化前缓存的列表进入拍摄时写 `SONYLUT/LIBRARY/CHOICE.TMP` 失败，提示「操作未完成」和原始路径（用户截图，2026-12-03 排查；A6300 2.01 日志里退出后重进仍是同一 pid、直接 `page_ready`）。现在 `LutLibrary` 记下 `FORMAT.INI` 的身份，`LibraryActivity.onResume` 发现不一致就重开 LUT 库（`library_reopen reason=card_changed`），写盘入口抛 `LibraryChangedException`，不再建空 `LIBRARY/`。API10 模拟器回归 `scripts/test_card_format_emulator.sh`；没有在相机上格式化验证。
- ILCE-7M2 4.01 的 C4（删除键）发键码 595，与 OpenMemories ScalarInput 的 `ISV_KEY_DELETE` 一致。关机再开机后打开应用，Sony 只把原来的 LUT 库页面恢复到前台，不重新创建（不调用 `onCreate`）（Tony Chen，PR #12，2026-11-23）。

## 当前实现（现状，不是要求）

- 镜头环和变焦拨杆（PR #16，2026-12-03 合入）：镜头环 `RING`（648/649）只在内置镜头机身（型号 `DSC-` 开头）报告有环时不进入应用的曝光映射，交给相机执行菜单分配的功能（`ZoomControl.cameraOwnsRing`）。变焦拨杆只在机身报告 `device.zoom.lever=1` 时接管；读不到这个属性（API10）时，仅 `getMaxZoomSpeed()>0` 的 `DSC-` 机身接管（`ZoomControl.leverBody`），E 口机身装 PZ 镜头不接管。接管时 610/611 按住调用 `CameraEx.startZoom`（0=tele、1=wide，速度取 `getMaxZoomSpeed()`），645 或松开时 `stopZoom`；轻拨至少运行 250 ms，最长 5 秒自动停；开面板、按其他键、打开相册和退出时停止；`stopZoom` 失败时保持“运行中”，下一次停止再试。变焦前先写入还在 250 ms 等待中的列表值。日志 `controls_ready zoom_lever=… max_zoom_speed=… power_zoom=… ring_owned=…`、`zoom_lever`、`zoom_stop`、`zoom_stop_failed`、`zoom_error`。只有贡献者在 RX100 V 上测过合入前的版本；合入时改过的门槛没有上机。
- 变焦显示（PR #16，2026-12-03 按 27 款机型分层）：镜头报告电动变焦（`getMaxZoomSpeed()>0`，`ZoomControl.gauge`）的机身都注册 `ZoomChangeListener`，不限接管拨杆的机身（A6300 + 16-50 PZ 也显示，镜头拨杆仍归相机；没有上机），`isSupportedFocalLengthNotify()` 为真时注册 `FocalLengthChangeListener`，`isSupportedLensInfo()` 为真时读 `LensInfo`（与 Sony 自带拍摄程序 `CameraSetting` 相同的门槛）。取景页右侧画竖条和焦距：竖条按原始焦距在 `LensInfo.FocalLength` 范围内的位置；数字按机型族换算 35mm 等效（`ZoomGauge.cropFor`：ILCE-7 与 RX1R II ×1.0 即镜头焦距、ILCE-5/ILCE-6/NEX ×1.5、RX100/RX10 ×2.727、HX/WX 用 24mm 等效 ÷ `LensInfo.wide` 反推），不在这些族里的显示实际焦距（带一位小数）。单位 0.1 mm 的依据：RX100 V 实测，以及 Sony Picture Effect+ 的 `ZoomBar` 对所有机身显示 `getFocalLength()/10`。停手 1.5 秒后消失，超过 4 秒也消失；列表、偏移格、设置提示、卡片动画期间和 DISP 纯净画面时不画。每次通知只重画焦距条自己的区域（`PhotoHud.zoomChanged`），焦距文字在通知时生成，绘制时不分配内存（API10 模拟器 `PhotoHudMotionTest` 验证）。
- 回放缩放（PR #16）：按键分层（2026-12-03）：有拨杆发 610/611 的机身用拨杆；否则 AEL 532 / AF-MF 533 / AF-MF·AEL 638（`UiKeyActions.magnify`）每按一下 200→300→400→100%，提示「再按放大  ● 恢复」；NEX-5R/5T 两种键都没有。这三个键码与 610/611/645、595 在 20 份固件的 `ScalarInput.odex` 里核对过数值（638、610/611/645、595 在 NEX 上没有），各机身实际发哪个码没有上机。相册里用变焦拨杆缩放，100% 是整图适配，上限 400%；轻拨一档 20%，按住 0.5 秒后每 0.05 秒一档；放大后方向键移动、中央键恢复 100%，翻页先回到 100%。第一次放大时读同一 JPEG 的 MPF 大预览，按 RGB_565 解码，长边上限 1920（解码只能减半，上限低于 1616 就退回 808×540 的导航副本），竖拍照片由 `SonyReviewView` 的矩阵按 EXIF 方向旋转，不再复制位图。放大期间导航缓存只留当前照片，不预读；解码前按 `maxMemory-(totalMemory-freeMemory)`（API10 再减外部位图字节）检查余量，留不出 4 MiB 就不升级（日志 `gallery_zoom_skipped`）。这次读取计入 `reading`，同一时间只有一个读取，`leave()` 总是等它结束；读失败不记住（刚拍的照片可能还在写），没有 MPF 预览才记住。回到 100% 时换回导航副本并释放大预览，恢复预读。API10 模拟器 `ReviewZoomMemoryTest`：24 MiB 堆、12 张竖拍照片逐张放大到 400% 并翻页，无 OOM、无泄漏。贡献者在 RX100 V 上测过合入前的版本（ARGB_8888、长边 2048）；合入时的内存改动没有上机。
- 保存后的文件确认：所有机身核对文件头尺寸和文件尾的结束标记，不再整文件回读；文件尾不是 Sony 的常规形式时退回整文件扫描（日志里 `complete_by=tail` 或 `scan`）。2026-11-16 改，主机和 API10 模拟器测试通过；同日 A6300 2.01 实拍 20 组，留有记录的 13 组（26 个文件）全部是 `complete_by=tail`。其他机身没有实拍记录。
- 有保存通知的机身也到点交出（2026-12-28 改，主机和模拟器测试，未上机）：调用返回 10 秒没有通知就交给相机，迟到的通知补写相册记录。`shutter_handback` 停止确认超时不再锁住 LUT 库；拍摄进程结束 8 秒后 `CAPTURE.PENDING` 失效。依据和未证实的部分见 `docs/compatibility/NAMED_STORE_HANDOFF.md`。
- 老机身排队与交出（2026-11-27 改，分支 `fix/new-folder-head`）：仅成片／＋RAW 在保存调用返回后放行下一张，后台按推算或索引认文件；返回 4 秒后（2026-11-28 由 10 秒缩短）仍认不出（找到的文件还在写时最多 25 秒）就交给相机，不写应用相册记录，日志 `store_handed_off`。交出后本次会话只靠推算确认。「＋原片」不排队，原片和成片到点交出，原片交出后照常调色并存成片（相册只记成片）。A6300 上用测试开关跑过仅成片／＋RAW 两种情况（2026-11-27，所有者按快门，记录在 `results/new-folder-head-20261127/`）。真机测试开关：用 `am start … LibraryActivity --es store_test legacy|unidentified` 打开 LUT 库，`legacy` 让有回调的机身按老机身方式确认，`unidentified` 让每张都交出，`no_receipt` 让有通知的机身收不到通知。
- LUT 与原片保存重叠：有保存完成回调的机身，原片的保存调用一返回就开始 LUT，不等文件确认。2026-11-16 起不再限 A6300。没有回调的老机身（A7、A7R、A6000 等）仍等原片文件确认后才开始 LUT，约多 0.3 秒；这类机身没有重叠的实机证据。
- 应用设置在卡上有副本 `SONYLUT/SETTINGS.INI`（`SettingsCopy`，2026-12-25）。A7R II 上实际恢复过一次：日志 `settings_copy action=restore`，保存方式和两个极速开关都回到用户最后的选择（2026-12-26）。起因：主人的 A7R II 每次重启后保存方式都变回＋RAW，相机的两份备份都是旧的。
- 每张成片交出、快门解锁后，结束相机对这一张的自动检视（`AutoReviewEnd`，2026-12-25）。A7R II 4.01 上 8 次请求都成功，调用 1–10 ms，极速抓拍从「可拍」到取景真正回来由约 1.5 s 缩短到 0.07–0.12 s；5 次在上一张写完前按下，都正常存好（2026-12-26，test4）。固件依据见 `docs/ARCHITECTURE.md`。
- 读写失败的文字由 `StorageFault` 统一判断：按异常里的路径分机身和存储卡，按 ENOSPC／EROFS／EACCES 分满了、只读和拒绝。写入失败的异常不带路径，写文件的地方用 `StorageFault.at` 补上；两边都有或都没有路径时，直接告诉用户分不清（2026-12-27）。A7R II 4.01 的 `/data/data` 是 891 KB 的内存盘，会先于存储卡写满（2026-12-26）。
- 不改动相机的“自动检视”设置。v0.10.1-beta.1 曾在进入拍摄时把它设为 0、退出时恢复，2026-11-16 去掉（见真机观察里的先后顺序和两份问题报告）。
- 全按快门后相机没有释放快门时撤回这次拍摄：按键松开后等“2 倍曝光时间 + 1 秒”仍没有快门回调，就回到取景并提示重新按下（`ShutterConfirmation`，日志 `shutter_not_released`）。曝光时间读不到或超过 30 秒时不撤回，仍由 25 秒超时处理。A6300 2.01 上 4 次未释放都在约 1.0 秒后恢复，同一会话 7 组正常拍摄不受影响。
- `CaptureStoreCompletion` 统一判定保存完成：先等保存调用返回，再按回调文件名、索引或预测的 DCF 文件名确认。
- `CaptureRecoveryFence` 在拍摄进程异常退出后阻止再次拍摄，直到相机重启。
- 超时只让界面脱离等待，不打断还在进行的保存调用。
- 画质选相机支持的最高档，界面显示实际选中的档位，退出时恢复原设置。
- 诊断日志是私有存储和存储卡上的定长日志，导出时不含照片、LUT 内容和凭据。
- 日志只写存储卡；存储卡写不进去时，才在私有目录留一个小日志，每类最多两个 8 KB 的文件。旧版本留在私有目录里的日志，在进程启动时删除。每个进程启动时记录省电设置和上一次会话的结束方式（`previous_session`）。还会记录 SUSPEND、各页面的暂停／停止／销毁；拍摄页附带门状态和保存是否未完成。2026-11-17 改，A6300 上确认能记录到。
- 日志不常开文件：事件先存在内存里，最多 1 秒或满 8 KB 时打开、追加、关闭一次；重要事件立即写入。另一个进程正在导出时文件打不开，事件会留到下次再写。2026-11-17 改。A6300 上，LUT 打开时内存盘和存储卡没有占用；在取景页自动待机变为正常挂起：开机编号不变，标记和省电设置保留，日志完整。
- 拍摄页发现自己进入的是之前留下的拍摄进程时：如果上一次会话已经释放相机和所有回执，就把这次进入交还 LUT 库重新打开，并结束旧进程，只自动重试一次（日志里 `stale_capture_process`、`capture_restart`）。上一次会话没有收尾时，提示关机再开机。A6300 上，待机唤醒后再选 LUT，约 1 秒进入新的拍摄进程，并正常拍摄保存。2026-11-17 改。

- 退出恢复光圈快门（2026-11-20 改）：只在读数跟上之后把光圈快门当作相机的手动值；退出时在能显示它们的档位里走回原值，必要时临时切到 M；转盘拨过档位也恢复。原生值和应用留下的值存在 `viewfinder_controls`，上次没恢复成的下次认出来再恢复。A6300 上验证过：A 档拨 3 格到 F4 后退出，走回 F5.6；会话中 `am force-stop` 结束应用，下次进入记录 `exposure_native_recovered [aperture=400->560]`，退出走回 F5.6，再进入时没有遗留记录。同日所有者用转盘 A→S，在 S 把快门从原生 1/250 调到 1/320 并改了 EV，再拨回 A 退出：S 档原生快门在读数跟上后记为 1/250；退出时临时切到 M，光圈走回 F5.6、快门走回 1/250，回到 A，读回一致。
- 光圈环（2026-11-23，NAS「雁南飞RX1R2」，RX1R II 1.00，v0.11.1-beta.1）：`incrementAperture`/`decrementAperture` 调用不报错，读数一直是环上的值。6 次退出每次都在 `exposure_walk aperture target=350 from=200 steps: + 200@600ms - 200@600ms stopped` 上花 5.4–5.6 秒，按 MENU 到回到 LUT 库 7.6 秒。日志里的 `@600ms` 只计等待，不计读参数：RX1R II 和 A6300 上读一次参数约 60–80 ms，所以 600 ms 的等待实际约 2.4 秒。现在两个方向都拧不动、本次会话也从没拧动过时记 `exposure_fixed`，把当前值当原生值（`ManualExposure.NotSteppable`）。还没有上 RX1R II 验证。
- 释放 CameraSequence 前交还快门（`handBackShutter`，日志 `shutter_handback`）：直通快门在运行就先停止并最多等 1 秒回调；确认停止后打开快门锁再释放。停止没有确认时保持锁定。A6300 上拍完退出、未拍退出两次都是 `release_unlocked=true wait_ms=5`，原生快门正常；直通快门仍在运行时退出的分支还没有上机走到。2026-11-17 改。
- 对焦模式与对焦放大（PR #27，2026-12-26 评审）：20 份固件都有 `PreviewMagnificationListener`、`setPreviewMagnification`、`stopPreviewMagnification`、`prv-mag-*`、`af-mode` 和 `dmf`。其中 17 份（NEX 之外）的 `libScalarDaemon` 只认档位 100／200、坐标 -1000..1000，倍率和位置都没变时不回调。档位是编号，不是倍率，真实倍率由回调给出。固件备份区里 `ui.mf.operation` 和 `ui.preview.magnification` 只有 HX60／HX60V 是 1，NEX 没有这两项。对焦模式拨盘、翻转屏取反、DMF 须半按、相位传感器不自动放大，都按 `vendor/sony-picture-effect-plus` 的 `FocusModeController`、`S1OnEEState`、`CameraSetting.startFocusMagnification` 实现。
- 删除键退出（PR #12）：键码 595（`UiKeyActions.exit`）。拍摄页走 MENU 的等写完路径，结果带 `exit_app`，LUT 库恢复后调用 `exitToCamera`，核验未完成时每 3 秒重试；拍摄页相册打开时不响应。日志 `exit_key`、`app_exit_requested`、`exit_from_capture`。

细节见 `docs/ARCHITECTURE.md` 和各测试脚本。
