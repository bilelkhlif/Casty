package com.lightcast.app;
import java.util.Arrays;
/** A 5 ms packet clock with fractional-bit carry, independent of encoder frame bursts. */
final class TsPacer {
    static final long TICK_NS=5_000_000L;
    private final long tickNs;
    private long credit;
    TsPacer(){this(TICK_NS);}
    TsPacer(long tickNs){if(tickNs<=0||tickNs>20_000_000L)throw new IllegalArgumentException("tick");this.tickNs=tickNs;}
    int packets(int bitsPerSecond){
        if(bitsPerSecond<=0)throw new IllegalArgumentException("bitrate");
        credit+=bitsPerSecond*tickNs;
        long cost=188L*8*1_000_000_000L;
        int count=(int)(credit/cost);credit-=count*cost;return count;
    }
    static byte[] nullBatch(int packets){
        byte[] out=new byte[packets*188];Arrays.fill(out,(byte)0xff);
        for(int p=0;p<out.length;p+=188){out[p]=0x47;out[p+1]=0x1f;out[p+2]=(byte)0xff;out[p+3]=0x10;}
        return out;
    }
}
