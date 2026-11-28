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
        System.out.println("TS smoke: packet alignment, continuity, PCR lead, 10s bitrate padding passed");
    }
}
