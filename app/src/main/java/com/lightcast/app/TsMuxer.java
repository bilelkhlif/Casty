package com.lightcast.app;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/** Minimal MPEG-TS writer: one AVC program, optional AAC-LC, 90 kHz clock. */
final class TsMuxer {
    private static final int PMT=0x100, VIDEO=0x101, AUDIO=0x102;
    private final int[] cc;
    private final ByteArrayOutputStream out=new ByteArrayOutputStream();
    private final byte[] packet=new byte[188];
    private final boolean audio,accessUnits,unboundedVideoPes;
    private final long pcrLead;
    TsMuxer(boolean audio,int[] continuity,int leadMs){this(audio,continuity,leadMs,false);}
    TsMuxer(boolean audio,int[] continuity,int leadMs,boolean accessUnits){this(audio,continuity,leadMs,accessUnits,false);}
    TsMuxer(boolean audio,int[] continuity,int leadMs,boolean accessUnits,boolean unboundedVideoPes){this.audio=audio;this.cc=continuity;this.pcrLead=leadMs*90L;this.accessUnits=accessUnits;this.unboundedVideoPes=unboundedVideoPes;tables();}
    byte[] takeBytes(){byte[] b=out.toByteArray();out.reset();return b;}
    private static void append(ByteArrayOutputStream out,byte[] data){out.write(data,0,data.length);}
    byte[] bytes(){return out.toByteArray();}
    void tables(){
        section(0,new byte[]{0, (byte)0xb0,13,0,1,(byte)0xc1,0,0,0,1,(byte)0xe1,0});
        ByteArrayOutputStream p=new ByteArrayOutputStream();
        int length=13+(audio?10:5);
        append(p,new byte[]{2,(byte)0xb0,(byte)length,0,1,(byte)0xc1,0,0,(byte)0xe1,1,(byte)0xf0,0,0x1b,(byte)0xe1,1,(byte)0xf0,0});
        if(audio)append(p,new byte[]{0x0f,(byte)0xe1,2,(byte)0xf0,0});
        section(PMT,p.toByteArray());
    }
    private void section(int pid,byte[] data){
        int crc=0xffffffff;
        for(byte b:data){crc^=(b&255)<<24;for(int i=0;i<8;i++)crc=(crc<<1)^((crc&0x80000000)!=0?0x04c11db7:0);}
        ByteArrayOutputStream s=new ByteArrayOutputStream();s.write(0);append(s,data);
        for(int i=24;i>=0;i-=8)s.write(crc>>>i);
        packetize(pid,s.toByteArray(),-1,false);
    }
    // A jump to a new IDR may skip continuity counters and PCR time.
    // Mark the first packet of each program PID without changing packet length or payload.
    static byte[] markDiscontinuity(byte[] stream){
        byte[] copy=stream.clone();
        boolean pat=false,pmt=false,video=false;
        for(int p=0;p+188<=copy.length;p+=188){
            int pid=((copy[p+1]&31)<<8)|(copy[p+2]&255);
            if(copy[p]!=0x47||(copy[p+3]&0x20)==0||(copy[p+4]&255)<1)continue;
            if(pid==0&&!pat){copy[p+5]|=(byte)0x80;pat=true;}
            else if(pid==PMT&&!pmt){copy[p+5]|=(byte)0x80;pmt=true;}
            else if(pid==VIDEO&&!video){copy[p+5]|=(byte)0x80;video=true;}
            if(pat&&pmt&&video)break;
        }
        return copy;
    }
    static boolean hasIdr(byte[] nal){
        for(int h=nalHeader(nal,0);h>=0;h=nalHeader(nal,h+1))if((nal[h]&31)==5)return true;
        return false;
    }
    void video(byte[] nal,long us,boolean key){pes(VIDEO,0xe0,accessUnits?withAud(nal):nal,us,key);}
    // An AUD allows the receiver to recognize access-unit boundaries before the next picture.
    static byte[] withAud(byte[] nal){
        int first=nalHeader(nal,0);if(first>=0&&(nal[first]&31)==9)return nal;
        ByteArrayOutputStream b=new ByteArrayOutputStream(nal.length+6);append(b,new byte[]{0,0,0,1,9,0x30});append(b,nal);return b.toByteArray();
    }
    private static int nalHeader(byte[] nal,int from){for(int i=from;i+3<nal.length;i++){if(nal[i]==0&&nal[i+1]==0){if(nal[i+2]==1)return i+3;if(i+4<nal.length&&nal[i+2]==0&&nal[i+3]==1)return i+4;}}return -1;}
    // Keep a single leading AUD; avoid re-sending configuration NALs already present in
    // an IDR access unit. Never rewrite coded slice data or guess decoder restrictions.
    static byte[] cleanAccessUnit(byte[] config,byte[] data,boolean key){
        int first=nalHeader(data,0);
        if(first<0)return key?join(config,data):data;
        boolean sps=false,pps=false;
        for(int h=first;h>=0;h=nalHeader(data,h+1)){
            int type=data[h]&31;if(type==7)sps=true;if(type==8)pps=true;
        }
        ByteArrayOutputStream result=new ByteArrayOutputStream(data.length+config.length+6);
        append(result,new byte[]{0,0,0,1,9,0x30});
        if(key){
            for(int h=nalHeader(config,0);h>=0;){
                int next=nalHeader(config,h+1),end=nalEnd(config,next);
                int type=config[h]&31;
                if((type==7&&!sps)||(type==8&&!pps))appendNal(result,config,h,end);
                h=next;
            }
        }
        for(int h=first;h>=0;){
            int next=nalHeader(data,h+1),end=nalEnd(data,next);
            if((data[h]&31)!=9)appendNal(result,data,h,end);
            h=next;
        }
        return result.toByteArray();
    }
    private static int nalEnd(byte[] bytes,int nextHeader){
        if(nextHeader<0)return bytes.length;
        int start=nextHeader-3;
        if(start>0&&bytes[start-1]==0)start--;
        return start;
    }
    private static void appendNal(ByteArrayOutputStream out,byte[] bytes,int start,int end){
        if(end<=start)return;append(out,new byte[]{0,0,0,1});out.write(bytes,start,end-start);
    }
    private static byte[] join(byte[] a,byte[] b){ByteArrayOutputStream out=new ByteArrayOutputStream(a.length+b.length);append(out,a);append(out,b);return out.toByteArray();}
    // Read max_num_ref_frames from baseline/main/extended SPS; never rewrite the SPS.
    // Unknown profiles or truncated data return -1.
    static int maxReferenceFrames(byte[] nal){
        for(int h=nalHeader(nal,0);h>=0;h=nalHeader(nal,h+1)){
            if((nal[h]&31)!=7)continue;
            int end=nalEnd(nal,nalHeader(nal,h+1));
            ByteArrayOutputStream rbsp=new ByteArrayOutputStream();
            int zeros=0;
            for(int i=h+1;i<end;i++){
                int v=nal[i]&255;
                if(zeros>=2&&v==3){zeros=0;continue;}
                rbsp.write(v);zeros=v==0?zeros+1:0;
            }
            try{
                Bits bits=new Bits(rbsp.toByteArray());
                int profile=bits.read(8);bits.read(8);bits.read(8);
                if(profile!=66&&profile!=77&&profile!=88)return -1;
                bits.ue();bits.ue();int poc=bits.ue();
                if(poc==0)bits.ue();
                else if(poc==1){bits.read(1);bits.ue();bits.ue();int cycle=bits.ue();if(cycle>255)return -1;for(int i=0;i<cycle;i++)bits.ue();}
                else if(poc!=2)return -1;
                int refs=bits.ue();return refs<=16?refs:-1;
            }catch(IllegalArgumentException invalid){return -1;}
        }
        return -1;
    }
    private static final class Bits {
        final byte[] bytes;int pos;
        Bits(byte[] bytes){this.bytes=bytes;}
        int read(int count){if(count<0||count>30||pos+count>bytes.length*8)throw new IllegalArgumentException("SPS bits");int n=0;for(int i=0;i<count;i++,pos++)n=(n<<1)|((bytes[pos/8]>>(7-pos%8))&1);return n;}
        int ue(){int zeros=0;while(read(1)==0){if(++zeros>24)throw new IllegalArgumentException("SPS ue");}return (1<<zeros)-1+read(zeros);}
    }
    static String describeSps(byte[] nal){for(int p=nalHeader(nal,0);p>=0;p=nalHeader(nal,p+1)){if((nal[p]&31)==7&&p+3<nal.length){int profile=nal[p+1]&255,flags=nal[p+2]&255,level=nal[p+3]&255;return "AVC "+(profile==66?((flags&0x40)!=0?"constrained baseline":"baseline"):"profile "+profile)+" L"+(level/10)+"."+(level%10);}}return "AVC SPS not detected";}
    void audio(byte[] raw,long us){
        int n=raw.length+7; if(n>8191)return;
        byte[] adts=new byte[n];adts[0]=(byte)0xff;adts[1]=(byte)0xf1;
        adts[2]=(byte)0x4c; // AAC-LC, 48 kHz, channel config high bit
        adts[3]=(byte)(0x80|((n>>11)&3));adts[4]=(byte)(n>>3);adts[5]=(byte)(((n&7)<<5)|0x1f);adts[6]=(byte)0xfc;
        System.arraycopy(raw,0,adts,7,raw.length);pes(AUDIO,0xc0,adts,us,false);
    }
    private void pes(int pid,int stream,byte[] data,long us,boolean key){
        long pts=Math.max(0,us)*90/1000+90000;
        int n=data.length+8;if((pid==VIDEO&&(!accessUnits||unboundedVideoPes))||n>65535)n=0;
        ByteArrayOutputStream pes=new ByteArrayOutputStream(data.length+14);
        append(pes,new byte[]{0,0,1,(byte)stream,(byte)(n>>8),(byte)n,(byte)(accessUnits&&pid==VIDEO?0x84:0x80),(byte)0x80,5,
            (byte)(0x21|((pts>>29)&0x0e)),(byte)(pts>>22),(byte)(1|((pts>>14)&0xfe)),(byte)(pts>>7),(byte)(1|((pts<<1)&0xfe))});
        append(pes,data);
        packetize(pid,pes.toByteArray(),pid==VIDEO?Math.max(0,pts-pcrLead):-1,key);
    }
    private void packetize(int pid,byte[] data,long pcr,boolean random){
        int pos=0;
        while(pos<data.length){
            boolean first=pos==0;boolean clock=first&&pcr>=0;
            int minAdapt=clock?8:0;
            int count=Math.min(data.length-pos,184-minAdapt);
            int adaptation=184-count;
            Arrays.fill(packet,(byte)0xff);
            packet[0]=0x47;packet[1]=(byte)((first?0x40:0)|(pid>>8));packet[2]=(byte)pid;
            packet[3]=(byte)((adaptation>0?0x30:0x10)|(cc[pid]++&15));
            if(adaptation>0){
                packet[4]=(byte)(adaptation-1);
                if(adaptation>1){
                    packet[5]=(byte)((clock?0x10:0)|(first&&random?0x40:0));
                    if(clock){
                        long t=pcr&0x1ffffffffL;
                        packet[6]=(byte)(t>>25);packet[7]=(byte)(t>>17);packet[8]=(byte)(t>>9);packet[9]=(byte)(t>>1);packet[10]=(byte)(((t&1)<<7)|0x7e);packet[11]=0;
                    }
                }
            }
            System.arraycopy(data,pos,packet,4+adaptation,count);append(out,packet);pos+=count;
        }
    }
    static byte[] annexB(byte[] input){
        if(input.length<4)return input;
        if(input[0]==0&&input[1]==0&&(input[2]==1||(input[2]==0&&input[3]==1)))return input;
        ByteArrayOutputStream out=new ByteArrayOutputStream();int pos=0;
        while(pos+4<=input.length){int n=((input[pos]&255)<<24)|((input[pos+1]&255)<<16)|((input[pos+2]&255)<<8)|(input[pos+3]&255);pos+=4;
            if(n<=0||n>input.length-pos)return input;
            append(out,new byte[]{0,0,0,1});out.write(input,pos,n);pos+=n;
        }
        return pos==input.length?out.toByteArray():input;
    }
}
