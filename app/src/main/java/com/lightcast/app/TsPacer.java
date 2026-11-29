package com.lightcast.app;
import java.util.Arrays;
/** A 5 ms packet clock with fractional-bit carry, independent of encoder frame bursts. */
final class TsPacer {
    static final long TICK_NS=5_000_000L;
    private final long tickNs;
    private long credit;
    private byte[] reusable=new byte[0];
    TsPacer(){this(TICK_NS);}
    TsPacer(long tickNs){if(tickNs<=0||tickNs>20_000_000L)throw new IllegalArgumentException("tick");this.tickNs=tickNs;}
    static int startupRate(int normalRate){return Math.max(normalRate,12000000);}
    static int boundedTicks(long due){return (int)Math.max(1,Math.min(4,due));}
    int packets(int bitsPerSecond){return packets(bitsPerSecond,1);}
    int packets(int bitsPerSecond,int ticks){
        if(bitsPerSecond<=0||ticks<1||ticks>4)throw new IllegalArgumentException("bitrate or tick count");
        credit+=bitsPerSecond*tickNs*ticks;
        long cost=188L*8*1_000_000_000L;
        int count=(int)(credit/cost);credit-=count*cost;return count;
    }
    // Preserve all real payload and finish any TS packet already partly sent.
    static int trimPadding(int sent,int payloadEnd,int limit){
        if(sent<0||payloadEnd<0||limit<sent||limit<payloadEnd||payloadEnd%188!=0||limit%188!=0)throw new IllegalArgumentException("TS trim");
        int boundary=((sent+187)/188)*188;
        return Math.max(payloadEnd,boundary);
    }
    byte[] buffer(int packets){
        int size=packets*188;
        if(reusable.length<size)reusable=new byte[size];
        return reusable;
    }
    static void fillNulls(byte[] out,int start,int end){
        if(start<0||end<start||end>out.length||start%188!=0||end%188!=0)throw new IllegalArgumentException("TS alignment");
        Arrays.fill(out,start,end,(byte)0xff);
        for(int p=start;p<end;p+=188){out[p]=0x47;out[p+1]=0x1f;out[p+2]=(byte)0xff;out[p+3]=0x10;}
    }
    static byte[] nullBatch(int packets){
        byte[] out=new byte[packets*188];fillNulls(out,0,out.length);return out;
    }
}
