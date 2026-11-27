package com.example.ykdsummer.fashion.domain;

/** sRGB/D65 floating-point Lab and CIEDE2000; never a claim of physical calibration. */
public final class FashionColorDistance {
    private FashionColorDistance() { }
    public static double[] lab(String hex) {
        if(hex==null||!hex.matches("#[0-9a-fA-F]{6}"))throw new IllegalArgumentException("Invalid sRGB color");
        int rgb=Integer.parseInt(hex.substring(1),16);
        double r=linear((rgb>>16)&255),g=linear((rgb>>8)&255),b=linear(rgb&255);
        double x=f((.4124564*r+.3575761*g+.1804375*b)/.95047);
        double y=f(.2126729*r+.7151522*g+.0721750*b);
        double z=f((.0193339*r+.1191920*g+.9503041*b)/1.08883);
        return new double[]{116*y-16,500*(x-y),200*(y-z)};
    }
    private static double linear(int value){double v=value/255d;return v<=.04045?v/12.92:Math.pow((v+.055)/1.055,2.4);}
    private static double f(double v){return v>216d/24389?Math.cbrt(v):(24389d/27*v+16)/116;}
    private static double cos(double degrees){return Math.cos(Math.toRadians(degrees));}
    private static double sin(double degrees){return Math.sin(Math.toRadians(degrees));}
    private static double hue(double b,double a){double h=Math.toDegrees(Math.atan2(b,a));return h<0?h+360:h;}
    public static double deltaE(String a,String b){return deltaE(lab(a),lab(b));}
    public static double deltaE(double[] first,double[] second) {
        if(first==null||second==null||first.length!=3||second.length!=3)throw new IllegalArgumentException("Lab triples required");
        for(double v:first)if(!Double.isFinite(v))throw new IllegalArgumentException("Invalid Lab");
        for(double v:second)if(!Double.isFinite(v))throw new IllegalArgumentException("Invalid Lab");
        double l1=first[0],a1=first[1],b1=first[2],l2=second[0],a2=second[1],b2=second[2];
        double c1=Math.hypot(a1,b1),c2=Math.hypot(a2,b2),cm=(c1+c2)/2;
        double g=.5*(1-Math.sqrt(Math.pow(cm,7)/(Math.pow(cm,7)+Math.pow(25,7))));
        double ap1=(1+g)*a1,ap2=(1+g)*a2,cp1=Math.hypot(ap1,b1),cp2=Math.hypot(ap2,b2);
        double h1=cp1==0?0:hue(b1,ap1),h2=cp2==0?0:hue(b2,ap2);
        double dl=l2-l1,dc=cp2-cp1,dh=h2-h1;
        if(cp1*cp2==0)dh=0;else if(dh>180)dh-=360;else if(dh < -180)dh+=360;
        double dH=2*Math.sqrt(cp1*cp2)*sin(dh/2),lm=(l1+l2)/2,cp=(cp1+cp2)/2;
        double hm;
        if(cp1*cp2==0)hm=h1+h2;
        else if(Math.abs(h1-h2)<=180)hm=(h1+h2)/2;
        else hm=(h1+h2+(h1+h2<360?360:-360))/2;
        double t=1-.17*cos(hm-30)+.24*cos(2*hm)+.32*cos(3*hm+6)-.20*cos(4*hm-63);
        double sl=1+.015*Math.pow(lm-50,2)/Math.sqrt(20+Math.pow(lm-50,2));
        double sc=1+.045*cp,sh=1+.015*cp*t;
        double rt=-2*Math.sqrt(Math.pow(cp,7)/(Math.pow(cp,7)+Math.pow(25,7)))
                *sin(60*Math.exp(-Math.pow((hm-275)/25,2)));
        double x=dl/sl,y=dc/sc,z=dH/sh;
        return Math.sqrt(Math.max(0,x*x+y*y+z*z+rt*y*z));
    }
}
