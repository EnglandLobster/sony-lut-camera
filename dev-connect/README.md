# 测试连接 · 开发辅助 APK

当前基线 **0.6**（已在 A6300 实机安装并通过退出／重新连接验收），包名 `io.github.englandlobster.sonydevconnect`。这是 LUT Camera 的可选开发工具，打开后连接指定 Wi-Fi 并启动 ADB/Telnet；不负责处理照片，不随开机自动运行。

**0.8** 修复 A7R II 4.01 上「findLibrary returned null」导致无法启动：安装包与 LUT Camera 相同，`lib/armeabi-v7a/` 和 `lib/armeabi/` 都带 `libtweak.so`、`libadbd.so`（0755）；若系统的 nativeLibraryDir 里仍缺少这两个文件，应用会从自己的 APK 取出同样的字节到私有目录再加载。首次在新机身打开时，直接从相机已保存的 Wi-Fi 列表导入测试网络，不再要求当时已连上；相机里没有保存该网络时会提示先在相机 Wi-Fi 设置里连接一次。

**0.9** 新机身零输入联网：在 SD 卡 `SONYLUT/` 放一个 `WIFI.TXT`，打开应用即自动导入并连接，导入成功后先清零再删除这个文件，之后无需此文件也会自动连接。格式二选一：

```
SSID=网络名
PSK=密码
```

或只写两行：第一行网络名，第二行密码。兼容 Windows 换行、BOM、`#` 注释和空行；键名不分大小写、两侧可有空格；网络名和密码中间的空格原样保留，首尾空格会去掉（需要首尾空格时用双引号括住整个值）。密码留空或省略即开放网络；64 位十六进制按原始 WPA 密钥处理。格式不对或保存失败时文件保留在卡上，屏幕显示原因。密码不写入 `DEVCONN.TXT`、logcat 或屏幕，只记录 `wifi_seed_imported`、`wifi_seed_deleted=true/false` 这类状态。

网络选择顺序：`WIFI.TXT` → 应用保存的配置（应用私有目录 `files/NET.CFG`，以及持久的 `/data/SONYDEV/NET.CFG`）→ 相机已保存的 Wi-Fi 列表里的 `test-network` → 列表中第一个可用的 WPA2-PSK 或开放网络。连接沿用 0.6–0.8 在 A6300 上验证过的顺序：`addNetwork`／`updateNetwork` → `saveConfiguration` → `enableNetwork(id, true)` → `reconnect`。

插入可写的 SD 卡后，启动日志写在卡上的 `SONYLUT/DEVCONN.TXT`：机型、API、`Build.CPU_ABI`/`CPU_ABI2`、nativeLibraryDir，缺库时附目录清单，以及 Wi-Fi 和原生桥的启动阶段、Java 异常类型与堆栈。打开后如仍失败或退回拍摄画面，请用读卡器取出此文件。

## 网络配置

换网络最简单的方法是放一个新的 `WIFI.TXT`（见上）。从相机 Wi-Fi 列表导入时优先的 SSID 在 `src/io/github/englandlobster/sonydevconnect/ConnectActivity.java` 的 `NETWORK` 常量中。密码不写入源码、APK、日志或主机。

A6300 的 `/data/data` 与 `/data/system` 位于 RAM 盘；配置另存持久 `/data/SONYDEV/NET.CFG`，通过原生 bridge 访问。不要把配置文件加入 Git。

## 退出与构建

MENU 退出先让旧任务失效，确认 daemon 属于本包后停止 ADB，等待 Wi-Fi 关闭，再交回原生拍摄。主应用通过同签名 IPC 请求清理，使用平台 ResultReceiver 兼容旧 Android；失败保留错误状态，允许重试。不要绕过此回执直接退出相机应用。

在仓库根执行：

```sh
python3 scripts/bootstrap_dependencies.py --helper
bash dev-connect/build.sh
```

先按主应用 [构建说明](../docs/BUILD.md) 配好环境与同一签名密钥。输出 `dist/SonyDevConnect.apk`。复用固定 OpenMemories Tweak 0.11 的 `libtweak.so`、`libadbd.so`，Java Shell/NativeException 保留 JNI 类名和 MIT 许可。来源及固定摘要在 `dependencies.lock.json`。

历史设备日志和 OFF/ON、退出验收记录保留在本地工作区，已验证结论见 [状态](../docs/STATUS.md)。

## 0.6 重新进入恢复

Sony 原生退出可能保留 singleTask Activity。退出流程使用按访问代次隔离的 ExitVisit：重新启动 Intent 或离开前台后恢复，会解除上一轮退出状态；若清理仍在执行，先等清理完成再重连，并跳过已过时的原生退出请求。旧连接进度和退出回调按代次拒绝；原生退出在前台等待超过 15 秒时显示可重试状态。

主机测试覆盖同实例重入、清理期间重新打开、重复 Menu、迟到回调、失败重试和销毁；相机 MENU→原生拍摄→重新打开已获用户确认；同一 PID 的日志记录退出清理 1098ms、重入状态复位，并自动恢复 ADB/Telnet。
