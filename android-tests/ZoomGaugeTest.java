package io.github.englandlobster.lutcamera;

public final class ZoomGaugeTest {
    static void check(boolean yes,String message){if(!yes)throw new AssertionError(message);}

    public static void main(String[] args)throws Exception{
        ZoomGauge empty=new ZoomGauge();
        check(!empty.visible(1000)&&empty.fraction()==-1&&empty.label().equals(""),"empty gauge stays hidden");

        // RX100 V raw values: 88 = 8.8 mm, 257 = 25.7 mm, 24-70 mm equivalent.
        ZoomGauge gauge=new ZoomGauge();
        check(ZoomGauge.cropFor("DSC-RX100M5")==ZoomGauge.CROP_ONE_INCH,"RX100 V is 1.0-type");
        check(ZoomGauge.cropFor("dsc-rx10m3")==ZoomGauge.CROP_ONE_INCH,"model match ignores case");
        check(ZoomGauge.cropFor("ZV-1")==ZoomGauge.CROP_NONE&&ZoomGauge.cropFor("DSC-RX0")==ZoomGauge.CROP_NONE,"no PMCA: not listed");
        check(ZoomGauge.cropFor("DSC-RX1RM2")==ZoomGauge.CROP_FULL_FRAME,"full-frame prime: its own focal length is the equivalent");
        check(ZoomGauge.cropFor("ILCE-6300")==ZoomGauge.CROP_APSC,"APS-C alpha: 1.5x");
        check(ZoomGauge.cropFor("ILCE-QX1")==ZoomGauge.CROP_NONE&&ZoomGauge.cropFor("SLT-A99M2")==ZoomGauge.CROP_NONE,"outside the families: its own focal length");
        // Every supported body (README, 27 models) has a family; none is missing or misfiled.
        String[] fullFrame={"ILCE-7","ILCE-7M2","ILCE-7R","ILCE-7RM2","ILCE-7S","ILCE-7SM2","DSC-RX1RM2"};
        String[] apsc={"ILCE-5000","ILCE-5100","ILCE-6000","ILCE-6300","ILCE-6500","NEX-5R","NEX-5T","NEX-6"};
        String[] oneInch={"DSC-RX100M3","DSC-RX100M4","DSC-RX100M5","DSC-RX10M2","DSC-RX10M3"};
        String[] fromWide={"DSC-HX60","DSC-HX60V","DSC-HX90","DSC-HX90V","DSC-HX400","DSC-HX400V","DSC-WX500"};
        check(fullFrame.length+apsc.length+oneInch.length+fromWide.length==27,"27 supported models");
        for(String m:fullFrame)check(ZoomGauge.cropFor(m)==ZoomGauge.CROP_FULL_FRAME,m+" full frame");
        for(String m:apsc)check(ZoomGauge.cropFor(m)==ZoomGauge.CROP_APSC,m+" APS-C");
        for(String m:oneInch)check(ZoomGauge.cropFor(m)==ZoomGauge.CROP_ONE_INCH,m+" 1.0-type");
        for(String m:fromWide)check(ZoomGauge.cropFor(m)==ZoomGauge.CROP_FROM_WIDE,m+" 24 mm wide end");
        check(ZoomGauge.cropFor("DSC-HX90")==ZoomGauge.CROP_FROM_WIDE&&ZoomGauge.cropFor("DSC-WX500")==ZoomGauge.CROP_FROM_WIDE
            &&ZoomGauge.cropFor("DSC-HX400V")==ZoomGauge.CROP_FROM_WIDE,"HX/WX: 24 mm wide end");
        check(ZoomGauge.cropFor(null)==ZoomGauge.CROP_NONE,"no model keeps its focal length");
        gauge.crop(ZoomGauge.cropFor("DSC-RX100M5"));
        gauge.lens(88,257);
        gauge.focal(88,1000);
        check(gauge.label().equals("24mm")&&gauge.equivalent()==24&&gauge.fraction()==0,
            "wide end: "+gauge.label()+" "+gauge.fraction());
        gauge.focal(172,1200);
        check(Math.abs(gauge.fraction()-497)<=2,"midpoint: "+gauge.fraction());
        check(gauge.equivalent()==47,"midpoint equivalent: "+gauge.equivalent());
        gauge.focal(257,1400);
        check(gauge.label().equals("70mm")&&gauge.fraction()==1000,"tele end: "+gauge.label()+" "+gauge.fraction());
        gauge.focal(270,1500);
        check(gauge.fraction()==1000,"digital zoom clamps");
        gauge.focal(80,1600);
        check(gauge.fraction()==0,"below the wide end clamps");

        // APS-C body with the E PZ 16-50 mm: 24-75 mm, as Sony quotes it.
        ZoomGauge kit=new ZoomGauge();kit.crop(ZoomGauge.cropFor("ILCE-5100"));kit.lens(160,500);kit.focal(160,1000);
        check(kit.label().equals("24mm")&&kit.fraction()==0,"APS-C wide: "+kit.label());
        kit.focal(500,1100);check(kit.label().equals("75mm")&&kit.fraction()==1000,"APS-C tele: "+kit.label());
        // Full frame: the lens focal length itself (FE PZ 28-135 mm).
        ZoomGauge ff=new ZoomGauge();ff.crop(ZoomGauge.cropFor("ILCE-7M2"));ff.lens(280,1350);ff.focal(280,1000);
        check(ff.label().equals("28mm"),"full frame wide: "+ff.label());ff.focal(1350,1100);check(ff.label().equals("135mm"),"full frame tele: "+ff.label());
        // Outside the families: the camera's own focal length, in 0.1 mm.
        ZoomGauge actual=new ZoomGauge();
        actual.crop(ZoomGauge.cropFor("ILCE-QX1"));
        actual.lens(88,257);
        actual.focal(88,1000);
        check(actual.label().equals("8.8mm")&&actual.equivalent()==0,"actual wide: "+actual.label());
        actual.focal(257,1100);
        check(actual.label().equals("25.7mm"),"actual tele: "+actual.label());

        // HX400V: 4.3-215 mm reads 24-1200 mm; never the misleading "4.3mm".
        ZoomGauge hx=new ZoomGauge();
        hx.crop(ZoomGauge.cropFor("DSC-HX400V"));
        hx.focal(43,1000);
        check(hx.label().equals("4.3mm"),"before the lens range: its own focal length, "+hx.label());
        hx.lens(43,2150);
        check(hx.label().equals("24mm")&&hx.cropMilli==5581,"wide end from LensInfo: "+hx.label()+" "+hx.cropMilli);
        hx.focal(2150,1100);
        check(hx.label().equals("1200mm"),"tele end: "+hx.label());
        // HX90V 4.1-123 mm: 24-720 mm.
        ZoomGauge hx90=new ZoomGauge();hx90.crop(ZoomGauge.CROP_FROM_WIDE);hx90.lens(41,1230);hx90.focal(1230,1000);
        check(hx90.label().equals("720mm"),"HX90V tele: "+hx90.label());
        // A prime or failed range keeps the actual focal length.
        ZoomGauge hxPrime=new ZoomGauge();hxPrime.crop(ZoomGauge.CROP_FROM_WIDE);hxPrime.lens(43,43);hxPrime.focal(43,1000);
        check(hxPrime.label().equals("4.3mm"),"no range, no scale: "+hxPrime.label());
        // The label is cached: the same String until the value changes.
        String cached=gauge.label();gauge.focal(80,1700);gauge.moving(150,false,1700);
        check(gauge.label()==cached,"unchanged focal keeps the same label instance");
        gauge.focal(100,1800);
        check(gauge.label()!=cached&&gauge.label().equals("27mm"),"a new focal length rebuilds it: "+gauge.label());

        // The reading stays for LINGER_MS after the lens stops.
        gauge.moving(100,true,2000);
        check(gauge.visible(3000),"lingering after the stop");
        check(!gauge.visible(3600),"hidden after the linger");
        // A body that never reports "stopped" cannot pin the gauge forever.
        gauge.moving(100,false,4000);
        check(gauge.visible(7000),"visible while moving");
        check(!gauge.visible(8100),"moving still times out");

        // No focal notification: magnification still places the bar.
        ZoomGauge magOnly=new ZoomGauge();
        magOnly.lens(88,257);
        magOnly.moving(100,false,1000);
        check(magOnly.label().equals("")&&magOnly.fraction()==0,"magnification at wide: "+magOnly.fraction());
        magOnly.moving(196,false,1100);
        check(Math.abs(magOnly.fraction()-500)<=5,"magnification near the midpoint: "+magOnly.fraction());
        magOnly.moving(400,false,1200);
        check(magOnly.fraction()==1000,"magnification past the tele end clamps");

        // Lens range unknown: the number still shows, the bar cannot.
        ZoomGauge noLens=new ZoomGauge();
        noLens.crop(ZoomGauge.CROP_ONE_INCH);
        noLens.focal(88,1000);
        check(noLens.fraction()==-1&&noLens.label().equals("24mm"),"no lens range");

        // Wide and tele equal (a prime or a failed read) must not divide by zero.
        ZoomGauge prime=new ZoomGauge();
        prime.lens(257,257);prime.focal(257,1000);
        check(prime.fraction()==-1,"degenerate lens range");
        System.out.println("ZoomGaugeTest passed: 1.0-type and HX/WX equivalents, cached label, linger, fallbacks");
    }
}
