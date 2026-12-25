# 源码与目录边界

Java 文件按职责分目录，全部使用同一 `io.github.englandlobster.lutcamera` 包（0.9.1 起，同时是应用包名；此前为 `io.github.englandlobster.sonylutprobe`，JNI 符号随之更名）。目录分类本身没有改变类名、Android 组件名、可见性或进程边界。测试连接工具仍为 `io.github.englandlobster.sonydevconnect`，主程序通过该包名的签名权限请求退出准备。构建脚本递归收集源码，字体工具也递归扫描界面文字。

| 位置 | 职责／关键入口 |
| --- | --- |
| `android/app/` | LibraryActivity、PhotoActivity、GalleryActivity：用户页面入口；GalleryBrowser 是相册视图与按键，GalleryActivity 和拍摄页（盖在开着的相机上）共用 |
| `android/capture/` | PreJpegProbeActivity、PreJpegGate：生产拍摄、原生保存、曝光及遥测 |
| `android/storage/` | LUT 导入、精确缓存、照片目录、资源与 SD 路径 |
| `android/ui/` | 页面绘制、显影动画、回看几何、键位与小图缓存 |
| `android/platform/` | JNI 声明、Sony 退出协议、图形输出与照片预览接口 |
| `android/diagnostics/` | 显式诊断 Activity 和旧拍摄入口；仍随开发 APK 编译 |
| `android-tests/` | 不依赖设备的 Java 契约测试 |
| `native/` | core/LUT、UYVY、JPEG、JNI、缓存。拟合仅供主机研究脚本使用 |
| `dev-connect/` | 独立测试连接 APK，自身源码、资源、测试与构建脚本 |

## LUT 分组与收藏

首页（方案 C）是三栏：左栏分组、中栏当前分组的 LUT、右栏参考照片和信息卡。焦点规则在 `LibraryHome`（`android/ui/`，纯 Java）：三个焦点栏 `CATEGORIES`／`LIST`／`ACTIONS`（右栏，高亮 LUT 的操作，`actions()` 给出收藏，非内置再加删除；内置 id 由 `fixed()` 传入），`key()`／`dial()`／`tapCategory()`／`tapLut()`／`tapPreview()`／`tapAction()` 返回 `NONE`／`MOVED`／`CAPTURE`／`FAVORITE`／`DELETE`，`LibraryActivity.homeResult` 据此重绘、请求参考图、进入拍摄或执行该 LUT 的操作；BACK（MENU）在 `ACTIONS` 时回到列表，否则由活动打开应用设置（`LibraryHome.SETTINGS`，只含全局项）；`open()` 打开时回到「全部」并高亮当前 LUT，`update()` 在收藏／删除后保留分组（空了回「全部」），`reveal()` 在导入、拍摄返回、相册半按时把目标 LUT 显示出来。列宽、行位置和触屏命中都在 `LibraryHome.Layout`，绘制在 `CameraPage.drawHome`（`CameraPage.Home` 是一次绘制所需的数据，其他页面为 null，仍用原来的单栏布局）。测试 `android-tests/LibraryHomeTest.java`（主机与 API10）。`LutCategories`（`android/storage/`，纯 Java）由三份数据算出分组：`CATALOG.JSN` 里内置 LUT 的 `group`（`BuiltinLuts` 读取，`LutCategories.builtinGroup` 校验：空值归「预装」，「全部／常用／收藏／自定义」保留）、收藏和最近使用。顺序是 全部、常用、收藏、内置分组（按清单出现顺序，目前是 胶片、仿机型）、自定义（不在清单里的条目，即用户导入）；没有 LUT 的分组不出现，全部总在。常用按最近使用排在前，其余保持 LUT 库的名称顺序。

`LutCollections`（纯 Java，`java.io`）把收藏写在库根目录的 `FAVS.DAT`，最近使用写在 `RECENT.DAT`（每次进入拍摄记一次，去重，最多 12 个）。两者都是 Properties：`format=1`、`ids=` 逗号分隔的条目 id（内容 SHA-256）。替换方式同 `IMPORTED.DAT`：写 `.TMP`、删 `.DAT`、改名；删掉 `.DAT` 后只剩完整的 `.TMP` 时从 `.TMP` 读，改名失败也保留 `.TMP`。文件缺失、读不出、格式号不对都按空列表处理，单个不合法的 id 跳过；不会因此打不开 LUT 库。打开 LUT 库和删除 LUT 后按现有条目清掉已不存在的 id（列表没变就不写）。`ENTRY.DAT`、`NAME.DAT`、`Lxxxxxxx/` 和 `LASTA/LASTB.CFG` 不变，旧库升级不需要迁移。测试：`android-tests/LutCategoryTest.java`（主机、API10 模拟器 `/data/local/tmp` 与 vfat `/mnt/sdcard` 各一次）。

## 界面动效

`UiMotion`（`android/ui/`，纯 Java）是所有者 ESP32-C3 项目 ai-passport-liquid-glass-ui（`ui_glass_motion.c`／`liquid_glass_motion.c`）定点动效的移植：进度是 0–1024 的整数（`PROGRESS_MAX`），`clamp`、`easeOutCubic`、`easeInOutCubic`、`spring`（关键帧 0/512/768/896/1024 → 0/870/1072/1012/1024，段内用 `smoothSegment`）、`interpolate`、`color` 全是整数运算，主机、模拟器和相机算出的值相同。API 10 没有 `ValueAnimator`，所以由调用方读时钟：`Tween` 按 `now` 算线性进度，到时即停；`Value`（一个数）和 `RectTween`（一个 `MorphRect`：x、y、宽、高、圆角、不透明度）在 `to()` 时把当前画出来的值记为新起点、时钟归零，实现中途改目标不跳；时长为 0 时直接到位。这些对象都可变、可复用，创建后不再分配。

`HomeMotion`（纯 Java）是 LUT 库的编排：`focus`（高亮框）、`panel`（右栏 0=信息卡，1024=LUT 选项）、`scroll`（LUT 行的像素偏移，滑到 0）、`fade`（新参考照片的不透明度）、`page`（换页面时的偏移和遮罩）。`CameraPage.onDraw` 每次绘制把当前布局交给 `home()` 或 `rows()`（单栏页面），它与上一次比较后决定滑动、变形还是直接到位，然后 `advance(now)` 算出这一帧的值；`LibraryActivity` 仍然只改字段再 `invalidate()`，只多三处调用：换页面时 `pageTransition()`，参考照片用 `showPreview()`／`clearPreview()`，按键时 `keyPressed()`。有东西在动时 `CameraPage` 用自己的 `Handler` 在每帧画完后排下一帧（`postDelayed`，间隔 20 ms 减去绘制耗时，至少 4 ms），并只让在动的栏失效重画（`invalidateMoving`：顶栏与底栏之间的整栏，边界取栏间空隙的中线，这样裁剪边不会切到抗锯齿的圆角；API10 模拟器 640×480、720×480 上各比对 12 个状态，动效开和关停下后的画面逐像素相同）；`finishMotion()` 在 `onPause`、`onDestroy`、`startCapture`／`launchCapture` 里把所有动画直接落到目标并取消定时器。「界面动效」关时 `HomeMotion.enabled(false)`，所有时长按 0 处理。

参考照片的淡入不复制位图：`CameraPage` 只多留一个上一张的引用，淡入结束、暂停或关闭时放开；这两张位图都属于 `LutPreview` 的缓存，缓存可能在淡入途中回收上一张，绘制前先查 `isRecycled()`。右栏的操作行现在对每个高亮的 LUT 都准备好（`CameraPage.Home.actions`），关闭时才有内容可以淡出。测试 `android-tests/UiMotionTest.java`（主机与 API10；在 API10 上还用 `Debug.getThreadAllocCount` 核对 200 帧动画零分配）。

拍摄页的动效用同一套算法：`PanelMotion`（纯 Java）管右侧卡片的进场、高亮滑动、行滑动、白平衡偏移格的圆点和回看切换块，并给出卡片几何（`PanelMotion.Layout`）和每帧要重画的范围（`dirty()`）。`PhotoHud` 的调用方式不变（改字段再 `update()`），`onDraw` 把这次要画的内容交给 `PanelMotion`，由它与上一次比较后决定滑动还是直接到位。动画帧用 `PhotoHud` 自己的 `Handler` 排；`motionFrame()` 在画之前先问这一帧是否还在途中，停下的那一帧整屏重画，这样静止画面不受局部重画裁剪抗锯齿图形的影响。`PhotoHud.Steady` 是宿主的回调（拍摄页：没有在拍、没有取景切换、没有相册；相册：没有在离开或删除），每帧询问，为否时落到位且不开始新动画。`finishMotion()` 的调用点：`dispatchKeyEvent` 最前面的快门键、模式切换（`update()`）、可见性变化、脱离窗口、`onPause`、`close()`、打开相册、相册离开／暂停。`UiDraw`（`android/ui/`）放首页和拍摄页共用的高亮框绘制和文字截断缓存；`UiList.windowStart` 是两处列表共用的窗口规则。开关经 `UiMotion.EXTRA_ENABLED` 随 Intent 进入拍摄进程。统计和自动关闭在 `PanelMotion.frame()`，诊断事件 `ui_motion`、`ui_motion_degraded` 由 `PhotoHud` 写入。

`PhotoHud` 为了动画帧零分配做的改动：读数文字、电量、序号、偏移读数只在数值变化时重建；卡片的行文字在内容或宽度变化时截断一次（`preparePanel`）；设置变更说明按文字和宽度分行一次；网格线、对焦框不再每次新建数组和 `RectF`。相机读数回调（快门、光圈、自动 ISO）只刷新边缘读数（`refreshReadouts`），不再重建打开着的列表。错误页的分行仍然每次绘制时做（那一页没有动画）。拍摄进入原生 LUT 调色窗口（`lut_begin` 到 `lut_done`）时，`PreJpegProbeActivity` 通过 `PhotoHud.setLutGrading(true)` 暂停 `DevelopingPreview` 的显影扫描重绘和 `processingTick` 计时刷新，保留静态画面，减少与 native LUT 线程的 CPU 抢占；调色结束后在 `finally` 中恢复。

## 取景与对焦

`PreJpegProbeActivity` 接到原生取景就绪回调后注册拍摄序列并启用 DirectShutter。半按走固件的对焦流程。旧版本的取景偏好和派生 PRV 可以留在 LUT 条目目录，取景入口只读 LUT 和精确色彩缓存。相机原生设置的恢复记录仍按各会话拥有的参数键读取。

`FocusCameraInfo` 按照片比例查询 CameraEx 对焦区域表，按区域和显示方向选取几何。`FocusTarget` 把单框映射到视频坐标，`FocusFeedback` 处理固件的合焦状态和多框。`FocusNotifications` 将回调投递到主线程，`FocusJournal` 写每种区域的摘要与限流后的 AF 状态、索引、耗时。曝光补偿沿用拍摄设置的延迟写入队列，物理转盘变化优先。

## 直方图

`LumaHistogram`（`android/ui/`，纯 Java）把 Sony 的 128 档 short[] 或回看位图的 BT.601 亮度归入 128 档，按总数归一成 64 列（一列占全部样本 6% 即满格，同 Sony `GraphView`），并判断两端是否溢出；`HistogramGate`（纯 Java）管 200 ms 节流和监听登记条件。`CameraHistogram` 用反射登记 `CameraEx.setPreviewAnalizeListener`：A6300 固件的 sony.cameraex 中该方法调 `native_setCallback(13)`，传 null 调 `native_unsetCallback(13)`；回调 `onAnalizedData(AnalizedData, CameraEx)` 的 `hist` 是 `com.sony.scalar.meta.Histogram`（Y/R/G/B 均为 short[]），libcameraex_jni 要求 Y 为 128 个元素（A6300、RX100M5 固件字符串）；回调投递到打开相机的线程的 Looper，即 UI 线程。是否支持只看参数 `preview-analize-supported`（`ParametersModifier.isSupportedPreviewAnalize` 的实现即读这个键）。取景直方图反映相机原生取景信号（LUT 之前）；正常拍摄在 `Native.deviceLutReviewRegion` 的 `apply_uyvy` 调色期间按行并行融合计算成片与原片 128 档亮度直方图（与 `HistogramGraphics.sample` 逐档等价），直接回传给 `PhotoHud` 显示，避免调色后单线程冷扫 `750×500` 位图；相册及其他无融合数据的路径仍由 `HistogramGraphics.sample` 在 UI 线程隔点取样，开启「极速抓拍」时跳过回看位图与直方图。`PhotoHud` 只重画直方图框所在的区域。

`PhotoActivity` 继承 `capture/PreJpegProbeActivity`，生产与诊断逻辑尚共享该基类。目录分类没有把旧探针从 APK 删除，也不代表已经完成模块拆分。

## 依赖与数据

用户内容读取 SD 卡，不读工作区 `LUT_Collected/`。工作区该目录是测试输入和用户收藏，不能自动打包发行。随包资源在 `android-assets/`。主机拟合研究样例由 `scripts/generate_preview_fixture.py` 从项目中性数学 LUT 生成，不依赖用户素材。

`vendor/` 保持完整第三方源码、工具链与许可证；`vendor/packages/` 放构建依赖的外部 APK。`out/` 是本地构建工作区，包含不可随意再生成的 `test.keystore`；清理构建目录时必须单独保留密钥和仍被实验引用的内容。

`results/` 是原始日志、照片和实验产物，不按当前结论重写旧回执。`docs/history/` 是旧阶段叙述，`HANDOFF.md` 只写当前有效事实和待办。`archives/` 是明确暂停的研究。

工作区迁移清单与完整历史日志保留在本地，不进入源码仓库。新文档使用新路径；独立构建见 [BUILD.md](BUILD.md)，已验证状态见 [STATUS.md](STATUS.md)。

## 多规格拍摄与保存完成

`CaptureMemoryMap` 根据 Sony 平台/像素标识和精确文件名，按修订版选择机内或随包配置。随包配置继续校验固定摘要；可信系统目录内的原生配置校验路径/基本格式，记录实际摘要，不因摘要未收录而拒绝。内存表选择先于相机打开，数据来自锁定依赖或机身原生表，原始固件不进入 APK。

`PhotoFormat` 用运行时参数生成菜单与拍摄请求。原生最大规格用于约束合法尺寸，内存表仍由机身平台标识选择。现代机身写逻辑比例和 L/M/S，旧接口写广告内的 `picture-size`。两条路径都以读回的尺寸为拍摄目标。每张照片核对显影有效区，并按实际比例分配回看位图。提交保存时为本次收据登记有效区、数字读回和逻辑档位对应的尺寸，JPEG 在编码时改为目标尺寸也能确认。下一张提前显影时仍使用上一张的保存预期验证它的收据。

`CaptureSetup` 在变更前用同一份日志记录原生值、上次读回和计划写入的值，包含比例、逻辑像素档、数字尺寸和 JPEG 档位。退出或崩溃后按组识别、恢复并读回核验。旧日志继续走原有的数值尺寸恢复。取景构图用实际视频区域和目标比例，焦点标记沿原生视频区域定位，显影预览按本张图像的比例等比适配。

产品在 `configureSequence()` 注册拍摄序列时通过 `CaptureShotParameters` 缓存一次参数快照（目标尺寸、同比例原档、`shotBase` 与 `develop_settings`），`receiveRaw()` 优先复用该缓存避免快门后同步 `camera.getParameters()` 跨进程读取，模式转盘变化、应用内改动任何拍摄设置或会话关闭时使缓存失效，每张仍记一条 `develop_settings`（`source=cached`，快门等随测光变化的值看同行的 `metered`），缺失或失效时自动回退到实时读取；下一次取景启动时复用该次校验结果，读回失败或运行严格诊断时在重新启动取景前重新读回。缩放和裁切只在平台版本 `PROP_VERSION_PLATFORM` ≥ 2.10 的机身上使用（`FilterStorePolicy`，按 major.minor 数字比较，读不到按不允许）。低于 2.10 时，`PhotoFormat` 只提供原生画幅的 L，`CaptureSetup` 按同一规则把旧偏好解析成原生 L，`CapturePrescale.apply` 不打开任何滤镜（日志 `prescale_disabled reason=platform_pf`），`storeToCamera` 与失败补存最后再拒绝滤镜输出。依据是 momo A6000 3.21（PF 2.4）：S 档保存 `ScaleImageFilter` 输出时约每 5 张整机重启一次，beta.8 两次重启都在应用没有任何相机调用的等待期间；L 存显影缓冲没有出过事。PF 值取自各固件备份 0x01660024 与用户日志：A7／A7R／A5000 2.3，A6000／HX60／HX400 2.4，A7S／RX100 III 2.6，A5100 2.7，A7 II 2.10，A7R II／A7S II／RX1R II／RX100 IV／RX10 II 2.14，A6300 2.15，RX100 V 2.16，A6500 2.17。M/S 先用 Sony `ScaleImageFilter` 缩到同画幅的像素档。仅成片的跨画幅 M/S 在缩放结果通过 UYVY 校验后释放显影缓冲，再用 `CropImageFilter` 居中裁到读回尺寸，两阶段最多同时持有两个缓冲。L 跨画幅只裁切。调色覆盖最终缓冲的整个有效区，回看可单独按目标比例取样。滤镜失败时在最近一次通过校验的缓冲上整幅调色，由 Sony 按相机参数保存。两阶段的裁切失败时使用缩放缓冲。日志 `prescale_done` 和 `prescale_fallback` 记录实际输出尺寸及 `scale_ms`、`crop_ms`。

「＋原片」仍可执行单阶段缩放或裁切。成功时第一次保存接收未修改的显影缓冲，第二次保存接收独立的调色缓冲。跨画幅 M/S 跳过两阶段滤镜，记录 `prescale_skipped reason=original_holds_slot`，由 Sony 在保存时处理尺寸和画幅。沿用显影输出时，两次保存共用缓冲，原片预览在第一次保存之前取样。「＋RAW」沿用 `DefaultDevelopFilter` 输出的整个有效区，保留单次保存的 ARW 关联。仅成片和使用独立缓冲的拍摄在 LUT 行处理过程中生成调色前后两张回看图，并在工作线程内并行融合累加 128 档亮度直方图；开启动画时额外提取小尺寸源缩略图供动画先显示（开启「极速抓拍」时全部跳过）。相册与无融合数据的路径仍从已缩小的 RGBA 预览取样直方图。JPEG 画质选「本机最高」时按机身广告的 95、50、25 优先顺序选择，也可明确选择某一档。

`CaptureStoreCompletion` 统一判定原片和成片保存完成。收到 Sony 具名完成通知且 RPC 已返回时，所有机型都核对新文件路径、JPEG 文件头尺寸和文件尾：Sony 在最后一张图的 EOI 之后用 0 补齐到簇边界，文件以 SOI 开头、最后的非零字节是 EOI 即视为写完，不再整文件回读（回读约 5 MB/s，每个文件 2–5 秒）。文件尾不是这种形式时，退回原来的“稳定 + 整文件扫描”。缺失通知时，`CaptureIndexQueries` 的独立查询线程按预存水位查找尚未确认的 DCF 身份，再核验文件稳定性、文件尾（必要时整文件扫描）和尺寸。回调确认过的原片即使晚入库，也不会造成恢复歧义。空索引水位为 -1，允许记录序号 0。没有具名回调的旧协议机型，在提交保存前以本次会话最后确认的文件或索引最新记录为基准，推算下一 DCF 身份，只保留当时不存在的；RPC 返回后若索引尚无新记录，只核对这些确切路径，稳定、文件尾完整（必要时整文件扫描）、尺寸正确且唯一才确认。原片文件完整后才改写同一缓冲并提交成片，避免 RECORD_COUNT=2 下原片等索引、索引等成片的循环。

仅成片／＋RAW 是单条记录，源缓冲随 `storeImage(…, true)` 交给 Sony，应用不再使用它。这类保存在所有机型上都排队：调用一返回就显示成片、允许下一张。Sony 滤镜输出（M/S、跨画幅）与 L 一样排队。beta.8 曾让滤镜输出等文件写完再 `stopPreview`（`FilterStoreQuiesce`），A6000 的 beta.8 日志证伪了这个推断（两次重启都停在等待中），已撤掉。排队返回后，工作线程记录 `store_accepted`（与 `lut_begin`、`store_begin` 一样是检查点：日志线程立即写卡，拍摄线程不等待）再交给 UI 停预览。旧协议机型若在调用返回后 `HANDOFF_MS`（4 秒，v0.11.2-beta.1 为 10 秒）内既没有索引记录也没有推算命中，`CaptureStoreCompletion.handOff` 就结束这次等待，把照片交给相机，不写应用相册记录（日志 `store_handed_off`）。找到的文件仍在写入（`await_file` 或读取被拒）时，最多等 `HANDOFF_LIMIT_MS`（25 秒）。交出一次后，本次会话的旧协议保存不再用索引恢复，只靠推算确认：交出的照片的索引记录可能在下一张等待期间才出现，会被当成下一张的文件；推算只认保存前不存在的文件，不会认错。推算基准取“最后确认的文件”和“当前索引最新一条”中编号较大的一个。原片＋成片不排队，仍逐张等待，但两次保存同样到点交出：原片交出后照常在保留的缓冲上套 LUT 并提交声明好的第二条记录（这时距保存调用返回至少 4 秒；A6300 上调用返回后编码器已不再读源图，老机身返回后 1.5–2.0 秒写完文件），应用相册只记成片；成片交出后不写记录。

索引线程至多一项在途工作，不与文件/通知观察线程共用队列。保存前快照最多等 1 秒：现代协议可继续等成功回调；旧式协议没有安全水位时在调用保存前报错。迟到查询不得挪作提交后的水位，也不得确认其他代次。私有等待快照记录真实查询提交数、在途状态、耗时和最后错误。

`RECORD_COUNT=2` 在曝光前声明，因此 MENU/暂停仅阻止下一次拍摄，当前原片确认后仍须完成调色片保存，再释放资源。`beginFinalStore` 只允许确认原片后的一个后续记录；不可第三次提交，也不可在停止后开启新拍摄。RPC 未返回时不释放缓冲。

显影之后出错时，声明的记录若没有存满，Sony 不会放开相机：`CameraEx.release` 卡在 mediaserver 的 `SDComIPC::sendSync`，只能断电（A6300 复现，`results/fail-after-develop-20261129/`）。`completeDeclaredRecords` 因此把手上已显影的图像原样补存进缺的记录（最后一条交出源缓冲），回执只记日志 `failure_record_receipt`、不进相册；有保存在等确认或图像已失效时不补。拍摄页随后以 `shot_failure` 结果退回，LUT 库显示「拍摄未完成」和实际存下了什么，而不是「拍摄会话意外结束」。


具名通知的整数参数仅作 `receiptId` 记录，不按是否为 0 过滤；实际成功拍摄会返回 1、2 等非零值。Activity 回调体必须纳入回归，不能只直接测试完成状态机。产品路径允许拍摄前不存在 DCIM，由 Sony 保存创建原生照片目录，应用不自行建立或修复索引。

## 原生调色引擎

`libsonylut.so`（`native/`，C++11，ARMv7-A 编译 `-marm`、不启用 NEON）直接在 Sony `DeviceMemory` 上对 8 位全范围 UYVY 显影图像执行 LUT 调色并同步采样回看位图：

- **热函数对齐**：`SL_HOT_ALIGN` / `SL_HOT_NOINLINE_ALIGN`（64 字节对齐）与构建期条件 `-falign-functions=64` 固定 `Lut::apply`、`cachedRow`、`previewRow`、`apply_uyvy` 等热函数入口，避免无关链接布局变化引入 I-cache / 分支目标对齐抖动。
- **逐阶段微剖析与 CPU 特性日志（`apply_uyvy` / `lut_done`）**：
  - **优化目的**：在不干扰实拍耗时的前提下，将真机 `lut_ms` 精确拆解为非缓存总线读入、核心查表调色、总线写回与回看采样四段，并确认目标机身的在线核心数与可用指令集（`vfpv3`/`neon` 等），为后续定位热点提供实机数据依据。
  - **优化方法**：各工作线程仅在行级边界累加 `copy_in`/`grade`/`copy_out`/`preview` 时长与 `same_uv` 命中数（严禁在逐像素循环内调用 `clock_gettime`），线程汇合后将各阶段最大值与四核总和（`*_ms`、`*_sum_ms`、`worker_ms`、`pairs`、`same_uv_pct`）连同进程内一次性缓存的 `/proc/cpuinfo` 摘要（`cpu`）写入 `lut_done` JSON。
- **动态 32 行原子分块调度（`apply_uyvy` / `run`）**：
  - **优化目的**：A5100 v4 真机日志显示，静态 4 等分条带（`height*i/4 .. height*(i+1)/4`）在细节分布不均的画面（如上空下景）下出现明显木桶尾差：无损模式最慢线程比 4 核均值慢 **`187–205 ms`**（`CAP0` `3,144.5` vs `2,957.9 ms`、`CAP5` `3,132.1` vs `2,926.9 ms`），极速模式也有 **`52–80 ms`** 空等。
  - **优化方法**：工作线程共享 `volatile int nextRow = 0`，循环通过 `__sync_fetch_and_add(nextRow, 32)` 动态领取 32 行任务块（24MP 下共 125 块，原子争用极低且保留连续行局部性）直至处理完所有行；每块入口按原始整数公式以 64 位乘法重算 `previewY`，保证全图 UYVY 与融合 `preview`／`sourcePreview` 逐字节等价且零写冲突，同时按实际处理行数累加 `pairs`。
- **无损缓存路径（`YuvLutTable` + 双像素对交错 `cachedRow`）**：
  - **优化目的**：A5100 v5 真机日志（`CAP0.TXT`）显示，默认无损模式（「极速调色：关」）下 `grade_ms = 2,378.5 ms`（4 核合计 `9,294.6 ms`，占无损总 `lut_ms` 的 82%），且实拍约 41.6% 的相邻 UYVY 像素对共享同一色度。原单对 `cachedRow` 在单发射顺序核 Cortex-A5 上每对重复做 10 条指令的 `YuvLutTable::key` 计算、串联 `ready[uv]` 与 `block[y]` 加载停顿，并因 `missedPair` 按值返回 16 字节 `Pair64` 结构体而在热循环引入隐式 sret 栈帧与栈传参。
  - **优化方法**：每项维持 8 字节（`Y8 | Cb24 | Cr24`）与 2×2 `(U,V)` 瓦片页局部性映射，确保与逐像素参考实现 100% 逐字节一致。`cachedRow` 改为**每迭代处理 2 个 UYVY 像素对（4 像素）**（`width & 2` 尾部单独处理）：① 新增 6 指令 ARMv7 `tileKeyRawUv`（零常量池加载）与 4 参数标量返回的冷 miss 处理器（`missedPairWrite` / `missedTwoSame` / `missedTwoDiff`），彻底移除热循环内的 sret 缓冲区与栈参数；② 相邻同色度快路径（`rawUv0 == rawUv1`）对 4 像素只做一次 `tileKeyRawUv`、`ready[uv]` 载入与 `base + (uv << 8)` 计算，并用 8 条 `lumaMask` 指令掩盖 `ready[uv]` 加载延迟；③ 异色度路径（`rawUv0 != rawUv1`）背靠背发射 `ready[uv0]` 与 `ready[uv1]` 载入并用单次合并 `bic`/`orrs` 判定 miss，随后以 1 条 `pld [blk1, y0b, lsl #3]` 提前约 23 条指令预取第 2 像素对的缓存行以与第 1 像素对的 `packCachedPair`（ARMv7 单周期 `usat` `satShift17`）及写回重叠，全路径零乘法、异色度热路径零栈溢出、零 NEON。
- **极速调色路径（`GradingMode` + `FastYuvTable`）**：
  - **优化目的**：A5100 v4 真机日志显示，极速模式在 `fast_table_bytes = 152 KiB`（`CAP4`）与 `442 KiB`（`CAP2`）下 `grade_ms` 均停留在 `901–1,074 ms`（`grade_sum_ms = 3,378–3,746 ms`），说明瓶颈并非 L2 缓存容量，而是单对循环在单发射顺序执行的 Cortex-A5 上每对触发 3 处 3 周期 load-use 停顿（`ldr input → uqadd8`、`ldrsh localSlot → cmp`、`ldr b → uhadd8`）以及逐对 `dither ^= dXor` 与条件分支开销。
  - **优化方法**：用户在「应用设置」→「极速调色」开启后，`LibraryActivity` 通过 `ui_options` 持久化并用 Intent extra `fast_grading` 传入 `:capture`，再经 JNI `Native.deviceLutReviewRegion(..., boolean fastGrading)` 路由到 `FastYuvTable`。该表将输入量化为 `64×64` 色度键 × `128` 亮度级（每键 512 字节，`U|Y<<8|V<<16|Y<<24`），按顺序懒分配到连续匿名 `mmap` 槽位池（实拍活跃键常驻 L2），每个工作线程先复制 8 KiB `slot_[4096]` 到私有栈（常驻 L1D）消除跨核缓存行抖动；热循环 `fastRow` 采用**双像素对（4 像素）流水交错展开**，配合 ARMv7 基础整数媒体指令 `uqadd8` / `uhadd8` / `uxtb16` / `ubfx`（零乘法、零栈溢出、零 NEON；v5TE 与主机走位精确 C++ 回退），通过单次冷路径 `fastMissPair` 合并两个像素对的 miss 检查（`(s0 | s1) < 0`）并消去逐对 `dither ^= dXor` 与常量寄存器占用，使 `pair0`/`pair1` 相互掩盖 Cortex-A5 的 3 周期加载延迟（`width % 4 == 2` 尾部单独用 `dither0` 处理，保持 2×2 Bayer 抖动相位、中性灰 `U=V=128` 与黑白端点 `Y=0, 255` 100% 逐字节等价）。
- **非缓存设备内存双缓冲突发读与突发写回（`copyFromDevice` / `copyToDevice`）**：
  - **优化目的**：A5100 v4 真机日志显示，非缓存 `DeviceMemory` 的读入 `copy_in_ms = 399–442 ms`（`sum 1,157–1,442 ms`）加上写回 `copy_out_ms = 116–183 ms`（`sum 297–437 ms`）合计 `530–625 ms`，占极速模式总 `lut_ms` 超过 40%。原先单缓冲 64 字节 `vldmia {d0-d7}; vstmia {d0-d7}` 每 64 字节即停等 AXI 非缓存读突发完成，而 `copy_out` 仍走 Android 2.3 Bionic `memcpy`。
  - **优化方法**：① `copyFromDevice` 在 ARMv7-A（VFPv3-D16、零 NEON）升级为 128 字节双缓冲乒乓循环，背靠背发射 `vldmia {d0-d7}` 与 `vldmia {d8-d15}` 重叠两个 64 字节 AXI 读突发，再连续 `vstmia {d0-d7}` / `vstmia {d8-d15}` 落入 64 字节对齐的 L1 暂存行（剩余 64 字节单发 `{d0-d7}`，尾部走 `memcpy`）；② 新增 `copyToDevice` 在 `run()` 写回设备内存时先将目标地址对齐到 8 字节，再以调用者保存的 `{d0-d7}` 执行 64 字节 `vldmia/vstmia` 写突发替代 Bionic `memcpy`（ARMv5TE／主机及非对齐尾部自动回退 `memcpy`）。
- **融合回看采样、并行直方图与保存后并发恢复取景（`previewRow` / `PreviewHistogram` / `releaseQueued`）**：
  - **优化目的**：① A5100 真机日志显示，原生调色开始前的串行 `develop_preview_copy (role=source)` 独占 `139–231 ms`（单线程读取 200 行并执行软件滤镜，Dalvik 解释器中分配 240 KiB `int[]` 还会触发 ~130 ms GC）；② A5100 v5 日志显示调色期间 `previewRow` 每像素含 3 次 32 位乘法（75 万 RGBA 样本耗 `99–137 ms`，4 核累计 `353 ms`），调色结束后还要单线程冷读两张 `750×500` 位图重算直方图（`~35–40 ms`）；③ `store_accepted` 之后 `releaseQueued` 一直等到 `ReviewView.onDraw`（`~156 ms`）再经 `UI -> work -> UI`（`+53 ms`）才调用 `rearm()`，把相机 `prepareFilter` + `startPreview`（`~55 ms`）串行堵在回看首帧绘制后面，合计拉长 `next_ready` 达 `294 ms`。
  - **优化方法**：① `previewRow` 改为 3 KiB L1 常驻静态色度查表（`PreviewYuvTables`：`int16_t crToR[256]`、`int16_t cbToB[256]`、`int32_t cbToG[256]`、`int32_t crToG[256]`）+ ARMv7 零分支 `usat`（`satU8`），实现全路径零乘法、零分支且与原整数 BT.601 公式 100% 逐字节等价；② `apply_uyvy` 支持可选 `PreviewHistogram`，各工作线程在每块入口预计算 `nextHistY`（行循环内零取模），写完每条命中行 `previewRow` 后趁该 3 KB RGBA 行仍热在 L1D 内立即以 `histogramRow` 累加私有 128 档亮度直方图，并在线程汇合后归约输出，彻底消除调色后的单线程 `review.histogram` / `reference.histogram` 二次扫描（100% 逐档等价）；③ `preview_uyvy(..., int workers=1)` 支持最多 4 线程并行，显影底片由原生 `sl::negative_thumbnail_rgba` 通过 `AndroidBitmap_lockPixels` 单遍生成（零 Java `int[]` 分配）；④ 正常连续排队模式（`continuous && !verifyPayloads`）下，`process()` 在进入 `releaseQueued` 前完成 `raw` 释放，`releaseQueued` 先清 `workerActive = false` 并置 `gate.saved()`，UI 线程执行完 `stopPreview` 与 `review.setImageBitmap` / `invalidate` 后立即并发调用 `rearm(q.shot)`（`prepareFilter` + `startPreview`），与回看首帧绘制并行推进；`completeRearm` / `ReviewView.onDraw` 兼容 `PreviewStart` 与 `first_frame` 任意先后顺序，诊断 `verifyPayloads` 与「＋原片」仍保持展示后核验顺序不变。

- **极速抓拍模式（`QuickCaptureMode` + `PhotoHud` 右上角状态点 + 可选空回看 JNI）**：
  - **优化目的**：核心调色与总线优化后，每张拍摄仍承担约 `300–380 ms` 的非必需 UI/回看开销——包括显影动画前后两次缩略图提取与底片生成、`apply_uyvy` 期间 `750×500` 回看/对照位图采样（`99–137 ms`）及 3 MiB ARGB_8888 位图占用、以及拍后切换全屏回看（`~156 ms` 首帧绘制且需要再按半快门/键返回构图），在街拍和连续抓拍场景下影响节奏。
  - **优化方法**：① `QuickCaptureMode` 提供默认关闭的应用级开关「极速抓拍」（存于 `ui_options` 的 `quick_capture`，仅由 `LibraryActivity` 读写并经 Intent extra `quick_capture` 传给 `:capture` 进程，保持跨进程零共享偏好文件约束）；② JNI `Native_deviceLutReviewRegion` 放宽为允许 `graded == null`（`ReviewBitmap` 对空对象零开销），开启「极速抓拍」且处于仅成片／＋RAW 连续产品拍摄时（`quickCaptureActive()`；「＋原片」与诊断校验保持原回看）跳过 `prepareReviewBuffers`（省去 3 MiB 位图）、关闭 `developEnabledThisShot` 并向 `apply_uyvy` 传入 `preview = nullptr, sourcePreview = nullptr, histogram = nullptr` 使 `preview_ms == 0`；③ 拍摄全程保持 `PhotoHud.mode = "live"`（不切 `"processing"` 或 `"review"`，不启动 `processingTick`），`releaseQueued()` 严格保留 Sony 必需的 `camera.stopPreview()` 与全套 `CaptureStoreCompletion`／`awaitPreviousStore`／具名回执防漏拍机制后，直接调用 `rearm(q.shot)`（日志 `quick_capture_rearm` 与 `next_ready quick_capture=quick`）；④ `PhotoHud` 在右上角绘制零分配、局部脏矩形（`quickDotDirty`）刷新的状态圆点（红 = 拍摄／显影／调色、黄 = 保存／恢复取景、绿 = 可继续拍，DISP 纯净取景下同样可见，调色期无定时器不抢占原生线程 CPU）。

## 通用诊断边界

`LutApplication` 在每个进程启动时安装 `SupportDiagnostics`；它只采集应用事件与有限设备属性，不打开相机。纯 Java 的 `DiagnosticStore` 负责容量限制、轮转、导出与 ZIP 校验，`DiagnosticText` 负责字段限长与路径脱敏。库页面负责用户导出入口，拍摄流程通过已有 `event()` 接入，照片数据与诊断存储分离。SD 失效保留机身副本，采集错误不改变拍摄结果。

保存核验在独立 `store-confirmation` HandlerThread，Sony 保存调用保持原工作线程；索引查询另有专用线程。私有 `CaptureRecoveryFence` 在保存前持久化，跨进程阻止未知所有权下的重入，完成整组保存及清理后解除。详见 [双保存回归修复](compatibility/PAIR_STORE_REGRESSION.md)。

## 白平衡偏移

`WhiteBalanceShift`（纯 Java，`android/capture/`）管理 A-B（`light-balance-for-white-balance`，>0 为 A）和 G-M（`color-compensation-for-white-balance`，<0 为 G）。Sony `ParametersModifier.set/getLightBalanceForWhiteBalance`、`…ColorCompensationForWhiteBalance` 只读写这两个键（cameraex smali），A6300、RX100M5 的 libcamera 都有它们和 min/max 键；符号取自 Sony 的 `WhiteBalanceAdjustmentMenuLayout`。另一组 `white-balance-shift-lb/cc/mode`（±32）是别的功能，不写。写入走 `CameraControlDriver.setWhiteBalanceShift`：先完整参数写，读回不对再走 Sony 的空参数＋Modifier 路径。

Sony PMCA 框架（`WhiteBalanceController`）把每个预设的偏移存在应用自己的 SharedPreferences，每次切预设一起写入，说明参数层只有一组当前值；机身是否另外按预设保存不知道。所以会话记录见过的每个预设的首个读数（打开前的读数先记，作为原生预设的值），退出时恢复改过的每个预设，最后恢复退出时选中的预设，两种机身都能回到原状。`ViewfinderControls` 在任何预设或模式变化后调用 `follow()` 重新套用，再让预览基线 `rebaseWhiteBalance()`。原生记录用 `NativeSettings` 编码，键是预设名、值是 `ab/gm`。

### 自定义色温

`WhiteBalanceKelvin` 需要运行时报告 `color-temp` 及有效范围。读取保留 Sony 固件中的 `temperture` 拼写。相机未提供读回值时，取景读数显示色温模式。写入优先走 Sony 的空参数＋Modifier 路径，同一事务携带两个偏移轴并核对读回。主机模型验证连续 74 次调节从 2500K 到 9900K 只合并提交一次。

原生色温、上次读回值和正在请求的值用 `NativeSettings` 编码。写相机前同步持久化这份记录及白平衡模式、偏移快照，下次进入时按读回值判定是否继承。退出时先在可调曝光档位还原原生色温，再还原模式和各预设偏移，最后校验生效的色温与恢复结果。

## 测光模式与 ISO AUTO

`ExposureOptions`（纯 Java，`android/capture/`）管理测光模式、ISO AUTO 下限／上限和 ISO AUTO 最低快门。键名和方法取自固件自带的 sony.cameraex（A6300 2.01、RX100M5 2.00 的 odex，按字符串表和方法体核对，2026-12-02）：`ParametersModifier.setMeteringMode(String)` 写 `metering-mode`，`getSupportedMeteringModes` 拆 `metering-mode-values`；`setISOAutoMin(int)`／`setISOAutoMax(int)` 写 `iso-auto-min`／`iso-auto-max`，两者共用 `getSupportedISOAutoMaxMin`＝`iso-auto-max-min-values`；`setIsoAutoMinShutterSpeedMode(String)` 写 `iso-auto-min-shut-speed-mode`（fast2、fast1、auto、slow1、slow2、manual），`setIsoAutoMinShutterSpeedValue(Pair)` 写 `iso-auto-min-shut-speed-nume`（first）和 `-deno`（second），两个 `-values` 列表按序号配对。写入走 `CameraControlDriver`：先完整参数写并读回，不对再走空参数＋Modifier（Sony `MeteringController` 的写法）。

机身差异（固件 libcamera／sony.cameraex 静态核对，加 NAS 用户日志）：

| 机身（固件） | Android | 测光 `metering-mode-values` | ISO AUTO 上下限 | ISO AUTO 最低快门 |
| --- | --- | --- | --- | --- |
| NEX-5R/5T/6、A5000、A5100、A6000、A7、A7R、A7S、RX100M3、HX60V、HX400V | 2.3.7 | 有（multi／center-weighted／center-spot，A7、A7R 日志确认） | 无键、无方法 | 无键、无方法 |
| A7 II 4.01 | 4.1.2 | 有（日志确认三项） | 无键、无方法 | 无键、无方法 |
| A6300 2.01、A7R II 4.01、A7S II 3.01、RX100M4 2.00、RX10M2 1.30、RX1R II | 4.1.2 | 有（A6300、A7R II、RX1R II 日志确认三项） | 有（A6300 100–51200，A7R II／RX1R II 到 102400） | 有（A6300、RX1R II 1/4000 起 18 档，A7R II 1/8000 起 19 档；RX1R II 原生是 manual） |
| A6500 1.06、RX100M5 2.00 | 4.1.2 | libcamera 另有 entire-screen-average、highlight-weighted（实际列出哪些未见日志） | 有 | 有 |

每一部分只看 values 键：没有键、只有一个值或值列表配不上时该行不显示、不写，原生记录里也没有它；整机都没有时 `open` 返回 false，拍摄页把它当作不存在。原生值在 `ManualExposure.open` 之后读取（智能自动档下读到的测光可能是被强制的值），退出时在曝光恢复之前恢复（曝光恢复可能回到不接受这些写入的智能自动档）。原生记录用 `NativeSettings`，认领按三组联合键：`metering-mode`、`iso-auto-min+iso-auto-max`、`iso-auto-min-shut-speed-mode+nume+deno`。ISO AUTO 上下限总是一起写，保证下限不高于上限。

## 拍摄底色

`CaptureBaseLook`（纯 Java，`android/capture/`）管理拍摄期间相机的创意风格（`color-mode`，`contrast`／`saturation`／`sharpness` 及其 `min-`／`max-`）和照片效果（`picture-effect`）。原因：成片是 `DefaultDevelopFilter` 显影出的 8 位 UYVY 图再套完整 LUT，显影用相机当前的这些设置（A7R 用户反馈与 2026-12-03 排查）。所有者 2026-12-03 决定默认「拍摄底色：标准」，另有「跟随相机」。键和 `ParametersModifier.setColorMode`／`setContrast`／`setSaturation`／`setSharpness`／`setPictureEffect` 在 20 份固件里都有（含 A7R 3.20、NEX-5R/5T/6、HX60V/HX400V；NEX 的 `sharpness-gain` 等其他键不碰）；每一部分按运行时 `-values`／`min-`／`max-` 判断，没有就跳过，整机都没有时 `open` 返回 false。DRO 和 `pro-color-mode` 不碰；图片配置文件（PP）在任何固件里都没有参数键，只能按 `PROP_MODEL_NAME` 提示（`pictureProfileBody`）。写入走 `CameraControlDriver`：先完整参数写并读回，不对再走空参数＋Modifier（Sony `CreativeStyleController` 的写法）。

顺序：进入在 `ManualExposure.open` 之后（Sony 在智能自动和场景档禁止设置风格，应用按 P 运行）、启动取景之前，照片效果先关、再写风格、切到标准后再写细项；风格被拒绝时不动细项（不把用户风格的细项写成 0）。退出在 `ExposureOptions` 恢复之后、曝光恢复之前：①相机还在标准时先写回标准档自己的细项（切到标准后读到的值）；②写回原 `color-mode`；③写回原细项（切过风格或写过标准档时全部重写一次，否则只写不同的），读回核对；④最后写回照片效果。Sony PMCA 框架把每种风格的细项存在应用自己的备份里，参数层只有一组当前值；主固件是否按风格各存一份不知道，①③保证两种情况都回到原状。黑白、棕褐色下 Sony 忽略饱和度（`getOptionAvailable`），这一项读回不一致只记日志。

原生记录用 `NativeSettings`：`native_capture_base`／`left_capture_base`（`viewfinder_controls`），认领按两组联合键：`color-mode+contrast+saturation+sharpness`（按机身实际有的细项）和 `picture-effect`；标准档细项另存为 `standard.contrast` 等，只在风格那一组被认领时取用。第一次写入前通过 `Store` 回调先提交一次记录，写入后由拍摄页按与其他控制相同的时机更新。「跟随相机」不拥有任何设置，只在认出上次遗留时立即写回，写回成功就删掉记录。

## 打开相机的步骤

`CaptureOpenSteps`（纯 Java）把打开相机分成四条 UI 消息：打开相机、照片规格、曝光对焦白平衡、监听与启动取景，中间可以重画加载页。相机调用的顺序和内容与原来的一整段相同；`openParameters` 把上一步读到的参数交给下一步，不多读。按键和生命周期事件现在会插到两步之间，所以每一步之前先看会话是否已关闭、暂停、失败或正在退出（`finishOnRelease` 已设而 `closed` 还是 false 的那段也算），是就不再调用相机，由 `close()` 按已经打开的部分恢复和释放，日志 `open_interrupted`。主机测试 `CaptureOpenStepsTest`；没有上机。

## ＋RAW 的 Lightroom XMP

- `LightroomLook` 从 LUT 已编译的 `TABLE.BIN` 生成 Adobe RGB 表，不再解析 CUBE 文本（文本解析版在 A6300 上每个 LUT 约 10.3 秒，PR #21 作者实测）。文件按蓝色切片顺序读，内存里只留两片，65 阶也不增加堆占用。值是 Q12，与机内调色用的相同；`DOMAIN_MIN／MAX` 按表里的输入轴折算。
- 模板 `SONYLUT/LOOKS/KEY.SID` 每个 LUT 做一次，进入取景后在最低优先级线程里做；`PROFILES/KEY.XMP` 可以手动导入 Lightroom。打开 LUT 库和删除 LUT 时清掉不再对应任何 LUT 的文件。
- 照片确认后，`LightroomPending` 在写相册记录的同一条任务里先删掉同名旧 XMP，再在 `LOOKS/PENDING/` 记一条（路径、字节数、EXIF 时间、LUT、底色），然后由低优先级线程放置 XMP 并销掉记录。XMP 不计入 `pendingReceipts`，退出不等它。拍摄进程先结束时，LUT 库在打开、从拍摄页返回或删除该 LUT 之前补写；照片的字节数或 EXIF 时间对不上就放弃，不会写到别的照片上。
- `crs:CameraProfile` 取自当前拍摄参数快照（`CaptureShotParameters` 缓存或回退实时读取）中的 `color-mode`／`picture-effect`，不在每次 RAW 回调重复读取参数。Adobe 没有对应配置时不写这一项。图片配置文件（PP）读不到，不在判断之内。
- 交给相机、认不出文件名的照片没有 XMP（`receipt_skipped … lightroom_sidecar=unknown_file`）。
- 日志：`lightroom_look_ready`（带 `ms`）、`lightroom_sidecar`、`lightroom_sidecar_failed`、`lightroom_sidecar_deferred`、`lightroom_pending_dropped`、`lightroom_pending_failed`。
