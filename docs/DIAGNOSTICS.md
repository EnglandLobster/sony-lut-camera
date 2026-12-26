# 用户故障日志

从 **0.9.0-beta.6 / code106** 开始，普通发行包默认记录应用自己的诊断信息。无需调试连接、ADB、Root 或预先开启开关；不上传到服务器。

## 用户怎么提供日志

1. 出现问题后，记下屏幕现象和刚才的操作。如果应用退出，重新打开 LUT Camera。
2. 在 LUT 库按 **MENU → 导出诊断日志**。
3. 导出后仍停留在“更多”菜单原选项，上下键可继续翻页，MENU 返回 LUT 库。看到“日志包已导出”后，用读卡器从 SD 卡取出 **`SONYLUT/DIAG/REPORT.ZIP`**，连同复现步骤发给开发者。重复导出时，上一份保留为 `PREV.ZIP`。

如果应用连 LUT 库都打不开，错误提示页也有“导出诊断日志”入口。如果 SD 卡不可写，先解决写保护或空间问题再导出；机身内的最近记录会一并打包。无法再打开应用时，可以直接提供 SD 卡上的 `SONYLUT/DIAG/LOGS/` 文件夹。

日志不打包照片、LUT 文件、系统 logcat 或网络凭据，也不含序列号（应用只在机内用它算出设置副本的段名，见 `docs/ARCHITECTURE.md`）。异常文本可能包含文件名，发送前可解压查看。

## 记录范围

- 应用版本、机型、Sony 固件/平台、Android/API/ABI、堆上限、可用存储；未提供的 Sony 属性明确标为 unavailable。
- 每个进程的随机会话号、启动标识、时间与单调时钟。相机日期未设置时按同一启动内的 uptime 排序。
- 菜单与生命周期、所选 LUT 的内容摘要和阶数、拟合、相机打开、参数能力、HDR/格式/画质/尺寸、预览与内存布局。
- 拍摄、显影、完整 LUT 计算、保存通知、下一张待拍、参数恢复、正常退出。`prepare`、`lut_begin` 带 `grading_mode=fast|lossless` 与 `quick_capture=quick|standard`（`armed` 与 `next_ready` 亦记 `quick_capture`；开启极速抓拍跳过回看缓冲时记 `review_buffers_skipped reason=quick_capture`，保存返回后直接恢复取景记 `quick_capture_rearm`）；`next_ready` 之后，取景真正回来时记 `live_view_returned`（`source=camera_notice` 为收到相机通知，`half_press_timeout`／`limit`／`no_signal_on_this_body` 为没有通知时的回退；`since_ready_ms` 是比 `next_ready` 晚多少）；打开相机时记 `auto_review_end available=true|false`，每张结束检视的请求记 `auto_review_cancel`（`sent`、`call_ms` 为调用耗时、`since_request_ms` 距应用请求取景、`writing` 当时是否还在写卡），没有这条说明取景已经回来或正在退出；LUT 库切换「极速调色」／「极速抓拍」时在 UI 日志分别记 `grading_mode value=fast|lossless`、`quick_capture value=quick|standard`。`lut_done` JSON 附带调色模式（`mode=lossless|fast_delta128x128x64`；极速模式另带 `fast_table_keys_before`、`fast_table_keys`、`fast_table_bytes`）、按行统计的原生调色微剖析（`copy_in_ms`、`grade_ms`、`copy_out_ms`、`preview_ms`、`worker_ms` 及其 `*_sum_ms`、`pairs`、`same_uv`／`same_uv_pct`）、无损表的 `table_entry_bytes`（每项字节数）、`table_fills`（本张新算的颜色块，每块 32 项；首张多，之后应很少）、`table_fill_sum_ms`（算这些块的时间，四线程合计，每 16 块抽测 1 块估算）、`uncached_pairs`（表满后逐个计算的像素对）以及启动后一次性缓存的 `/proc/cpuinfo` 摘要（`cpu: {cores, features, hw, cpu}`）。
- 应用设置的存储卡副本：打开 LUT 库时记一条 `settings_copy`（`action=none|restore|write`、`card=ok|missing|damaged|other_cameras|interrupted_write|unreadable`、`identified` 是否认得出机身、`changes`／`card_changes` 两边的编号数；恢复时 `restored=[设置:旧值>新值]`）；改设置后写卡再记一条 `action=write written=`。
- 每张照片的 `photo_format` 记录请求值和读回的逻辑尺寸、比例、数字尺寸、JPEG 档和 APS-C 模式。`image` 记录 Sony 显影输出、画布和偏移。`original_saved`／`graded_saved` 记录 JPEG SOF 尺寸和字节数。排队写入的回执通过 `shot_of_file` 对应原来的快门。对比读回、显影有效区和 JPEG SOF，能判断缩小发生在 LUT 前还是编码时。
- 拍摄页和相册的界面动效：每次会话结束一条 `ui_motion`（`screen=capture|gallery`，按 enter／move／cursor／toggle 给出 `runs`、`frames`、动画帧 `avg_ms`／`max_ms`，另有最慢的整屏重画 `full_redraw_max_ms` 和 `degraded`）；动效因机身太慢被自动停用时立即记一条 `ui_motion_degraded`。只有播过动画才记。
- Sony 拍摄控制能力：`controls_ready` 带 `mode_switch_positions=`（数组、`null` 或 `error`）、`ev_dial=`（620 的 `valid:<值>,status:<原始值>` 或 `error`）、`key_logic=` 和 `focus_hold_api=`（反射可用性）。会话内确认实体模式转盘时记 `physical_dial_detected`。
- 电动变焦（取景页）：`controls_ready` 带 `zoom_lever=`（Sony `device.zoom.lever`，读不到为 null）、`max_zoom_speed=`、`power_zoom=`（应用是否接管变焦拨杆）、`ring_owned=`（镜头环是否交给相机）；接管时记 `zoom_lever`／`zoom_stop`（`held_ms`、`why`）、`zoom_stop_failed`、`zoom_error`、`zoom_ignored`，变焦前写入还在等待的列表值时记 `control_write … before=zoom`。焦距条记 `zoom_crop`（型号与换算系数）、`zoom_supported`（`focal_notify`、`lens_info`）、`zoom_lens`（`wide`／`tele`，相机原始单位 0.1 mm）、`zoom_focal`（首个值和新的最小／最大值）、`zoom_listener`。
- 拍摄底色与画质风格：`camera_parameters` 带 `color_mode=`、`contrast=`、`saturation=`、`sharpness=`、`picture_effect=`、`dro_mode=`、`dro_level=`、`pro_color_mode=`（相机打开时的原值，读不到为 null），可以直接看出用户原生用的是什么风格。`capture_base_open`（`mode=standard|follow`、写入后的读数、`native=` 原生记录、`standard_slot=`、`refused=`）、`capture_base_unavailable`、`capture_base_write_error`、`capture_base_native_recovered`（认出上次遗留）、`capture_base_follow_restored`、退出时 `capture_base_slot_restored`、`capture_base_close`（`failed=`）、`capture_base_restored` 或 `capture_base_restore_error`，恢复不完整时 `native_settings_kept capture_base=true`。`controls_ready` 带 `capture_base=standard/owned|follow|none`。有 PP 的机型第一次提示时记 `picture_profile_hint`。LUT 库切换设置时记 `capture_base value=`。
- 相册放大：堆余量不够、改用普通预览时记 `gallery_zoom_skipped`（`needed`、`headroom` 字节）。
- 对焦模式与对焦放大：`focus_open` 带 `modes=`、`chosen=`（用户选过的模式）、`mode_dial=`、`wheel_focus=`、`lens_absent=`；切换和拒绝记 `focus_mode`、`focus_mode_rejected`，拨盘记 `focus_dial_key`、`focus_dial`，退出记 `focus_mode_close`、`focus_mode_restore_error`。对焦放大能力记一次 `af_mag_caps`（`levels`、`native_on`、`native_time_s`、`timeout_ms`、`adjustable`、`movable`、`listener`），运行时记 `af_mag_start`、`af_mag_state`、`af_mag_stop`（`reason=` 含 `no_answer`、`after_capture`）、`af_mag_err`，与 AF 事件分开限量。
- 可捕获 Java 错误及有限堆栈；拍摄进程异常返回时保留库页面的中断记录。

原生进程突然结束时保留此前已写入的阶段，不承诺取得 native 堆栈。只有缺少 `closed` 时，应判断为“未记录正常结束”，再结合用户现象分析，不能直接认定崩溃。

## 存储与性能

机身应用私有目录和 SD 卡 `SONYLUT/DIAG/LOGS/` 各一套滚动记录：`UI0–1.TXT`、`CAP0–5.TXT`，每段上限 64 KiB，每处最多 512 KiB。启动和超限时轮转，保留最近记录；新一次重试不会立即覆盖上一轮拍摄故障。卸载会删除机身私有记录，滚动历史也不会永久保留，应在出问题后尽快导出。

普通事件由各进程分别缓存，最多 192 条、65536 个 UTF-16 代码单元。超过限制时先丢最早的普通事件，下次写出 `diagnostic_overflow` 计数。空闲时约每秒合批。拍摄从 `armed` 到 `next_ready` 或 `shutter_canceled` 暂缓写出（下述三个检查点除外），后台只取已经结束的批次，上一张的迟到回执按事件内的照片编号识别。导出、错误、挂起和关闭会排空当前进程的缓冲。突然断电、原生崩溃或写入失败可能丢失尚未写出的事件。

`lut_begin`、`store_begin`、`store_accepted` 是检查点：记录后立即由日志线程把本张到此为止的全部事件写卡并同步，拍摄线程不等待存储卡。原生崩溃或相机重启不经过 Java 异常处理，没有检查点时这张照片在卡上不会留下任何事件。原生调色子阶段与停预览事件仍随 `DiagnosticBatch` 合批写入。故障、崩溃、保存等待看门狗、会话打开／关闭和电源挂起边界保留同步落盘。关键事件可先于更早的普通事件写进文件，分析时按 session 分组、按 seq 排序，不能只看文件顺序。

采集写入失败不向拍摄流程抛异常。SD 失败时保留机身记录，导出的 SUMMARY 会注明失效的写入端。没有周期性系统日志抓取，也不在日志里复制图像数据。生产拍摄不再为每次进入创建无上限的 `SONYLUT/Rxxxxxxx/PROBE.JSN` 目录；原有历史文件保留，开发诊断入口仍沿用自身记录。

Sony SD 文件系统拒绝同时读写同一日志文件（EBUSY）。导出在进程锁内关闭写入端，打包后按追加方式恢复，既不清空当前文件，也不让事件写入与打包交叉。日志包只收集固定文件名，校验 ZIP 目录、各成员与 CRC 后才替换 REPORT.ZIP；失败保留上一份完整报告。

拍摄进程（`:capture`）的日志写入端不受界面进程的导出锁控制，批量写入期间当前 CAP 文件可能被占用。导出遇到 EBUSY 时会重试，整次导出共用 2 秒等待上限（不是每个文件 2 秒，因为导出锁会暂停本进程的事件写入）；超时仍被占用的文件会被略过，其余日志照常发布，略过的文件名写进 `SUMMARY.TXT` 末行 `skipped_busy=`，也记在 `export_complete` 事件里。其他打开失败（权限、文件消失等）仍会让整次导出失败，并保留上一份报告。

## 开发者分析

```sh
python3 scripts/analyze_diagnostics.py /path/to/REPORT.ZIP
python3 scripts/analyze_diagnostics.py /path/to/REPORT.ZIP --json
```

解析器不解压或执行内容，检查成员名、数量与大小上限，以 `session + seq` 去除机身/SD 镜像重复事件，列出机型、会话末尾、错误和保存关键事件；截断行单独计数。查看 JSON 原始记录可进一步定位阶段和参数。

主机验证：`bash scripts/test_product_ui.sh`、`python3 scripts/test_diagnostics_analyzer.py`。设备验证记录保存在本地忽略目录 `results/support-diagnostics-20261101/`。

## 本轮验收（2026-11-01）

rc.8 发行 APK SHA-256：`7a64cfee39b6ec93a589580d771bc771a1b2fb00dda4a07a1dbb094dc7754de8`。API10 / 24 MB 模拟器完成拍摄进程中断、重开应用、导出和主机解析，上一轮故障记录保留；A6300 / 固件 2.01 正常进入待拍，返回后连续两次导出通过，ZIP 成员范围与 CRC 在相机上校验。没有触发实体快门；退出恢复设置，相机停在 LUT 库。日志包截图排版在 API10 上检查，A6300 系统截图接口仍返回空帧，未把空图计为视觉验收。

rc.9 导航回归：修复“导出成功后按上键无法回到更多菜单第一页”。普通菜单直接导出并保留原位置，成功不跳入两项子页面。A6300 的 7 项菜单已验证跨页上翻、下翻及 MENU 回库；API10 的 6 项菜单验证导出后上翻到第一项，后续步骤因 ADB 连接超时中断；日志与回执在本地 `results/diagnostics-navigation-20261101/`。

rc.5 在拍摄进程主动退出和 Java 未捕获异常处理时显式关闭私有/SD 日志写入端。保存等待快照增加 `confirmation_stage`、`index_queries/index_ms` 和 `file_checks/file_ms`，区分原生保存阻塞、索引未出现和目标文件核验；快照仍只写私有存储。

rc.7 恢复 `stored_notification` 记录，区分 `named_receipt` / `index_recovery` 完成路径；快照包含 `index_polls`、实际 `index_queries_submitted`、`index_worker_active` / `index_worker_ms` 和有界 `last_error` 原因链。索引服务阻塞与照片文件检查不再混为一项等待。
