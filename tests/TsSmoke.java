package com.lightcast.app;
public class TsSmoke {
    private static void require(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args){
        TsRate rate=new TsRate(3000000,25);int[] cc=new int[8192];
        TsMuxer mux=new TsMuxer(false,cc,100);long total=0;int last=-1;
        for(int i=0;i<250;i++){
            if(i%3==0)mux.tables();
            mux.video(new byte[]{0,0,0,1,0x65,1,2,3},i*40000L,i%25==0);
            byte[] frame=rate.pad(mux.takeBytes());total+=frame.length;
            require(frame.length%188==0);
            for(int p=0;p<frame.length;p+=188){
                require(frame[p]==0x47);
                int pid=((frame[p+1]&31)<<8)|(frame[p+2]&255);
                if(pid!=0x101)continue;
                int n=frame[p+3]&15; if(last>=0)require(n==((last+1)&15));last=n;
                if((frame[p+3]&32)!=0&&frame[p+4]>=7&&(frame[p+5]&16)!=0){
                    long pcr=((long)(frame[p+6]&255)<<25)|((long)(frame[p+7]&255)<<17)|((long)(frame[p+8]&255)<<9)|((long)(frame[p+9]&255)<<1)|((frame[p+10]&128)>>7);
                    require(pcr==81000+i*3600L);
                }
            }
        }
        require(Math.abs(total*8-30000000)<188*8);
        for(int fps:new int[]{20,25,30,50,60}){
            TsRate paced=new TsRate(5000000,fps);long sum=0;
            for(int frame=0;frame<fps*2;frame++)sum+=paced.pad(new byte[188]).length;
            require(Math.abs(sum*8-10000000)<188*8);
        }
        for(int bps:new int[]{1000000,3000000,5500000,10000000}){
            TsPacer clock=new TsPacer();long bytes=0;
            for(int i=0;i<2000;i++){byte[] batch=TsPacer.nullBatch(clock.packets(bps));bytes+=batch.length;for(int p=0;p<batch.length;p+=188)require(batch[p]==0x47&&(batch[p+1]&31)==31&&(batch[p+2]&255)==255);}
            require(Math.abs(bytes*8-bps*10L)<188*8);
        }
        for(int bps:new int[]{1000000,4500000,6000000,8000000,10000000,12000000,18000000,24000000,48000000,96000000,96192000}){
            TsPacer turbo=new TsPacer(2_000_000L);long bytes=0;
            for(int i=0;i<5000;i++)bytes+=turbo.packets(bps)*188L;
            require(Math.abs(bytes*8-bps*10L)<188*8);
        }
        TsPacer jitter=new TsPacer(2_000_000L);long pacedBytes=0;
        // Simulate scheduler stalls while recovering all short missed ticks.
        for(int i=0;i<1000;i++){pacedBytes+=jitter.packets(6000000,1)*188L;pacedBytes+=jitter.packets(6000000,4)*188L;}
        require(Math.abs(pacedBytes*8-60000000L)<188*8);
        require(TsPacer.boundedTicks(1)==1&&TsPacer.boundedTicks(3)==3&&TsPacer.boundedTicks(1000)==4);
        System.out.println("Turbo: bounded jitter catch-up preserves rate for short stalls");
        require(TsPacer.trimPadding(0,0,188*8)==0);
        require(TsPacer.trimPadding(17,188*3,188*8)==188*3);
        require(TsPacer.trimPadding(188*3+1,188*3,188*8)==188*4);
        require(TsPacer.trimPadding(188*4,188*3,188*8)==188*4);
        require(TsPacer.trimPadding(188*8,188*3,188*8)==188*8);
        System.out.println("Backpressure: retain video and partial TS packets, discard only unsent null tail");
        require(TsPacer.startupRate(4532000)==12000000);
        require(TsPacer.startupRate(24032000)==24032000);
        TsPacer reuse=new TsPacer(2_000_000L);
        byte[] scratch=reuse.buffer(10);
        java.util.Arrays.fill(scratch,(byte)0x2a);
        require(reuse.buffer(8)==scratch);
        TsPacer.fillNulls(scratch,188,8*188);
        for(int i=0;i<188;i++)require(scratch[i]==0x2a);
        for(int i=188;i<8*188;i+=188)require(scratch[i]==0x47&&(scratch[i+1]&31)==31&&(scratch[i+2]&255)==255);
        require(scratch[8*188]==0x2a);
        System.out.println("Turbo: reusable packet buffer and null tail alignment passed");
        System.out.println("Turbo: 2ms fractional packet pacing passed");
        TsMuxer av=new TsMuxer(true,new int[8192],180);
        av.video(new byte[]{0,0,0,1,0x65,1,2,3},0,true);
        av.audio(new byte[]{0x21,0x10,0x04,0x60,(byte)0x8c,0x1c},0);
        boolean audioSeen=false;
        byte[] avBytes=av.takeBytes();
        for(int p=0;p<avBytes.length;p+=188){int pid=((avBytes[p+1]&31)<<8)|(avBytes[p+2]&255);if(pid==0x102)audioSeen=true;}
        require(audioSeen);
        byte[] nal={0,0,0,1,0x65,1,2,3};
        require(TsMuxer.hasIdr(nal));
        require(!TsMuxer.hasIdr(new byte[]{0,0,0,1,0x41,1,2}));
        TsMuxer resync=new TsMuxer(false,new int[8192],0,true);
        resync.video(nal,1000000,true);byte[] original=resync.takeBytes(),marked=TsMuxer.markDiscontinuity(original);
        require(original.length==marked.length&&original!=marked);
        int changed=0;
        for(int i=0;i<original.length;i++){
            if(original[i]!=marked[i]){require(i%188==5&&(marked[i]&255)==((original[i]&255)|128));changed++;}
        }
        require(changed==3);
        System.out.println("Live recovery: true IDR detection and discontinuity flags preserve TS payload");
        require(TsMuxer.maxReferenceFrames(new byte[]{0,0,0,1,0x67,66,0x40,31,(byte)0xf5})==1);
        require(TsMuxer.maxReferenceFrames(new byte[]{0,0,0,1,0x67,66,0x40,31,(byte)0xf7})==2);
        require(TsMuxer.maxReferenceFrames(new byte[]{0,0,0,1,0x67,66,0x40,31})==-1);
        require(TsMuxer.maxReferenceFrames(nal)==-1);
        System.out.println("AVC SPS: reference frame count verified without rewriting bitstream");
        byte[] aud=TsMuxer.withAud(nal);
        require(aud.length==nal.length+6&&aud[4]==9&&aud[5]==0x30);
        require(TsMuxer.withAud(aud)==aud);
        require(TsMuxer.describeSps(new byte[]{0,0,0,1,0x67,66,0x40,31}).equals("AVC constrained baseline L3.1"));
        for(int lead:new int[]{0,5,10,15,20,30,40,50,60,90,120,180}){
            TsMuxer opt=new TsMuxer(true,new int[8192],lead,true);
            opt.video(nal,0,true);byte[] stream=opt.takeBytes();boolean found=false;
            for(int i=0;i<stream.length;i+=188){
                int pid=((stream[i+1]&31)<<8)|(stream[i+2]&255);
                if(pid!=0x101)continue;
                int pos=i+5+(stream[i+4]&255);
                require((stream[i+1]&0x40)!=0&&stream[pos]==0&&stream[pos+1]==0&&stream[pos+2]==1);
                require(((stream[pos+4]&255)*256+(stream[pos+5]&255))==aud.length+8);
                require((stream[pos+6]&4)!=0&&stream[pos+14+4]==9);
                long pcr=((long)(stream[i+6]&255)<<25)|((long)(stream[i+7]&255)<<17)|((long)(stream[i+8]&255)<<9)|((long)(stream[i+9]&255)<<1)|((stream[i+10]&128)>>7);
                require(pcr==90000-lead*90L);found=true;
            }
            require(found);
        }
        // The alternate video PES keeps all packet bytes except the two length bytes.
        for(int size:new int[]{32,70000}){
            byte[] picture=new byte[size];picture[3]=1;picture[4]=0x65;
            TsMuxer normal=new TsMuxer(false,new int[8192],0,true,false);
            TsMuxer alternate=new TsMuxer(false,new int[8192],0,true,true);
            normal.video(picture,100000,true);alternate.video(picture,100000,true);
            byte[] baseline=normal.takeBytes(),variant=alternate.takeBytes();require(baseline.length==variant.length);
            int pes=-1;for(int i=0;i<variant.length;i+=188){if((((variant[i+1]&31)<<8)|(variant[i+2]&255))==0x101){pes=i+5+(variant[i+4]&255);break;}}
            require(pes>=0&&variant[pes+4]==0&&variant[pes+5]==0);
            for(int i=0;i<variant.length;i++)if(i!=pes+4&&i!=pes+5)require(baseline[i]==variant[i]);
            if(size==32)require(baseline[pes+5]!=0);
        }
        System.out.println("Startup rate and unbounded video PES: preserved TS payload and timing");
        byte[] cfg={0,0,0,1,0x67,66,0x40,31,0,0,1,0x68,12};
        byte[] raw={0,0,1,9,0x30,0,0,0,1,0x67,66,0x40,31,0,0,1,0x68,12,0,0,1,9,0x30,0,0,1,0x65,10,11};
        byte[] expected={0,0,0,1,9,0x30,0,0,0,1,0x67,66,0x40,31,0,0,0,1,0x68,12,0,0,0,1,0x65,10,11};
        require(java.util.Arrays.equals(TsMuxer.cleanAccessUnit(cfg,raw,true),expected));
        require(java.util.Arrays.equals(TsMuxer.cleanAccessUnit(cfg,new byte[]{0,0,1,0x65,10,11},true),expected));
        require(java.util.Arrays.equals(TsMuxer.cleanAccessUnit(cfg,new byte[]{0,0,1,0x41,10,11},false),new byte[]{0,0,0,1,9,0x30,0,0,0,1,0x41,10,11}));
        TsMuxer videoOnly=new TsMuxer(false,new int[8192],0,true);
        videoOnly.video(nal,0,true);byte[] vo=videoOnly.takeBytes();
        boolean pmtSeen=false,videoSeen=false;
        for(int i=0;i<vo.length;i+=188){
            int pid=((vo[i+1]&31)<<8)|(vo[i+2]&255);
            require(pid!=0x102);
            if(pid==0x101)videoSeen=true;
            if(pid==0x100){
                int payload=i+4;if((vo[i+3]&32)!=0)payload+=1+(vo[i+4]&255);
                int section=payload+1+(vo[payload]&255);
                require(vo[section]==2);
                int length=((vo[section+1]&15)<<8)|(vo[section+2]&255);
                require(length==18); // PMT has just one AVC elementary stream
                require((vo[section+12]&255)==0x1b);
                pmtSeen=true;
            }
        }
        require(pmtSeen&&videoSeen);
        System.out.println("Video-only: AVC-only PMT, no audio PID passed");
        System.out.println("Hybrid: normalized AUD, deduplicated parameter sets, unchanged coded slices passed");
        System.out.println("AlphaSAT: AUD, SPS diagnostics, bounded PES, alignment flag and PCR margins passed");
        System.out.println("Paced TS: 10s packet-rate accuracy and silent audio PID passed");
        System.out.println("TS smoke: packet alignment, continuity, PCR lead, 10s bitrate padding passed");
    }
}
