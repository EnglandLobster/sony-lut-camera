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
        check(ZoomGauge.cropFor("DSC-RX1RM2")==ZoomGauge.CROP_NONE,"full-frame prime: its own focal length is the equivalent");
        check(ZoomGauge.cropFor("ILCE-6300")==ZoomGauge.CROP_NONE,"unlisted body keeps its focal length");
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

        // Unlisted body: the camera's own focal length, in 0.1 mm.
        ZoomGauge actual=new ZoomGauge();
        actual.crop(ZoomGauge.cropFor("ILCE-6300"));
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
