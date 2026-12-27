package io.github.englandlobster.lutcamera;

/** User-facing startup guidance; technical stack traces remain in the SD report. */
final class CaptureStartupError {
    final String title,reason,action;
    private CaptureStartupError(String title,String reason,String action){this.title=title;this.reason=reason;this.action=action;}
    String message(){return reason+"\n\n"+action;}
    static CaptureStartupError from(Throwable error){
        Throwable cause=error;while(cause.getCause()!=null&&cause.getCause()!=cause)cause=cause.getCause();
        StringBuilder messages=new StringBuilder();
        for(Throwable item=error;item!=null;item=item.getCause()){
            messages.append(item.getMessage()).append('\n');if(item.getCause()==item)break;
        }
        String text=messages.toString();
        // A full or read-only storage is a definite cause, whatever step met it.
        StorageFault storage=StorageFault.of(error);
        if(storage!=null&&storage.why!=StorageFault.Why.REFUSED)return storage(storage);
        if(text.contains("RAW sequence refused")){
            String reason=text.contains("multi-shoot-nr=true")?I18n.t("相机的「多帧降噪」仍开着，应用自动关闭未成功；LUT 拍摄每次快门只能拍一张。")
                :I18n.t("相机拒绝了单张拍摄序列。相机当前设置可能让一次快门拍多张，LUT 拍摄只能用单张。");
            return new CaptureStartupError(I18n.t("相机未接受单张拍摄"),reason,I18n.t("请按 MENU 返回，在相机菜单关闭 ISO 里的多帧降噪、\n连拍／包围／HDR 后重新进入。若仍失败，请导出诊断日志。"));
        }
        if(text.contains("preview surface lost"))
            return new CaptureStartupError(I18n.t("取景界面连接中断"),I18n.t("相机启动后取景界面已被销毁。"),I18n.t("请按 MENU 返回 LUT 库后重新进入。\n若仍发生，请提供诊断文件。"));
        if(text.contains("preview surface callbacks unavailable"))
            return new CaptureStartupError(I18n.t("取景界面尚未就绪"),I18n.t("没有收到相机取景界面的就绪通知。"),I18n.t("请按 MENU 返回 LUT 库后重新进入。\n若仍发生，请提供诊断文件。"));
        if(text.contains("JPEG quality restore"))
            return new CaptureStartupError(I18n.t("无法恢复原生 JPEG 画质"),I18n.t("尚未读回拍摄前的机身设置。"),I18n.t("请返回 LUT 库后重试。\n若仍发生，请提供诊断文件。"));
        if(text.contains("JPEG quality")&&!text.contains("EXTRA FINE"))
            return new CaptureStartupError(I18n.t("无法设置 JPEG 画质"),I18n.t("相机未能提供或保持已选的 JPEG 画质。"),I18n.t("请退出应用，选择机内支持的最高 JPEG 画质。\n若仍发生，请提供诊断文件。"));
        if(text.contains("capture HDR enabled"))
            return new CaptureStartupError(I18n.t("请先关闭 HDR"),I18n.t("HDR 合成与当前 LUT 拍摄流程不能同时使用。"),I18n.t("MENU 返回 → 退出应用 → 相机菜单，\n关闭自动 HDR／HDR 绘画，再重新进入。"));
        if(text.contains("EXTRA FINE not advertised"))
            return new CaptureStartupError(I18n.t("相机未提供 EXTRA FINE"),I18n.t("当前固件没有提供所需的额外精细画质。"),I18n.t("请检查原生画质菜单是否有“额外精细”。\n若没有，请将诊断文件发给开发者。"));
        if(text.contains("EXTRA FINE")||text.contains("JPEG quality"))
            return new CaptureStartupError(I18n.t("无法设置额外精细画质"),I18n.t("应用自动设置 EXTRA FINE 未成功。"),I18n.t("请退出应用，将画质设为 JPEG／额外精细，\n然后重新进入 LUT Camera。"));
        if(text.contains("picture-size"))
            return new CaptureStartupError(I18n.t("无法设置照片尺寸"),I18n.t("相机未能提供与内存配置匹配的全尺寸照片。"),I18n.t("请退出应用，选择传感器原生比例和 L 尺寸。\n若仍失败，请导出诊断日志。"));
        if(text.contains("storage-fmt"))
            return new CaptureStartupError(I18n.t("无法切换 JPEG 格式"),I18n.t("应用自动从 RAW 切换为 JPEG 未成功。"),I18n.t("请退出应用，将文件格式设为 JPEG，\n然后重新进入 LUT Camera。"));
        if(text.contains("drive-mode"))
            return new CaptureStartupError(I18n.t("无法切换单张拍摄"),I18n.t("应用自动设置单张拍摄未成功。"),I18n.t("请退出应用，将拍摄模式设为单张，\n关闭连拍／包围曝光后重新进入。"));
        if(text.contains("automatic exposure")||text.contains("exposure parameter")||text.contains("exposure compensation"))
            return new CaptureStartupError(I18n.t("无法设置自动曝光"),I18n.t("应用未能启用 P 模式和自动 ISO。"),I18n.t("请退出应用，将模式转盘设为 P、ISO 自动，\n关闭 HDR 后重新进入 LUT Camera。"));
        if(text.contains("camera memory map missing"))
            return new CaptureStartupError(I18n.t("未找到机内拍摄配置"),I18n.t("机内没有与平台和像素规格匹配的拍摄配置文件。"),I18n.t("请返回 LUT 库并导出诊断日志。\n日志会记录缺少的配置名称。"));
        if(text.contains("camera memory map")||text.contains("invalid camera memory properties"))
            return new CaptureStartupError(I18n.t("机内拍摄配置异常"),I18n.t("机身配置文件无法读取或格式异常。"),I18n.t("请返回 LUT 库并导出诊断日志。\n日志会记录具体失败位置。"));
        if(text.contains("内存布局尚未适配")||text.contains("unvalidated platform"))
            return new CaptureStartupError(I18n.t("当前机型尚未适配"),I18n.t("当前版本无法使用这台相机的内存配置。"),I18n.t("请返回 LUT 库，并把诊断文件发给开发者。\n这不是 LUT 文件损坏。"));
        if(text.contains("device memory API missing")||text.contains("libcameraseq unavailable")||cause instanceof NoSuchMethodException||cause instanceof NoSuchFieldException||cause instanceof ClassNotFoundException||cause instanceof LinkageError)
            return new CaptureStartupError(I18n.t("相机接口不兼容"),I18n.t("当前固件缺少应用需要的拍摄接口。"),I18n.t("请返回 LUT 库，将诊断文件发给开发者。\n文件会记录机型和固件信息。"));
        if(text.contains("capture setting")||text.contains("capture parameter")||text.contains("EXTRA FINE")||text.contains("zoom capability")||text.contains("RAW requires disabled"))
            return new CaptureStartupError(I18n.t("拍摄参数设置失败"),I18n.t("相机未接受应用所需的拍摄设置。"),I18n.t("请退出应用，设为单张、JPEG、原生比例和 L 尺寸。\n若仍失败，请提供诊断文件。"));
        if(cause instanceof OutOfMemoryError||text.contains("cannot reserve"))
            return new CaptureStartupError(I18n.t("相机可用内存不足"),I18n.t("没有足够内存完成拍摄初始化。"),I18n.t("请退出应用后重新打开。\n若再次失败，请把诊断文件发给开发者。"));
        if(text.contains("DCIM directory unavailable"))
            return new CaptureStartupError(I18n.t("无法访问照片目录"),I18n.t("相机照片目录 DCIM 当前不可用。"),I18n.t("请退出应用，在原生相机中检查存储卡状态。\n已有照片请先备份；无需删除 LUT 或照片。"));
        if(text.contains("SD folder unavailable"))
            return new CaptureStartupError(I18n.t("没有读到存储卡"),I18n.t("相机现在没有提供存储卡，可能没插好或还在读卡。"),I18n.t("请重新插好存储卡，等存储灯熄灭后重试。"));
        if(storage!=null)return storage(storage);
        return new CaptureStartupError(I18n.t("未能开始拍摄"),I18n.t("相机在初始化拍摄时返回了错误。"),I18n.t("请按 MENU 返回 LUT 库。\n若再次失败，请把诊断文件发给开发者。"));
    }
    private static CaptureStartupError storage(StorageFault fault){return new CaptureStartupError(fault.title(),fault.reason(),fault.action());}
}
