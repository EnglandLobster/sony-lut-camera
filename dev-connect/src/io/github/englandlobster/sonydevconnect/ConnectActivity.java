package io.github.englandlobster.sonydevconnect;

import android.app.Activity;
import android.content.Intent;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.net.wifi.SupplicantState;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import android.text.format.Formatter;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.github.ma1co.openmemories.tweak.Shell;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.List;
import java.util.Properties;

/** Explicitly opened development connector; no boot receiver or camera API. */
public final class ConnectActivity extends Activity {
    /** Preferred network when importing from the camera's saved Wi-Fi list. */
    private static final String NETWORK = "test-network";
    // /data/system and /data/data are RAM disks on this A6300. /data itself is
    // persistent flash. Use our own 8.3 directory and owner-only profile.
    private static final File DIR = new File("/data/SONYDEV");
    private static final File PROFILE = new File(DIR,"NET.CFG");
    /** App-private copy (0600). Persistent on bodies whose /data/data is flash;
     * also covers the rest of this boot if the root copy cannot be written. */
    private static final String LOCAL_PROFILE = "NET.CFG";
    private final Handler ui = new Handler();
    private HandlerThread thread;
    private Handler work;
    private WifiManager wifi;
    private TextView status;
    private Button reconnect;
    private volatile boolean destroyed, busy;
    private final ExitVisit visit=new ExitVisit();
    private boolean foreground;
    private Runnable exitTimeout;
    private static final ConnectionGate GATE = DebugLifecycle.GATE;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        StartupDiagnostics.phase("activity_create");
        try {
            createPage();
        } catch (RuntimeException | LinkageError error) {
            boolean saved = StartupDiagnostics.failure("activity_create_failed", error);
            reconnect = null;
            TextView fallback = new TextView(this);
            fallback.setTextSize(17);
            fallback.setText(startupError(error, saved));
            setContentView(fallback);
        }
    }

    private void createPage() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout page = new LinearLayout(this); page.setOrientation(LinearLayout.VERTICAL); page.setPadding(16,10,16,10);
        TextView title = new TextView(this); title.setText("测试连接"); title.setTextSize(23); page.addView(title);
        status = new TextView(this); status.setTextSize(17); status.setText("正在准备连接…"); page.addView(status,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout buttons = new LinearLayout(this);
        reconnect = new Button(this); reconnect.setText("重新连接"); reconnect.setOnClickListener(new View.OnClickListener(){public void onClick(View v){connect();}});
        buttons.addView(reconnect,new LinearLayout.LayoutParams(0,-2,1));
        Button capture = new Button(this); capture.setText("打开 LUT Camera"); capture.setOnClickListener(new View.OnClickListener(){public void onClick(View v){
            if(busy||visit.exiting())return;
            Intent next=getPackageManager().getLaunchIntentForPackage("io.github.englandlobster.lutcamera");
            if(next==null)next=getPackageManager().getLaunchIntentForPackage("io.github.englandlobster.sonylutprobe"); // releases before 0.9.1
            if(next!=null)startActivity(next);else show("未安装 LUT Camera");
        }}); buttons.addView(capture,new LinearLayout.LayoutParams(0,-2,1)); page.addView(buttons); setContentView(page);
        StartupDiagnostics.phase("activity_page_ready");
    }

    private static String startupError(Throwable error, boolean saved) {
        return "连接未能启动\n" + error.getClass().getSimpleName() + "\n"
            + (saved ? "诊断已写入 SD 卡：" + StartupDiagnostics.CARD_PATH : "未能写入诊断，请检查 SD 卡。");
    }

    private void prepareConnection() throws IOException {
        StartupDiagnostics.phase("wifi_service_begin");
        wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        if (wifi == null) throw new IOException("无法访问 Wi-Fi 服务");
        StartupDiagnostics.phase("worker_start");
        thread = new HandlerThread("dev-connect");
        thread.start();
        work = new Handler(thread.getLooper());
    }
    private void show(final String message){ui.post(new Runnable(){public void run(){if(!destroyed&&!visit.exiting())status.setText(message);}});}
    private void show(final long token,final String message){ui.post(new Runnable(){public void run(){if(!destroyed&&!visit.exiting()&&GATE.active(token))status.setText(message);}});}
    private void connect(){
        if(busy||destroyed||visit.exiting()||reconnect==null)return;
        if (work == null) {
            try {
                prepareConnection();
            } catch (IOException | RuntimeException | LinkageError error) {
                if (thread != null) thread.quit();
                status.setText(startupError(error, StartupDiagnostics.failure("connection_setup_failed", error)));
                return;
            }
        }
        final long token;
        try{token=GATE.begin();}catch(ConnectionGate.Cancelled e){return;}
        busy=true; reconnect.setEnabled(false);
        work.post(new Runnable(){public void run(){try{runConnection(token);}catch(ConnectionGate.Cancelled e){
            android.util.Log.i("SonyDevConnect","connection_cancelled_for_suspend");
        }catch(Exception | LinkageError e){
            boolean saved = StartupDiagnostics.failure("connection_failed", e);
            String message = e instanceof IOException ? "连接未完成\n" + e.getMessage()
                : startupError(e, saved);
            show(token, message + "\n可按“重新连接”重试。");
        }finally{busy=false;ui.post(new Runnable(){public void run(){if(!destroyed&&!visit.exiting()&&GATE.active(token))reconnect.setEnabled(true);}});}}});
    }
    private void runConnection(final long token) throws Exception {
        GATE.check(token);
        String seedNote="";
        WpaProfile profile=null;
        // 1. One-shot SONYLUT/WIFI.TXT: store privately, then wipe it from the card.
        StartupDiagnostics.phase("wifi_seed_check");
        WifiSeed.Result seed=WifiSeed.importFrom(seedFile(),new WifiSeed.Store(){public void save(WpaProfile p)throws Exception{saveProfile(p);}},
            new WifiSeed.Journal(){public void phase(String event){StartupDiagnostics.phase(event);}});
        if(seed!=null){
            profile=seed.profile;
            seedNote=seed.deleted?"\n已导入 WIFI.TXT 并从卡上删除。":"\n已导入 WIFI.TXT，但未能删除，请用读卡器删掉 SONYLUT/WIFI.TXT。";
        }
        GATE.check(token);
        // 2. Our own saved profile.
        if(profile==null){
            StartupDiagnostics.phase("native_profile_load_begin");
            profile=loadProfile();
            StartupDiagnostics.phase("native_profile_load_returned found="+(profile!=null));
            if(profile!=null)android.util.Log.i("SonyDevConnect","profile_loaded persistent=true");
        }
        GATE.check(token);
        if(profile==null){
            // 3. First run on this body: import from the camera's own saved
            // Wi-Fi list (it does not have to be connected right now). Prefer
            // the test network, else the first usable saved network.
            StartupDiagnostics.phase("native_profile_import_begin");
            show(token,"正在读取相机已保存的 Wi-Fi…");
            profile=importSaved();
            if(profile==null&&!wifi.isWifiEnabled()){
                // Some bodies only write the supplicant list once Wi-Fi is on.
                enableWifi(token);
                profile=importSaved();
            }
            if(profile==null){
                StartupDiagnostics.phase("native_profile_import_not_saved");
                throw new IOException("首次设置：相机里还没有保存可用的 Wi-Fi。\n请在 SD 卡 SONYLUT 文件夹放入 WIFI.TXT（第一行 SSID=网络名，第二行 PSK=密码），或先在相机的 Wi-Fi 设置里连接一次，再打开此应用。");
            }
            saveProfile(profile);
            StartupDiagnostics.phase("native_profile_import_returned");
            android.util.Log.i("SonyDevConnect","profile_saved persistent=true");
        }
        GATE.check(token);
        final WpaProfile selected=profile;
        final String name=selected.name();
        StartupDiagnostics.phase("wifi_connect_begin security="+(selected.isOpen()?"open":"wpa-psk")+" seed="+(seed!=null));
        enableWifi(token);
        WifiInfo current=wifi.getConnectionInfo();
        if(!connected(current,name)){
            show(token,"正在连接 "+name+"…"+seedNote);
            GATE.mutate(token,new ConnectionGate.Action(){public void run()throws Exception{
                // Same sequence as 0.6–0.8 on the A6300 (API 16 and API 10):
                // add or update, save, enable with disableOthers, reconnect.
                WifiConfiguration config=new WifiConfiguration();config.SSID=selected.ssid;
                if(selected.isOpen()){
                    config.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
                }else{
                    config.preSharedKey=selected.psk;
                    config.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
                }
                List<WifiConfiguration> known=wifi.getConfiguredNetworks();
                if(known!=null)for(WifiConfiguration c:known)if(selected.ssid.equals(c.SSID)){config.networkId=c.networkId;break;}
                int id=config.networkId<0?wifi.addNetwork(config):wifi.updateNetwork(config);
                if(id<0)throw new IOException("系统未接受网络配置");
                if(!wifi.saveConfiguration())throw new IOException("系统未保存网络配置");
                if(!wifi.enableNetwork(id,true)||!wifi.reconnect())throw new IOException("系统未启动网络连接");
            }});
        }
        long end=SystemClock.elapsedRealtime()+25000;
        while(!destroyed&&GATE.active(token)&&SystemClock.elapsedRealtime()<end){
            current=wifi.getConnectionInfo();
            if(connected(current,name))break;
            SystemClock.sleep(250);
        }
        GATE.check(token);
        if(destroyed)return;
        if(!connected(current,name))throw new IOException("连接 "+name+" 超时；请检查 AP 是否开启、密码是否正确"+seedNote);
        show(token,"Wi-Fi 已连接，正在启动调试服务…");
        StartupDiagnostics.phase("native_daemons_begin");
        GATE.mutate(token,new ConnectionGate.Action(){public void run()throws Exception{
            NativeLibs.requireTweak();
            if(!listening(23))Shell.exec("busybox telnetd -l sh");
            if(!listening(5555))Shell.execAndroid(quote(NativeLibs.executable(ConnectActivity.this,"libadbd.so"))+" &");
        }});
        end=SystemClock.elapsedRealtime()+5000;
        boolean adb=false,telnet=false;
        do{adb=listening(5555);telnet=listening(23);if(adb&&telnet)break;SystemClock.sleep(150);}while(SystemClock.elapsedRealtime()<end&&!destroyed&&GATE.active(token));
        GATE.check(token);
        if(!adb||!telnet)throw new IOException("Wi-Fi 已连接，但调试服务未全部就绪");
        StartupDiagnostics.phase("connection_ready");
        String ip=Formatter.formatIpAddress(current.getIpAddress());
        android.util.Log.i("SonyDevConnect","ready ip="+ip+" adb=5555 telnet=23");
        show(token,"已连接 "+name+"\nIP："+ip+"\nADB 5555  ·  Telnet 23\n下次打开此应用会自动连接。"+seedNote);
    }
    private void enableWifi(long token) throws Exception {
        if(wifi.isWifiEnabled())return;
        show(token,"正在开启 Wi-Fi…");
        GATE.mutate(token,new ConnectionGate.Action(){public void run()throws Exception{
            if(!wifi.setWifiEnabled(true))throw new IOException("Wi-Fi 开启请求被拒绝");
        }});
        long end=SystemClock.elapsedRealtime()+12000;
        while(!wifi.isWifiEnabled()&&SystemClock.elapsedRealtime()<end&&!destroyed&&GATE.active(token))SystemClock.sleep(200);
        GATE.check(token);
        if(!wifi.isWifiEnabled())throw new IOException("Wi-Fi 开启超时");
    }
    /** SONYLUT/WIFI.TXT on the card, matched case-insensitively; null without a card. */
    private static File seedFile(){
        File exact=StartupDiagnostics.cardFile(WifiSeed.CARD_PATH);
        if(exact==null||exact.isFile())return exact;
        File[] names=exact.getParentFile().listFiles();
        if(names!=null)for(File f:names)if(f.getName().equalsIgnoreCase(exact.getName())&&f.isFile())return f;
        return exact;
    }
    /** Test network, else the first usable network, from the camera's saved
     * supplicant list; null if none. */
    private WpaProfile importSaved() throws Exception {
        final File ready=new File(getCacheDir(),"NET.IN");
        if(ready.exists()&&!ready.delete())throw new IOException("无法清理导入临时文件");
        try{
            RootTask.copyToPrivate(this,"/android/data/system/wpa_supplicant.conf",ready,true);
            if(!ready.isFile())return null;
            if(ready.length()>65536)throw new IOException("网络配置过大");
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();FileInputStream in=new FileInputStream(ready);
            try{byte[] buf=new byte[2048];int n;while((n=in.read(buf))>0){bytes.write(buf,0,n);if(bytes.size()>65536)throw new IOException("网络配置过大");}}finally{in.close();}
            String conf=new String(bytes.toByteArray(),"UTF-8");
            WpaProfile found=WpaProfile.find(conf,NETWORK);
            if(found!=null){StartupDiagnostics.phase("native_profile_import_found source=test_network");return found;}
            found=WpaProfile.firstUsable(conf);
            if(found!=null)StartupDiagnostics.phase("native_profile_import_found source=first_usable security="+(found.isOpen()?"open":"wpa-psk"));
            return found;
        }finally{ready.delete();}
    }
    /** App-private copy first (newest if the root copy failed), then the root copy. */
    private WpaProfile loadProfile() throws Exception {
        File local=new File(getFilesDir(),LOCAL_PROFILE);
        if(local.isFile()){
            try{
                WpaProfile p=readProfile(local);
                StartupDiagnostics.phase("profile_source=local");
                return p;
            }catch(IOException broken){
                StartupDiagnostics.phase("profile_local_invalid");
                local.delete();
            }
        }
        WpaProfile p=load();
        if(p!=null)StartupDiagnostics.phase("profile_source=root");
        return p;
    }
    private static WpaProfile readProfile(File file) throws IOException {
        if(file.length()>2048)throw new IOException("保存的网络配置格式不正确");
        Properties p=new Properties();FileInputStream in=new FileInputStream(file);try{p.load(in);}finally{in.close();}
        return WpaProfile.fromProperties(p);
    }
    /** Root copy on persistent flash plus the app-private copy. Succeeds if
     * either is written; the local copy is removed first so a stale one can
     * never shadow a newer root copy. */
    private void saveProfile(WpaProfile profile) throws Exception {
        File local=new File(getFilesDir(),LOCAL_PROFILE);
        local.delete();
        Throwable rootError=null;
        try{save(profile);StartupDiagnostics.phase("profile_saved_root=true");}
        catch(Exception | LinkageError error){
            rootError=error;
            StartupDiagnostics.phase("profile_saved_root=false type="+error.getClass().getName());
        }
        boolean localSaved=false;
        File next=new File(getFilesDir(),"NET.NEW");
        try{
            FileOutputStream out=openFileOutput(next.getName(),MODE_PRIVATE);
            try{profile.properties().store(out,"Sony development network");out.flush();out.getFD().sync();}finally{out.close();}
            localSaved=next.renameTo(local);
        }catch(IOException error){
            localSaved=false;
        }finally{next.delete();}
        StartupDiagnostics.phase("profile_saved_local="+localSaved);
        if(rootError!=null&&!localSaved){
            if(rootError instanceof Exception)throw (Exception)rootError;
            throw (Error)rootError;
        }
    }
    private WpaProfile load() throws Exception {
        File privateCopy=new File(getCacheDir(),"LOAD.CFG");
        try{
            // This flash mount assigns uid=system regardless of chown. Keep
            // 0700/0600 there and use the root bridge; never make it world-readable.
            RootTask.copyToPrivate(this,RootTask.nativePath(PROFILE),privateCopy,true);
            if(!privateCopy.isFile())return null;
            if(privateCopy.length()>2048)throw new IOException("保存的网络配置格式不正确");
            return readProfile(privateCopy);
        }finally{privateCopy.delete();}
    }
    private void save(WpaProfile profile) throws Exception {
        File next=new File(getCacheDir(),"SAVE.CFG");
        try{
            FileOutputStream out=new FileOutputStream(next);try{profile.properties().store(out,"Sony development network");out.flush();}finally{out.close();}
            String dir=quote(RootTask.nativePath(DIR)),temp=quote(RootTask.nativePath(new File(DIR,"NET.NEW")));
            RootTask.run(this,"umask 077 && mkdir -p "+dir+" && chmod 700 "+dir+
                " && cp "+quote(RootTask.nativePath(next))+" "+temp+" && chmod 600 "+temp+
                " && sync && mv "+temp+" "+quote(RootTask.nativePath(PROFILE))+" && sync");
        }finally{next.delete();}
    }
    private static String quote(String value){return "'"+value.replace("'","'\\''")+"'";}
    private static String cleanSsid(String value){if(value==null)return "";try{return WpaProfile.unquote(value);}catch(IOException e){return value;}}
    private static boolean connected(WifiInfo info,String name){return info!=null&&info.getIpAddress()!=0&&info.getSupplicantState()==SupplicantState.COMPLETED&&name.equals(cleanSsid(info.getSSID()));}
    private boolean listening(int port){Socket socket=new Socket();try{socket.connect(new InetSocketAddress("127.0.0.1",port),400);return true;}catch(IOException e){return false;}finally{try{socket.close();}catch(IOException e){}}}
    private void enterVisit(boolean explicitLaunch){
        boolean recovered=visit.enter(explicitLaunch);
        if(recovered){
            if(exitTimeout!=null)ui.removeCallbacks(exitTimeout);
            status.setText("正在恢复连接…");reconnect.setEnabled(true);
            android.util.Log.i("SonyDevConnect","foreground_reentry exit_state_reset=true");
        }
        if(!visit.exiting()){GATE.resume();connect();}
    }
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);setIntent(intent);enterVisit(true);
    }
    @Override protected void onResume(){super.onResume();foreground=true;enterVisit(false);}
    @Override protected void onPause(){foreground=false;visit.leftForeground();super.onPause();}
    private void exitFailed(long token,String message){
        if(destroyed||!visit.fail(token))return;
        if(exitTimeout!=null)ui.removeCallbacks(exitTimeout);
        GATE.resume();reconnect.setEnabled(true);status.setText(message);
    }
    @Override public void finish(){
        if(visit.exiting())return;
        if(work==null||destroyed){super.finish();return;}
        final long token=visit.begin();
        GATE.suspend();reconnect.setEnabled(false);status.setText("正在返回拍摄…");
        android.util.Log.i("SonyDevConnect","user_exit cleanup_begin");
        work.post(new Runnable(){public void run(){
            try{
                DebugLifecycle.stopLink(ConnectActivity.this,"user_exit",true);
                ui.post(new Runnable(){public void run(){
                    if(destroyed)return;
                    ExitVisit.Completion completion=visit.cleaned(token);
                    if(completion==ExitVisit.Completion.STALE)return;
                    if(completion==ExitVisit.Completion.RECONNECT){
                        android.util.Log.i("SonyDevConnect","reopen_after_cleanup obsolete_exit_skipped=true");
                        enterVisit(false);return;
                    }
                    try{
                        Class<?> type=Class.forName("android.app.DAConnectionManager");
                        Object manager=type.getConstructor(android.content.Context.class).newInstance(ConnectActivity.this);
                        android.util.Log.i("SonyDevConnect","user_exit native_finish_requested");
                        type.getMethod("finish").invoke(manager);
                        exitTimeout=new Runnable(){public void run(){
                            if(foreground&&visit.waitingForNative(token)){
                                android.util.Log.e("SonyDevConnect","user_exit native_finish_timeout");
                                exitFailed(token,"相机未完成退出\n可点重新连接恢复调试，或按 Menu 重试。");
                            }
                        }};
                        ui.postDelayed(exitTimeout,15000);
                    }catch(Exception error){
                        android.util.Log.e("SonyDevConnect","user_exit native_finish_failed",error);
                        exitFailed(token,"相机未完成退出\n可点重新连接恢复调试，或按 Menu 重试。");
                    }
                }});
            }catch(final Exception error){
                android.util.Log.e("SonyDevConnect","user_exit cleanup_failed type="+error.getClass().getSimpleName());
                ui.post(new Runnable(){public void run(){exitFailed(token,"未完成退出\n"+
                    (error instanceof IOException?error.getMessage():"清理连接时发生错误")+
                    "\n可按 Menu 重试，或点“重新连接”恢复调试。");}});
            }
        }});
    }
    @Override protected void onDestroy(){destroyed=true;visit.destroy();if(exitTimeout!=null)ui.removeCallbacks(exitTimeout);if(thread!=null)thread.quit();super.onDestroy();}
    @Override public boolean onKeyDown(int key,KeyEvent event){if(key==KeyEvent.KEYCODE_MENU){finish();return true;}return super.onKeyDown(key,event);}
}
