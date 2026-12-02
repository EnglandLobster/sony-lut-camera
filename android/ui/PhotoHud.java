package io.github.englandlobster.lutcamera;

import android.content.Context;
import android.graphics.*;
import android.view.View;
import android.os.SystemClock;

/** Overlay only: never takes space away from the image or viewfinder. */
final class PhotoHud extends View {
    private static final String[] PROCESSING_LABELS={"拍摄","显影","调色","保存"};
    String mode="loading",name="LUT Camera",detail="正在准备拍摄",footer="",progress="",tag="";
    CaptureProgress.Stage processingStage=CaptureProgress.Stage.CAPTURE;
    boolean liveInfoVisible=true;
    String liveExposure="",liveCompensation="+0.0 EV",qualityLabel="",liveMode="P",liveIso="",liveWhiteBalance="";
    /** Active white balance shift ("A2 G1") over the WB readout; empty at 0,0. */
    String liveWhiteBalanceShift="";
    /** White balance shift grid {ab, gm, abMin, abMax, gmMin, gmMax} while it
     * is open, drawn in place of the list; null otherwise. */
    int[] shiftGrid;
    /** Viewfinder list: ISO/WB choices or focus settings. Null when closed. */
    String panelTitle;String[] panelRows,panelValues;int panelSelected;String panelHint="";
    /** Gallery only: the panel also draws outside live view (delete confirmation). */
    boolean reviewPanel;
    /** Background card write of a released shot ("写入中"), empty when none. */
    String writing="";
    /** Flexible-spot AF point in Sony's -1000..1000 frame coordinates. */
    boolean afVisible,afEditing;int afX,afY;
    /** Composition guides over the capture frame, in both DISP states. */
    CompositionGrid grid=CompositionGrid.OFF;
    /** Focus confirmation: 0 none, 1 in focus (green), 2 missed. Frames
     * are Sony-reported in-focus AF frames in -1000..1000 frame space. */
    static final int FOCUS_NONE=0,FOCUS_LOCKED=1,FOCUS_FAILED=2;
    static final int GREEN=0xff4cd964;
    int focusState;java.util.List<int[]> focusFrames=new java.util.ArrayList<int[]>();
    /** Luminance histograms: Sony's live analysis (before the LUT) and the
     * review image on screen (graded or original). Drawn at the lower left,
     * above the hint row, while the setting is on and information is shown. */
    boolean histogramEnabled;
    final LumaHistogram liveHistogram=new LumaHistogram(),reviewHistogram=new LumaHistogram();
    private final RectF histogramBox=new RectF();private final Rect histogramDirty=new Rect();
    /** Redraws only the histogram box once it has been drawn. */
    void histogramChanged(){if(histogramDirty.isEmpty())invalidate();else invalidate(histogramDirty);}
    CaptureReadout readout=new CaptureReadout();
    private String liveHint="",settingsNotice="";
    private final Runnable clearSettingsNotice=new Runnable(){public void run(){settingsNotice="";invalidate();}};
    void showSettingsNotice(String text){settingsNotice=text;removeCallbacks(clearSettingsNotice);postDelayed(clearSettingsNotice,10000);invalidate();}
    private boolean attached;
    private final DevelopingPreview developingPreview=new DevelopingPreview();
    private boolean animationQueued,imageDirty,wasMoving,fullFramePending=true;
    private String lastMode="";
    private long lastDevelopFrameAt,developFrames,developCpuNs,developMaxNs,developShot;
    void beginDeveloping(long shot,boolean enabled){
        endDeveloping();developingPreview.begin(shot,enabled);developShot=shot;
        developFrames=developCpuNs=developMaxNs=0;
    }
    void sourceDeveloping(long shot,DevelopingPreview.Source source){
        if(developingPreview.source(shot,source,SystemClock.uptimeMillis())){imageDirty=true;update();}
    }
    void gradedDeveloping(long shot,Bitmap bitmap){if(developingPreview.graded(shot,bitmap,SystemClock.uptimeMillis())){imageDirty=true;update();}}
    void endDeveloping(){
        stopAnimation();
        if(developFrames>0)android.util.Log.i("LutUI","develop_render shot="+developShot+" frames="+developFrames
                +" cpu_ms="+(developCpuNs/1000000.0)+" max_wall_ms="+(developMaxNs/1000000.0)+" bytes="+developingPreview.bytes());
        developFrames=0;developingPreview.end();fullFramePending=true;
    }
    private void stopAnimation(){removeCallbacks(animateDeveloping);animationQueued=false;lastDevelopFrameAt=0;wasMoving=false;}
    private boolean processingVisible(){return attached&&getVisibility()==VISIBLE&&getWindowVisibility()==VISIBLE&&mode.equals("processing");}
    private void requestDevelopFrame(){
        if(animationQueued||!processingVisible())return;
        animationQueued=true;postDelayed(animateDeveloping,Math.max(0,DevelopTimeline.FRAME_MS-(SystemClock.uptimeMillis()-lastDevelopFrameAt)));
    }
    private final RectF frame=new RectF();
    /** Draw-time scratch: no allocation per rounded box on API 10. */
    private final RectF box=new RectF(),shiftBox=new RectF();
    private LinearGradient abGradient,gmGradient;
    private RectF box(float l,float t,float r,float b){box.set(l,t,r,b);return box;}
    private final Runnable clearLiveHint=new Runnable(){public void run(){hideLiveHint();}};
    private final Runnable animateDeveloping=new Runnable(){public void run(){
        animationQueued=false;if(!processingVisible())return;
        lastDevelopFrameAt=SystemClock.uptimeMillis();
        boolean moving=developingPreview.moving(lastDevelopFrameAt);
        if(fullFramePending||getHeight()==0)invalidate();
        else{
            // Keep the static negative intact while the capture worker runs
            // LUT. Clock/stage ticks only damage the controls below the photo.
            int top=(int)((imageDirty||moving||wasMoving?76:390)*getHeight()/480f);
            invalidate(0,top,getWidth(),getHeight());
        }
        fullFramePending=false;imageDirty=false;wasMoving=moving;
        if(moving)requestDevelopFrame();
    }};
    /** Review: whether an original exists to compare against. */
    boolean hasOriginal=true;
    boolean original;float pixelAspect=1;private final Paint p=new Paint(3);
    PhotoHud(Context context){super(context);p.setTypeface(UiFont.get(context));}
    void update(){
        if(!mode.equals(lastMode)){fullFramePending=true;lastMode=mode;}
        if(processingVisible())requestDevelopFrame();
        else{stopAnimation();invalidate();}
    }
    void showLiveHint(String value){showPersistentLiveHint(value);postDelayed(clearLiveHint,3000);}
    void showPersistentLiveHint(String value){removeCallbacks(clearLiveHint);liveHint=value;invalidate();}
    void hideLiveHint(){removeCallbacks(clearLiveHint);liveHint="";invalidate();}
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();attached=true;fullFramePending=true;update();}
    @Override protected void onVisibilityChanged(View changed,int visibility){super.onVisibilityChanged(changed,visibility);if(changed==this){fullFramePending=true;update();}}
    @Override protected void onWindowVisibilityChanged(int visibility){super.onWindowVisibilityChanged(visibility);fullFramePending=true;update();}
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){super.onSizeChanged(w,h,oldw,oldh);fullFramePending=true;update();}
    @Override protected void onDetachedFromWindow(){attached=false;endDeveloping();removeCallbacks(clearLiveHint);super.onDetachedFromWindow();}
    private void chip(Canvas c,String value,float x,float y,float maxWidth,int size,boolean alignRight){
        String label=fit(value,maxWidth-20,size);float width=p.measureText(label)+20;
        float left=alignRight?x-width:x;
        p.setColor(0x900d1114);c.drawRoundRect(box(left,y,left+width,y+32),5,5,p);
        text(c,label,left+10,y+22,size,CameraPage.TEXT);
    }
    private void battery(Canvas c,float x,float y){
        int color=readout.battery>=0&&readout.battery<=15?CameraPage.ERROR:CameraPage.TEXT;
        p.setStyle(Paint.Style.FILL);p.setColor(0xc0000000);c.drawRect(x-2,y-2,x+29,y+15,p);
        p.setColor(color);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.5f);
        c.drawRect(x,y,x+24,y+13,p);p.setStyle(Paint.Style.FILL);c.drawRect(x+24,y+4,x+27,y+9,p);
        if(readout.battery>0)c.drawRect(x+3,y+3,x+3+18*readout.battery/100f,y+10,p);
        String label=readout.battery<0?"--%":readout.battery+"%";
        text(c,label,x+35,y+13,17,color);
        if(readout.charging)text(c,"+",x-12,y+13,16,CameraPage.ACCENT);
    }
    private void label(Canvas c,String value,float x,float y,int size,int color,Paint.Align align){
        p.setTextAlign(align);p.setTextSize(size);
        if(mode.equals("live")){
            p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2.5f);p.setStrokeJoin(Paint.Join.ROUND);p.setColor(0xe0000000);
            c.drawText(value,x,y,p);p.setStyle(Paint.Style.FILL);
        }
        p.setColor(color);c.drawText(value,x,y,p);
    }
    private void text(Canvas c,String value,float x,float y,int size,int color){label(c,value,x,y,size,color,Paint.Align.LEFT);}
    private void right(Canvas c,String value,float x,float y,int size,int color){label(c,value,x,y,size,color,Paint.Align.RIGHT);}
    private void center(Canvas c,String value,float x,float y,int size,int color){label(c,value,x,y,size,color,Paint.Align.CENTER);}
    private String fit(String s,float width,int size){p.setTextSize(size);if(p.measureText(s)<=width)return s;return s.substring(0,p.breakText(s,true,Math.max(0,width-p.measureText("…")),null))+"…";}
    private void developing(Canvas c,float w){
        float center=w/2,fw=Math.min(450,w-96),fh=fw*2/3,left=center-fw/2,top=77;
        frame.set(left,top,left+fw,top+fh);
        p.setStyle(Paint.Style.FILL);p.setColor(0xff101518);c.drawRect(frame,p);
        if(developingPreview.hasSource()&&!c.quickReject(frame,Canvas.EdgeType.BW)){
            long wall=System.nanoTime(),cpu=android.os.Debug.threadCpuTimeNanos();
            try{developingPreview.draw(c,frame,SystemClock.uptimeMillis());}
            catch(RuntimeException e){android.util.Log.w("LutUI","develop_draw_disabled",e);stopAnimation();developingPreview.end();}
            catch(OutOfMemoryError e){android.util.Log.w("LutUI","develop_draw_disabled",e);stopAnimation();developingPreview.end();}
            developCpuNs+=android.os.Debug.threadCpuTimeNanos()-cpu;
            developMaxNs=Math.max(developMaxNs,System.nanoTime()-wall);developFrames++;
        }
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1);p.setColor(0xff3c3b36);c.drawRect(frame,p);p.setStyle(Paint.Style.FILL);
        center(c,fit(detail,w-96,18),center,409,18,CameraPage.TEXT);
        int active=processingStage.ordinal();float track=Math.min(330,w-128),start=center-track/2,step=track/3,y=434;
        p.setStrokeWidth(1);p.setColor(CameraPage.LINE);c.drawLine(start,y,start+track,y,p);
        if(active>0){p.setColor(CameraPage.ACCENT);c.drawLine(start,y,start+step*active,y,p);}
        for(int i=0;i<4;i++){
            float x=start+step*i;boolean passed=i<=active;
            p.setColor(passed?CameraPage.ACCENT:CameraPage.LINE);c.drawCircle(x,y,i==active?4:2.5f,p);
            center(c,PROCESSING_LABELS[i],x,460,13,passed?CameraPage.TEXT:CameraPage.MUTED);
        }
        right(c,progress,w-28,409,17,CameraPage.ACCENT);
    }
    /** The 3:2 capture frame as shown full-height in the native finder. */
    private RectF imageFrame(float w){
        float h=Math.min(480,w*2/3),iw=h*3/2;
        return new RectF((w-iw)/2,(480-h)/2,(w+iw)/2,(480+h)/2);
    }
    /** Thin light lines with a dark edge so they read on bright and dark scenes. */
    private void grid(Canvas c,float w){
        float[][] lines=grid.lines();if(lines.length==0)return;
        RectF f=imageFrame(w);
        p.setStyle(Paint.Style.STROKE);p.setStrokeCap(Paint.Cap.BUTT);
        for(int pass=0;pass<2;pass++){
            p.setStrokeWidth(pass==0?3:1.2f);p.setColor(pass==0?0x50000000:0xb0ffffff);
            for(float[] l:lines)c.drawLine(f.left+l[0]*f.width(),f.top+l[1]*f.height(),f.left+l[2]*f.width(),f.top+l[3]*f.height(),p);
        }
        p.setStyle(Paint.Style.FILL);
    }
    private void afPoint(Canvas c,float w){
        RectF f=imageFrame(w);
        float cx=f.left+(afX+1000)*f.width()/2000f,cy=f.top+(afY+1000)*f.height()/2000f,r=afEditing?26:20;
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(afEditing?3:2);
        p.setColor(0xc0000000);c.drawRect(cx-r-1,cy-r-1,cx+r+1,cy+r+1,p);
        p.setColor(afEditing?CameraPage.ACCENT:focusState==FOCUS_LOCKED?GREEN:CameraPage.TEXT);c.drawRect(cx-r,cy-r,cx+r,cy+r,p);
        p.setStyle(Paint.Style.FILL);
    }
    /** Sony-style confirmation: green frames where the camera focused and a
     * green dot at the lower left; a miss says so in the same place. */
    private void focusConfirmation(Canvas c,float w){
        if(focusState==FOCUS_LOCKED){
            RectF f=imageFrame(w);
            p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2);
            for(int[] r:focusFrames){
                float l=f.left+(r[0]+1000)*f.width()/2000f,t=f.top+(r[1]+1000)*f.height()/2000f;
                float rr=f.left+(r[2]+1000)*f.width()/2000f,b=f.top+(r[3]+1000)*f.height()/2000f;
                p.setColor(0xc0000000);c.drawRect(l-1,t-1,rr+1,b+1,p);
                p.setColor(GREEN);c.drawRect(l,t,rr,b,p);
            }
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xc0000000);c.drawCircle(26,428,11,p);
            p.setColor(GREEN);c.drawCircle(26,428,9,p);
        }else if(focusState==FOCUS_FAILED){
            chip(c,"对焦失败",12,412,112,16,false);
        }
    }
    /** Lower left, clear of the hint chip (y 390) and focus marks (y 412+). */
    private void histogram(Canvas c,LumaHistogram h,float left,float bottom,float scale){
        if(!histogramEnabled||!h.valid())return;
        float top=bottom-HistogramGraphics.HEIGHT;
        HistogramGraphics.draw(c,p,histogramBox,h,left,top);
        float sx=scale/pixelAspect;
        histogramDirty.set((int)Math.floor(left*sx)-2,(int)Math.floor(top*scale)-2,
            (int)Math.ceil((left+HistogramGraphics.WIDTH)*sx)+2,(int)Math.ceil(bottom*scale)+2);
    }
    private void panel(Canvas c,float w){
        int rows=panelRows.length,visible=Math.min(rows,7);
        int first=Math.max(0,Math.min(rows-visible,panelSelected-visible/2));
        float pw=Math.min(300,w-40),left=w-pw-20,top=74,rowH=38,height=50+visible*rowH+(panelHint.length()>0?30:8);
        p.setStyle(Paint.Style.FILL);p.setColor(0xe60d1114);c.drawRoundRect(box(left,top,left+pw,top+height),8,8,p);
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1);p.setColor(CameraPage.LINE);c.drawRoundRect(box(left+.5f,top+.5f,left+pw-.5f,top+height-.5f),8,8,p);
        p.setStyle(Paint.Style.FILL);
        text(c,fit(panelTitle==null?"":panelTitle,pw-32,17),left+16,top+30,17,CameraPage.ACCENT);
        for(int i=0;i<visible;i++){
            int index=first+i;boolean focus=index==panelSelected;float y=top+44+i*rowH;
            if(focus){p.setColor(CameraPage.FOCUS);c.drawRoundRect(box(left+8,y,left+pw-8,y+rowH-4),6,6,p);
                p.setColor(CameraPage.ACCENT);c.drawRect(left+8,y+8,left+11,y+rowH-12,p);}
            String value=panelValues==null?"":panelValues[index];
            text(c,fit(panelRows[index],value.length()>0?pw*0.45f:pw-48,18),left+20,y+25,18,focus?CameraPage.TEXT:CameraPage.MUTED);
            if(value.length()>0)right(c,fit(focus?"← "+value+" →":value,pw*0.5f,17),left+pw-18,y+25,17,focus?CameraPage.ACCENT:CameraPage.MUTED);
        }
        if(rows>visible)right(c,(panelSelected+1)+"/"+rows,left+pw-16,top+30,14,CameraPage.MUTED);
        if(panelHint.length()>0)text(c,fit(panelHint,pw-32,14),left+16,top+height-12,14,CameraPage.MUTED);
    }
    /** Sony's A-B / G-M grid: G at the top, M at the bottom, B left, A right. */
    private void shiftPanel(Canvas c,float w){
        int ab=shiftGrid[0],gm=shiftGrid[1],abMin=shiftGrid[2],abMax=shiftGrid[3],gmMin=shiftGrid[4],gmMax=shiftGrid[5];
        int cols=Math.max(1,abMax-abMin+1),rows=Math.max(1,gmMax-gmMin+1);
        float pw=Math.min(300,w-40),left=w-pw-20,top=74,cell=Math.min(12,Math.min((pw-80)/cols,180f/rows));
        float gw=cell*cols,gh=cell*rows,gx=left+(pw-gw)/2,gy=top+64,height=64+gh+30+26+(panelHint.length()>0?30:8);
        p.setStyle(Paint.Style.FILL);p.setColor(0xe60d1114);c.drawRoundRect(box(left,top,left+pw,top+height),8,8,p);
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1);p.setColor(CameraPage.LINE);c.drawRoundRect(box(left+.5f,top+.5f,left+pw-.5f,top+height-.5f),8,8,p);
        p.setStyle(Paint.Style.FILL);
        text(c,fit(panelTitle==null?"":panelTitle,pw-32,17),left+16,top+30,17,CameraPage.ACCENT);
        RectF g=shiftBox;
        if(abGradient==null||g.left!=gx||g.top!=gy||g.right!=gx+gw||g.bottom!=gy+gh){
            // Built once per geometry, not on every key's redraw.
            g.set(gx,gy,gx+gw,gy+gh);
            abGradient=new LinearGradient(gx,0,gx+gw,0,0x803060ff,0x80ffa020,Shader.TileMode.CLAMP);
            gmGradient=new LinearGradient(0,gy,0,gy+gh,0x6040e060,0x60e040c0,Shader.TileMode.CLAMP);
        }
        p.setShader(abGradient);c.drawRect(g,p);
        p.setShader(gmGradient);c.drawRect(g,p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1);p.setColor(0x40ffffff);
        for(int i=1;i<cols;i++)c.drawLine(gx+i*cell,gy,gx+i*cell,gy+gh,p);
        for(int i=1;i<rows;i++)c.drawLine(gx,gy+i*cell,gx+gw,gy+i*cell,p);
        p.setColor(0xb0ffffff);
        float zx=gx+(0-abMin+.5f)*cell,zy=gy+(0-gmMin+.5f)*cell;
        c.drawLine(zx,gy,zx,gy+gh,p);c.drawLine(gx,zy,gx+gw,zy,p);
        p.setColor(CameraPage.LINE);c.drawRect(g,p);
        float mx=gx+(ab-abMin+.5f)*cell,my=gy+(gm-gmMin+.5f)*cell;
        p.setStyle(Paint.Style.FILL);p.setColor(0xe0000000);c.drawCircle(mx,my,cell*.55f+2,p);
        p.setColor(CameraPage.ACCENT);c.drawCircle(mx,my,cell*.55f,p);
        center(c,"G",gx+gw/2,gy-6,15,CameraPage.TEXT);center(c,"M",gx+gw/2,gy+gh+17,15,CameraPage.TEXT);
        right(c,"B",gx-8,gy+gh/2+6,15,CameraPage.TEXT);text(c,"A",gx+gw+8,gy+gh/2+6,15,CameraPage.TEXT);
        center(c,new WhiteBalanceShift.Value(ab,gm).readout(),left+pw/2,gy+gh+46,17,CameraPage.TEXT);
        if(panelHint.length()>0)text(c,fit(panelHint,pw-32,14),left+16,top+height-12,14,CameraPage.MUTED);
    }
    @Override protected void onDraw(Canvas c){float scale=getHeight()/480f;if(scale<=0)return;float w=getWidth()*pixelAspect/scale;
        c.save();c.scale(scale/pixelAspect,scale);
        boolean full=mode.equals("processing")||mode.equals("loading")||mode.equals("error");
        histogramDirty.setEmpty();
        if(full){
            p.setColor(CameraPage.BG);c.drawRect(0,0,w,480,p);
            text(c,"LUT CAMERA",28,36,15,CameraPage.ACCENT);right(c,fit(name,w/2-50,16),w-28,36,16,CameraPage.MUTED);
            p.setColor(CameraPage.LINE);c.drawRect(28,54,w-28,55,p);
            if(mode.equals("processing"))developing(c,w);
            else{
                text(c,fit(detail,w-72,29),36,194,29,mode.equals("error")?CameraPage.ERROR:CameraPage.TEXT);
                if(mode.equals("error")){
                    p.setTextSize(19);int line=0;
                    for(String paragraph:progress.split("\n",-1)){
                        if(paragraph.length()==0){line++;continue;}
                        while(paragraph.length()>0&&line<6){
                            int count=p.breakText(paragraph,true,w-72,null);if(count<1)break;
                            text(c,paragraph.substring(0,count),36,244+line*28,19,CameraPage.TEXT);
                            paragraph=paragraph.substring(count);line++;
                        }
                    }
                }else text(c,fit(progress,w-72,19),36,244,19,CameraPage.ACCENT);
                if(!mode.equals("error"))text(c,fit(name,w-72,17),36,286,17,CameraPage.MUTED);
                text(c,fit(footer,w-72,17),36,443,17,CameraPage.MUTED);
            }
            if(reviewPanel&&panelRows!=null&&!mode.equals("processing"))panel(c,w);
        }else if(mode.equals("live")){ 
            // Camera-style edge readouts, with outlined text instead of
            // full-width bars. The native preview geometry is unchanged.
            grid(c,w);
            if(afVisible)afPoint(c,w);
            focusConfirmation(c,w);
            if(liveInfoVisible){
                histogram(c,liveHistogram,12,382,scale);
                text(c,liveMode,14,34,24,CameraPage.ACCENT);
                text(c,fit(name,w-180,18),48,31,18,CameraPage.TEXT);
                text(c,fit(qualityLabel,w-180,16),48,55,16,CameraPage.MUTED);
                battery(c,w-104,17);
                String[] values={readout.shutterText(),readout.apertureText(),liveIso.length()>0?liveIso:readout.isoText(),
                    liveCompensation,liveWhiteBalance};
                float cell=w/values.length;
                for(int i=0;i<values.length;i++)center(c,fit(values[i],cell-16,21),cell*(i+.5f),463,21,CameraPage.TEXT);
                if(liveWhiteBalanceShift.length()>0)center(c,fit(liveWhiteBalanceShift,cell-16,16),cell*(values.length-.5f),438,16,CameraPage.ACCENT);
            }
            if(settingsNotice.length()>0){
                p.setTextSize(17);String remaining=settingsNotice;int line=0;
                while(remaining.length()>0&&line<4){
                    int count=p.breakText(remaining,true,w-72,null);if(count<1)break;
                    chip(c,remaining.substring(0,count),24,78+line*30,w-48,17,false);
                    remaining=remaining.substring(count);line++;
                }
                chip(c,"仅本次拍摄生效，退出后恢复",24,78+line*30,w-48,16,false);
            }
            if(writing.length()>0)chip(c,writing,w-12,64,w/2,16,true);
            if(shiftGrid!=null)shiftPanel(c,w);
            else if(panelRows!=null)panel(c,w);
            if(liveHint.length()>0)chip(c,liveHint,12,390,w-24,16,false);
        }else{
            boolean hasDetail=detail.length()>0,hasTag=tag.length()>0;
            p.setColor(0xd80d1114);c.drawRect(0,0,w,64,p);
            if(hasDetail||footer.length()>0)c.drawRect(0,hasDetail?392:436,w,480,p);
            text(c,"LUT",24,25,13,CameraPage.ACCENT);text(c,fit(name,w-(hasTag?230:48),21),24,51,21,CameraPage.TEXT);
            if(hasTag)right(c,fit(tag,180,18),w-24,41,18,CameraPage.ACCENT);
            if(mode.equals("review"))histogram(c,reviewHistogram,24,(hasDetail?392:footer.length()>0?436:480)-12,scale);
            if(hasDetail)text(c,fit(detail,w-48,18),24,424,18,CameraPage.TEXT);
            text(c,fit(footer,w-48,15),24,hasDetail?456:463,15,CameraPage.MUTED);
            if(mode.equals("review")&&hasOriginal){
                float x=24,y=78,bw=184,bh=35;
                p.setColor(0xe0181e22);c.drawRoundRect(box(x,y,x+bw,y+bh),6,6,p);
                p.setColor(original?0xff4a5155:0x00000000);c.drawRoundRect(box(x,y,x+bw/2,y+bh),6,6,p);
                p.setColor(original?0x00000000:CameraPage.ACCENT);c.drawRoundRect(box(x+bw/2,y,x+bw,y+bh),6,6,p);
                center(c,"原片",x+bw/4,y+24,16,original?CameraPage.TEXT:CameraPage.MUTED);
                center(c,"LUT 成片",x+bw*3/4,y+24,16,original?CameraPage.MUTED:CameraPage.BG);
            }
            if(writing.length()>0)chip(c,writing,w-12,72,w/2,16,true);
            if(reviewPanel&&panelRows!=null)panel(c,w);
        }
        c.restore();
    }
}
