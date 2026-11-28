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
    // Per-connection PCR recovery. Preserve PTS, payload, bitrate and packet count.
    // Anchor to the first source PCR with a small 60 ms delivery/decode allowance.
    // Restamp PCR at actual socket submission time and use otherwise idle null packets
    // to keep PCR cadence near 20 ms even when no picture is emitted.
    static final class OutputClock {
        private static final long WRAP=(1L<<33)*300L;
        private static final long INTERVAL=540000L; // 20 ms at 27 MHz
        private long originNs,originPcr,lastPcr=Long.MIN_VALUE;
        private boolean anchored;
        private int videoCc=-1;
        void process(byte[] batch,long nowNs,int bps){
            for(int p=0;p+188<=batch.length;p+=188){
                if(batch[p]!=0x47)continue;
                int pid=((batch[p+1]&31)<<8)|(batch[p+2]&255);
                int afc=(batch[p+3]>>4)&3;
                boolean hasPcr=pid==0x101&&(afc&2)!=0&&(batch[p+4]&255)>=7&&(batch[p+5]&16)!=0;
                long packetNs=nowNs+(long)p*8*1_000_000_000L/bps;
                if(hasPcr&&!anchored){
                    originNs=packetNs;originPcr=readPcr(batch,p)-1_620_000L;anchored=true;
                }
                if(anchored){
                    long elapsed=Math.max(0,packetNs-originNs);
                    long t=originPcr+elapsed/1000*27+(elapsed%1000)*27/1000;
                    if(hasPcr){
                        // Clamp tiny scheduler overlap to maintain monotonic PCR.
                        t=Math.max(t,lastPcr);writePcr(batch,p,t);lastPcr=t;
                    }else if(pid==0x1fff&&videoCc>=0&&t-lastPcr>=INTERVAL){
                        Arrays.fill(batch,p,p+188,(byte)0xff);
                        batch[p]=0x47;batch[p+1]=1;batch[p+2]=1;
                        batch[p+3]=(byte)(0x20|videoCc); // adaptation-only: no CC increment
                        batch[p+4]=(byte)183;batch[p+5]=0x10;
                        writePcr(batch,p,t);lastPcr=t;
                    }
                }
                if(pid==0x101&&(afc&1)!=0)videoCc=batch[p+3]&15;
            }
        }
        static long readPcr(byte[] b,int p){
            long base=((long)(b[p+6]&255)<<25)|((long)(b[p+7]&255)<<17)|((long)(b[p+8]&255)<<9)|((long)(b[p+9]&255)<<1)|((b[p+10]&128)>>7);
            return base*300+((b[p+10]&1)<<8)+(b[p+11]&255);
        }
        private static void writePcr(byte[] b,int p,long value){
            long t=Math.floorMod(value,WRAP),base=t/300;int ext=(int)(t%300);
            b[p+6]=(byte)(base>>25);b[p+7]=(byte)(base>>17);b[p+8]=(byte)(base>>9);b[p+9]=(byte)(base>>1);
            b[p+10]=(byte)(((base&1)<<7)|0x7e|(ext>>8));b[p+11]=(byte)ext;
        }
    }
    static byte[] nullBatch(int packets){
        byte[] out=new byte[packets*188];Arrays.fill(out,(byte)0xff);
        for(int p=0;p<out.length;p+=188){out[p]=0x47;out[p+1]=0x1f;out[p+2]=(byte)0xff;out[p+3]=0x10;}
        return out;
    }
}
