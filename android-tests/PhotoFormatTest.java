package io.github.englandlobster.lutcamera;

import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

public final class PhotoFormatTest {
    private static final PhotoFormat.Choice DEFAULTS = new PhotoFormat.Choice(null,null,null);
    private static final CaptureGeometry FULL = new CaptureGeometry(7952,5304);
    private static final String SIZE=PhotoFormat.SIZE, ASPECT=PhotoFormat.ASPECT;
    private static final String PICTURE=PhotoFormat.PICTURE, QUALITY=PhotoFormat.QUALITY;
    private static final String M=PhotoFormat.MEDIUM;
    private static final FilterStorePolicy MODERN=FilterStorePolicy.forPlatform("2.15");

    private static void check(boolean yes,String message){
        if(!yes)throw new AssertionError(message);
    }

    private static Map<String,String> profile(boolean compact,boolean nativeFourThree,boolean extraFine){
        Map<String,String> p=new LinkedHashMap<String,String>();
        p.put("drive-mode","single");
        p.put("storage-fmt","jpeg");
        p.put(ASPECT,nativeFourThree?"4:3":"3:2");
        p.put(ASPECT+"-values",compact?"4:3,3:2,16:9,1:1":"3:2,16:9");
        p.put(SIZE,"large");
        p.put(SIZE+"-values","small, midium,large,vga,medium");
        p.put(QUALITY,"50");
        p.put(QUALITY+"-values",extraFine?"25,95,50":"50,25");
        p.put(PhotoFormat.APS_C,"off");
        p.put("image-pixel-size-l-3-2",nativeFourThree?"5184x3456":"7952x5304");
        p.put("image-pixel-size-m-3-2","5168x3448");
        p.put("image-pixel-size-s-3-2","3984x2656");
        p.put("image-pixel-size-l-16-9",nativeFourThree?"5184x2920":"7952x4472");
        p.put("image-pixel-size-m-16-9","5168x2912");
        p.put("image-pixel-size-s-16-9","3984x2240");
        if(compact){
            p.put("image-pixel-size-l-4-3",nativeFourThree?"5184x3888":"7104x5328");
            p.put("image-pixel-size-m-4-3","4000x3000");
            p.put("image-pixel-size-s-4-3","2400x1800");
            p.put("image-pixel-size-l-1-1",nativeFourThree?"3888x3888":"5304x5304");
            p.put("image-pixel-size-m-1-1","3448x3448");
            p.put("image-pixel-size-s-1-1","2656x2656");
        }
        p.put(PICTURE,p.get("image-pixel-size-l-"+p.get(ASPECT).replace(':','-')));
        p.put(PICTURE+"-values",p.get(PICTURE)+",5168x3448,3984x2656,"+p.get("image-pixel-size-l-16-9"));
        return p;
    }

    private static void profiles(){
        // Synthetic profiles reflect the capability groups from the feasibility report.
        String[] bodies={
            "ILCE-7","ILCE-7M2","ILCE-7R","ILCE-7RM2","ILCE-7S","ILCE-7SM2",
            "ILCE-5000","ILCE-5100","ILCE-6000","ILCE-6300","ILCE-6500",
            "DSC-RX100M3","DSC-RX100M4","DSC-RX100M5","DSC-RX10M2","DSC-RX10M3","DSC-RX1RM2",
            "DSC-HX60","DSC-HX60V","DSC-HX90","DSC-HX90V","DSC-HX400","DSC-HX400V","DSC-WX500"
        };
        for(int i=0;i<bodies.length;i++){
            boolean compact=i>=11;
            boolean nativeFourThree=i>=17;
            boolean extraFine=i<6||i>=9&&i<17;
            PhotoFormat f=new PhotoFormat(profile(compact,nativeFourThree,extraFine),null,MODERN);
            PhotoFormat.Choice choice=f.resolve(DEFAULTS);
            check(f.aspects.size()==(compact?4:2),bodies[i]+" aspect capabilities");
            check(choice.aspect.equals(nativeFourThree?"4:3":"3:2"),bodies[i]+" native aspect");
            check(choice.size.equals("large")&&choice.quality.equals(extraFine?"95":"50"),bodies[i]+" defaults");
            check(f.qualities.size()==(extraFine?3:2),bodies[i]+" quality capabilities");
            check(f.sizes(choice.aspect).equals(Arrays.asList("large","midium","small")),bodies[i]+" Sony size spelling");
            PhotoFormat.Choice picked=f.resolve(new PhotoFormat.Choice("16:9",M,"25"));
            check(f.patch(picked).size()==2&&M.equals(f.patch(picked).get(SIZE)),bodies[i]+" logical patch");
        }
        Map<String,String> p=profile(false,false,true);
        p.remove(SIZE+"-values");
        check(new PhotoFormat(p,null,MODERN).sizes("3:2").size()==1,"single size hidden");
        p.remove(SIZE);p.remove(ASPECT);p.remove(ASPECT+"-values");p.remove(QUALITY+"-values");
        PhotoFormat legacy=new PhotoFormat(p,null,MODERN);
        check("5168x3448".equals(legacy.patch(legacy.resolve(new PhotoFormat.Choice("3:2",M,"25"))).get(PICTURE)),
            "legacy body writes an advertised picture-size");
        check(legacy.qualities.isEmpty(),"missing JPEG capability is preserved");
        Map<String,String> stalePicture=profile(false,false,true);
        stalePicture.put(ASPECT,"16:9");stalePicture.put(SIZE,M);
        check("5168x2912".equals(PhotoFormat.readbackDimensions(stalePicture).toString()),
            "logical readback recovers the advertised dimensions when picture-size is stale");
        check("M (18M)".equals(new PhotoFormat(profile(false,false,true),null,MODERN).sizeOption("3:2",M)),"A7R II dimensions label");
    }

    private static final class Death extends Error {}
    private static final class Camera implements ParameterDriver, CaptureSetup.Journal {
        final Map<String,String> values=profile(false,false,true);
        CaptureSetup.Recovery record;
        boolean death,underCrop,journalAvailable=true;
        FilterStorePolicy policy=MODERN;
        int writes;

        public Map<String,String> read(){return new LinkedHashMap<String,String>(values);}
        public boolean save(CaptureSetup.Recovery state){
            if(!journalAvailable)return false;
            // Round-trip through the actual persisted encoding, including the colon in the aspect.
            record=state==null?null:CaptureSetup.Recovery.decode(NativeSettings.encode(state.original),
                NativeSettings.encode(state.left),NativeSettings.encode(state.requested),state.jpegOriginal);
            return true;
        }
        public void write(Map<String,String> patch){
            writes++;
            values.putAll(patch);
            if(patch.containsKey(ASPECT)||patch.containsKey(SIZE)){
                check(!patch.containsKey(PICTURE),"Sony derives picture-size from logical writes");
                String aspect=values.get(ASPECT).replace(':','-');
                String size=PhotoFormat.sizeLabel(values.get(SIZE)).toLowerCase(java.util.Locale.US);
                values.put(PICTURE,underCrop&&size.equals("m")?"3984x2656":values.get("image-pixel-size-"+size+"-"+aspect));
            }else if(patch.containsKey(PICTURE)){
                values.put(ASPECT,"3:2");values.put(SIZE,M);
            }
            if(death)throw new Death();
        }
        CaptureSetup enter(PhotoFormat.Choice choice)throws Exception{
            CaptureSetup setup=new CaptureSetup(this,FULL,this,choice,policy);
            setup.open(true,record);
            setup.configureQuality(false);
            return setup;
        }
    }

    private static void transactions()throws Exception{
        Camera camera=new Camera();
        Map<String,String> original=camera.read();
        CaptureSetup setup=camera.enter(new PhotoFormat.Choice("16:9",M,"25"));
        check("5168x2912".equals(setup.target().toString()),"M 16:9 read back");
        check("25".equals(setup.observeQuality().actual),"lower advertised JPEG tier applied");
        camera.values.put(QUALITY,"50");
        check("changed_by_camera".equals(setup.observeQuality().status),"camera-adjusted quality is accepted");
        setup.close();
        check(camera.read().equals(original)&&camera.record==null,"exit restores verified format and quality");

        camera.underCrop=true;
        camera.values.put(PhotoFormat.APS_C,"auto");
        camera.death=true;
        try{camera.enter(new PhotoFormat.Choice("3:2",M,"25"));throw new AssertionError("missing crash");}
        catch(Death expected){}
        camera.death=false;
        check("3984x2656".equals(camera.values.get(PICTURE)),"APS-C negotiates a smaller M");
        check("3:2".equals(camera.record.original.get(ASPECT))&&M.equals(camera.record.requested.get(SIZE)),
            "pre-write native tuple persisted");
        camera.enter(DEFAULTS).close();
        original.put(PhotoFormat.APS_C,"auto");
        check(camera.read().equals(original)&&camera.record==null,"crash recovered after automatic APS-C transformed dimensions");

        camera.enter(new PhotoFormat.Choice("16:9",M,"25"));
        Map<String,String> nativeEdit=new LinkedHashMap<String,String>();
        nativeEdit.put(ASPECT,"3:2");nativeEdit.put(SIZE,"small");
        camera.write(nativeEdit);
        Map<String,String> edited=camera.read();
        camera.enter(DEFAULTS).close();
        check(camera.read().equals(edited),"later native edit preserves the coherent format");

        camera=new Camera();
        camera.record=CaptureSetup.Recovery.decode("drive-mode=single;storage-fmt=jpeg;picture-size=5168x3448;jpeg-quality=50;",
            "drive-mode=single;storage-fmt=jpeg;picture-size=7952x5304;jpeg-quality=50;",null,null);
        camera.enter(DEFAULTS).close();
        check(M.equals(camera.values.get(SIZE))&&"5168x3448".equals(camera.values.get(PICTURE))&&camera.record==null,
            "old picture-size-only journal remains restorable");

        camera=new Camera();
        camera.journalAvailable=false;
        camera.enter(new PhotoFormat.Choice("16:9",M,"25")).close();
        check(camera.writes==0,"optional writes require a persisted recovery record");
    }

    private static void jpegChoices()throws Exception{
        for(String preference:new String[]{null,"95","50","25","unavailable"}){
            Camera camera=new Camera();
            String target=preference==null||preference.equals("unavailable")?"95":preference;
            String original=target.equals("50")?"25":"50";
            camera.values.put(QUALITY,original);
            PhotoFormat.Choice choice=new PhotoFormat.Choice(null,null,preference);
            PhotoFormat menu=new PhotoFormat(camera.read(),null,MODERN);
            check(menu.qualityOptions().equals(Arrays.asList(PhotoFormat.HIGHEST_QUALITY,"95","50","25")),
                "automatic highest and explicit tiers are separate options");
            String displayed=preference==null||preference.equals("unavailable")?PhotoFormat.HIGHEST_QUALITY:preference;
            check(displayed.equals(menu.menuChoice(choice).quality),"menu keeps selected JPEG policy");
            CaptureSetup setup=camera.enter(choice);
            check(camera.writes==1 && target.equals(camera.read().get(QUALITY)), "requested JPEG tier written");
            check(setup.requestedFormat().contains("jpeg-quality="+target)
                &&setup.formatMatch(camera.read()).contains("quality_match=true"),"verified JPEG tier reported");
            setup.close();
            check(original.equals(camera.read().get(QUALITY)), "restore original JPEG tier");
        }
    }

    private static void geometry()throws Exception{
        for(String size:new String[]{"7952x5304","5168x3448","3984x2656","7952x4472","4000x3000","3888x3888"}){
            CaptureGeometry target=CaptureGeometry.parse(size);
            check(target.same(target.developed(target.width,target.height,FULL,null,"off")),size+" matches readback");
        }
        CaptureGeometry tiny=CaptureGeometry.parse("640x480");
        check(tiny.reviewWidth()<=tiny.width&&tiny.reviewHeight()<=tiny.height,"review samples do not upscale");
        CaptureGeometry wide=CaptureGeometry.parse("7952x4472");
        check(FULL.same(wide.developed(7952,5304,FULL,null,"off")),"full native output when encode can apply aspect later");
        check("3984x2240".equals(wide.developed(3984,2240,FULL,null,"auto").toString()),"unlisted APS-C size");
        for(int[] invalid:new int[][]{{3983,2240},{7952,5400},{4256,2400}}){
            try{wide.developed(invalid[0],invalid[1],FULL,null,"off");throw new AssertionError("unexpected geometry accepted");}
            catch(IOException expected){}
        }
    }

    /** PROP_VERSION_PLATFORM per body: firmware backup id 0x01660024 of each
     * official update (HX60/HX400 share the V firmware) and NAS session
     * headers. RX10 III, HX90/HX90V and WX500 have neither; the capture reads
     * the real value at run time, so they are listed with both outcomes. */
    private static final String[][] PLATFORMS={
        {"ILCE-7","2.3"},{"ILCE-7M2","2.10"},{"ILCE-7R","2.3"},{"ILCE-7RM2","2.14"},{"ILCE-7S","2.6"},{"ILCE-7SM2","2.14"},
        {"ILCE-5000","2.3"},{"ILCE-5100","2.7"},{"ILCE-6000","2.4"},{"ILCE-6300","2.15"},{"ILCE-6500","2.17"},
        {"DSC-RX100M3","2.6"},{"DSC-RX100M4","2.14"},{"DSC-RX100M5","2.16"},{"DSC-RX10M2","2.14"},{"DSC-RX10M3",null},{"DSC-RX1RM2","2.14"},
        {"DSC-HX60","2.4"},{"DSC-HX60V","2.4"},{"DSC-HX90",null},{"DSC-HX90V",null},{"DSC-HX400","2.4"},{"DSC-HX400V","2.4"},{"DSC-WX500",null}
    };

    private static void platformRule()throws Exception{
        int restricted=0,full=0;
        for(int i=0;i<PLATFORMS.length;i++){
            boolean compact=i>=11, nativeFourThree=i>=17, extraFine=i<6||i>=9&&i<17;
            String body=PLATFORMS[i][0];
            for(String platform:PLATFORMS[i][1]==null?new String[]{"2.4","2.14",null}:new String[]{PLATFORMS[i][1]}){
                FilterStorePolicy policy=FilterStorePolicy.forPlatform(platform);
                int[] v=FilterStorePolicy.parse(platform);
                boolean expected=v!=null&&(v[0]>2||v[0]==2&&v[1]>=10);
                check(policy.allowed==expected,body+" "+platform+" numeric platform rule");
                Map<String,String> camera=profile(compact,nativeFourThree,extraFine);
                // The body's own menu was left at 16:9 M by the user.
                camera.put(ASPECT,"16:9");camera.put(SIZE,M);camera.put(PICTURE,camera.get("image-pixel-size-m-16-9"));
                PhotoFormat f=new PhotoFormat(camera,null,policy);
                String nativeAspect=nativeFourThree?"4:3":"3:2";
                for(String aspect:new String[]{"16:9","4:3","1:1",null})
                    for(String size:new String[]{M,"small","large",null}){
                        PhotoFormat.Choice stale=new PhotoFormat.Choice(aspect,size,"25");
                        PhotoFormat.Choice resolved=f.resolve(stale);
                        Map<String,String> patch=f.patch(resolved);
                        if(!policy.allowed){
                            check(resolved.aspect.equals(nativeAspect)&&resolved.size.equals("large"),body+" "+platform+" old preference falls back to native L");
                            check(nativeAspect.equals(patch.get(ASPECT))&&"large".equals(patch.get(SIZE)),body+" writes native L");
                            check("25".equals(resolved.quality),body+" JPEG quality still offered");
                            check(f.menuChoice(stale).aspect.equals(nativeAspect)&&f.menuChoice(stale).size.equals("large"),body+" menu shows native L");
                        }
                    }
                if(!policy.allowed){
                    restricted++;
                    check(f.aspects.equals(Arrays.asList(nativeAspect)),body+" "+platform+" native aspect only");
                    check(f.sizes(nativeAspect).equals(Arrays.asList("large")),body+" "+platform+" L only");
                    check(f.qualities.size()==(extraFine?3:2),body+" quality tiers kept");
                    check(f.variable(DEFAULTS)==(f.qualities.size()>1),body+" only quality is variable");
                    check(f.dimensions(nativeAspect,"large").same(CaptureGeometry.parse(camera.get("image-pixel-size-l-"+nativeAspect.replace(':','-')))),body+" L dimensions");
                }else{
                    full++;
                    check(f.aspects.size()==(compact?4:2)&&f.sizes("16:9").equals(Arrays.asList("large","midium","small")),body+" "+platform+" keeps L/M/S and aspects");
                    PhotoFormat.Choice picked=f.resolve(new PhotoFormat.Choice("16:9","small","25"));
                    check("16:9".equals(picked.aspect)&&"small".equals(picked.size),body+" "+platform+" keeps S 16:9");
                }
            }
        }
        check(restricted==11+8&&full==9+4,"platform outcomes counted: "+restricted+"/"+full);
        // A body without logical keys writes picture-size: still the native L.
        Map<String,String> p=profile(false,false,true);
        p.remove(SIZE);p.remove(ASPECT);p.remove(ASPECT+"-values");p.remove(SIZE+"-values");
        p.put(PICTURE,"5168x3448");
        PhotoFormat legacy=new PhotoFormat(p,null,FilterStorePolicy.forPlatform("2.4"));
        check("7952x5304".equals(legacy.patch(legacy.resolve(new PhotoFormat.Choice("3:2",M,"25"))).get(PICTURE)),
            "picture-size body restricted to its largest native size");
        check(legacy.sizes("3:2").equals(Arrays.asList("large"))&&legacy.aspects.equals(Arrays.asList("3:2")),"legacy list restricted");
        try{new PhotoFormat(p,null,null);throw new AssertionError("policy is required");}catch(IllegalArgumentException expected){}
    }

    /** beta.4–beta.8 left S/16:9 in the preferences; the body's own menu is at M 16:9. */
    private static void migration()throws Exception{
        Camera camera=new Camera();
        camera.policy=FilterStorePolicy.forPlatform("2.4");
        Map<String,String> user=new LinkedHashMap<String,String>();
        user.put(ASPECT,"16:9");user.put(SIZE,M);camera.write(user);
        Map<String,String> original=camera.read();
        CaptureSetup setup=camera.enter(new PhotoFormat.Choice("16:9","small","25"));
        check(FULL.same(setup.target()),"PF 2.4 capture target is the native L, not S/16:9: "+setup.target());
        check("3:2".equals(camera.values.get(ASPECT))&&"large".equals(camera.values.get(SIZE))&&"25".equals(camera.values.get(QUALITY)),
            "native L written with the chosen JPEG quality");
        check(setup.requestedFormat().contains("image-size=large")&&setup.requestedFormat().contains("image-aspect=3:2"),"requested format logged as native L");
        setup.close();
        check(camera.read().equals(original),"exit restores the body's own 16:9 M");
        camera=new Camera();
        camera.policy=FilterStorePolicy.forPlatform(null);
        check(FULL.same(camera.enter(new PhotoFormat.Choice("1:1",M,null)).target()),"unknown platform: native L");
        camera=new Camera();
        camera.policy=FilterStorePolicy.forPlatform("2.10");
        check("3984x2240".equals(camera.enter(new PhotoFormat.Choice("16:9","small","25")).target().toString()),"PF 2.10 keeps S 16:9");
        try{new CaptureSetup(camera,FULL,camera,DEFAULTS,null);throw new AssertionError("policy is required");}catch(IllegalArgumentException expected){}
    }

    public static void main(String[] args)throws Exception{
        profiles();transactions();jpegChoices();geometry();platformRule();migration();
        System.out.println("PASS platform rule: before PF 2.10 native aspect at L only (24 bodies), stale S/M/16:9 preferences resolve to native L, PF >= 2.10 unchanged");
        System.out.println("PASS photo format: 24 capability profiles, logical/legacy negotiation, APS-C, JPEG tiers, crash recovery and old journals");
    }
}
