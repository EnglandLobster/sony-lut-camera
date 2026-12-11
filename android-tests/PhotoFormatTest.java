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
            PhotoFormat f=new PhotoFormat(profile(compact,nativeFourThree,extraFine),null);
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
        check(new PhotoFormat(p,null).sizes("3:2").size()==1,"single size hidden");
        p.remove(SIZE);p.remove(ASPECT);p.remove(ASPECT+"-values");p.remove(QUALITY+"-values");
        PhotoFormat legacy=new PhotoFormat(p,null);
        check("5168x3448".equals(legacy.patch(legacy.resolve(new PhotoFormat.Choice("3:2",M,"25"))).get(PICTURE)),
            "legacy body writes an advertised picture-size");
        check(legacy.qualities.isEmpty(),"missing JPEG capability is preserved");
        Map<String,String> stalePicture=profile(false,false,true);
        stalePicture.put(ASPECT,"16:9");stalePicture.put(SIZE,M);
        check("5168x2912".equals(PhotoFormat.readbackDimensions(stalePicture).toString()),
            "logical readback recovers the advertised dimensions when picture-size is stale");
        check("M (18M)".equals(new PhotoFormat(profile(false,false,true),null).sizeOption("3:2",M)),"A7R II dimensions label");
    }

    private static final class Death extends Error {}
    private static final class Camera implements ParameterDriver, CaptureSetup.Journal {
        final Map<String,String> values=profile(false,false,true);
        CaptureSetup.Recovery record;
        boolean death,underCrop,journalAvailable=true;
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
            CaptureSetup setup=new CaptureSetup(this,FULL,this,choice);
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
            PhotoFormat menu=new PhotoFormat(camera.read(),null);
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

    public static void main(String[] args)throws Exception{
        profiles();transactions();jpegChoices();geometry();
        System.out.println("PASS photo format: 24 capability profiles, logical/legacy negotiation, APS-C, JPEG tiers, crash recovery and old journals");
    }
}
