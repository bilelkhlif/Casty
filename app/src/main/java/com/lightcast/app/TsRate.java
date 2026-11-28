package com.lightcast.app;
import java.util.Arrays;
/** Adds bounded MPEG-TS null padding per video frame, carrying excess bitrate into later frames. */
final class TsRate {
    private long bitsPerSecond;
    private final int fps;
    private long credit;
    TsRate(long bitsPerSecond,int fps){if(bitsPerSecond<=0||fps<=0)throw new IllegalArgumentException();this.bitsPerSecond=bitsPerSecond;this.fps=fps;}
    void setRate(long value){if(value<=0)throw new IllegalArgumentException();if(value!=bitsPerSecond){bitsPerSecond=value;credit=0;}}
    byte[] pad(byte[] input){
        if(input.length%188!=0)throw new IllegalArgumentException("TS packet alignment");
        long packetCost=188L*8*fps;
        credit+=bitsPerSecond-(long)input.length*8*fps;
        credit=Math.max(-bitsPerSecond*fps,credit);
        int padding=(int)Math.min(256,Math.max(0,credit/packetCost));
        credit-=padding*packetCost;
        if(padding==0)return input;
        byte[] out=Arrays.copyOf(input,input.length+padding*188);
        for(int p=input.length;p<out.length;p+=188){Arrays.fill(out,p,p+188,(byte)0xff);out[p]=0x47;out[p+1]=0x1f;out[p+2]=(byte)0xff;out[p+3]=0x10;}
        return out;
    }
}
