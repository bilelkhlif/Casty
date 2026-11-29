package com.lightcast.app;

import android.app.*;
import android.content.*;
import android.hardware.display.*;
import android.media.*;
import android.media.projection.*;
import android.os.*;
import android.util.DisplayMetrics;
import android.view.*;
import java.nio.ByteBuffer;
import java.util.Arrays;

public final class CastService extends Service {
    static volatile boolean running;
    static volatile String status="Ready";
    static volatile long encoderMs=-1,senderMs=-1,queueMs=-1;
    private long ageSumUs;
    private int ageCount;
    private volatile boolean active;
    private Thread worker;
    private String control;
    private MediaProjection projection;
    private VirtualDisplay display;
    private MediaCodec video,audio;
    private Surface surface;
    private ScreenCanvas canvas;
    private boolean direct,fast,fill,smooth,adaptive,ultra,liveHint,alpha,hybrid,turbo,videoOnly,liveRecovery,fastStart,lowRefs;
    private String referenceHint="standard";
    private int transportMultiplier=3;
    private int requestedFps,requestedMbps,activeFps,activeBitrate,initialBitrate;
    private int badWindows,goodWindows,receiverLead,gopSeconds,bitrateAdjustments;
    private long previousBlockedNs,previousResyncs,previousOverflows;
    private String avcInfo="waiting for SPS";
    private long lastTablesUs=-1,lastDiagnosticNs;
    private int framesSinceReport;
    private long lastFrameNs,maxGapMs,sessionMaxGapMs,maxKeyframeBytes,maxEncoderAgeUs;
    private boolean silentTrack;
    private long silentSamples;
    private static final byte[] SILENT_AAC={(byte)0x21,0x10,0x04,0x60,(byte)0x8c,0x1c};
    private long segmentUs;
    private final int[] continuity=new int[8192];
    private AudioRecord record;
    private HlsServer server;
    private android.net.wifi.WifiManager.WifiLock wifiLock;
    private final MediaCodec.BufferInfo videoInfo=new MediaCodec.BufferInfo();
    private long startNs,firstVideoPts=Long.MIN_VALUE,videoOffset,audioFrames,audioOffset=-1,lastVideoUs,segmentStart=-1;
    private boolean syncRequested,playIssued,withAudio;
    private byte[] config=new byte[0];
    private TsMuxer mux;

    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent i,int flags,int startId){
        if(i!=null&&"stop".equals(i.getAction())){stopSelf();return START_NOT_STICKY;}
        if(i==null||active)return START_NOT_STICKY;
        control=i.getStringExtra("control");withAudio=Build.VERSION.SDK_INT>=29&&i.getBooleanExtra("audio",false);int quality=i.getIntExtra("quality",1080);String mode=i.getStringExtra("mode");turbo=true;boolean selectedRate=mode!=null&&mode.matches("videoonly-x[2-8](-live)?(-faststart)?(-lowrefs)?");transportMultiplier=withAudio?3:selectedRate?mode.charAt("videoonly-x".length())-'0':("videoonly-boost".equals(mode)||"videoonly-boost-live".equals(mode))?4:("videoonly-lean".equals(mode)||"videoonly-lean-live".equals(mode))?2:3;liveRecovery=!withAudio&&((selectedRate&&mode.contains("-live"))||"videoonly-lean-live".equals(mode)||"videoonly-live".equals(mode)||"videoonly-boost-live".equals(mode));fastStart=!withAudio&&selectedRate&&mode.contains("-faststart");lowRefs=!withAudio&&selectedRate&&mode.contains("-lowrefs");referenceHint=lowRefs?"requested 1 (unverified)":"standard";videoOnly=!withAudio&&(selectedRate||transportMultiplier!=3||liveRecovery||"videoonly".equals(mode)||"videoonly-longgop".equals(mode));gopSeconds=videoOnly&&"videoonly-longgop".equals(mode)?2:1;hybrid=turbo||"hybrid".equals(mode);alpha=hybrid||"alpha".equals(mode);liveHint=alpha||"live".equals(mode);receiverLead=Math.max(0,Math.min(180,i.getIntExtra("receiverLead",0)));ultra=liveHint||"ultra".equals(mode);smooth=ultra||"smooth".equals(mode);direct=smooth||"direct".equals(mode);fast=!"stable".equals(mode);fill=i.getBooleanExtra("fill",false);segmentUs=smooth?1000000:fast?250000:750000;
        requestedFps=i.getIntExtra("fps",smooth?30:20);requestedMbps=i.getIntExtra("mbps",0);adaptive=smooth&&(i.getBooleanExtra("adaptive",false)||(liveRecovery&&requestedMbps==0));
        Intent data=i.getParcelableExtra("data");int result=i.getIntExtra("result",Activity.RESULT_CANCELED);
        NotificationManager nm=getSystemService(NotificationManager.class);nm.createNotificationChannel(new NotificationChannel("cast","Screen casting",NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,CastService.class).setAction("stop"),PendingIntent.FLAG_IMMUTABLE);
        Notification notification=new Notification.Builder(this,"cast").setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle("Casty").setContentText("Screen capture active").setOngoing(true).addAction(new Notification.Action.Builder(null,"Stop",stop).build()).build();
        if(Build.VERSION.SDK_INT>=29)startForeground(1,notification,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);else startForeground(1,notification);
        encoderMs=senderMs=queueMs=-1;active=true;running=true;status="Starting screen capture...";
        worker=new Thread(()->runCapture(result,data,quality),"lightcast-capture");worker.start();
        return START_NOT_STICKY;
    }
    private void runCapture(int result,Intent data,int quality){
        String failure=null;
        try{try{android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);}catch(Exception ignored){}
            if(data==null||control==null)throw new IllegalArgumentException("Missing consent or receiver");
            projection=getSystemService(MediaProjectionManager.class).getMediaProjection(result,data);
            if(projection==null)throw new IllegalStateException("Screen capture permission unavailable");
            projection.registerCallback(new MediaProjection.Callback(){@Override public void onStop(){active=false;stopSelf();}},new Handler(Looper.getMainLooper()));
            silentTrack=smooth&&!withAudio&&!videoOnly;
            try{
                android.net.wifi.WifiManager wifi=(android.net.wifi.WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);
                if(wifi!=null){wifiLock=wifi.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF,"Casty:stream");wifiLock.setReferenceCounted(false);wifiLock.acquire();}
            }catch(Exception e){android.util.Log.w("Casty","Wi-Fi performance lock unavailable",e);}
            server=new HlsServer(control,fast,direct,smooth,ultra,liveHint,turbo,liveRecovery,fastStart);
            WindowManager wm=(WindowManager)getSystemService(WINDOW_SERVICE);
            DisplayMetrics dm=new DisplayMetrics();wm.getDefaultDisplay().getRealMetrics(dm);
            int sourceW=dm.widthPixels,sourceH=dm.heightPixels;
            final int w=quality==1080?1920:quality==480?854:1280,h=quality==1080?1080:quality==480?480:720;
            MediaFormat fmt=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,w,h);
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            video=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            MediaCodecInfo.CodecCapabilities caps=video.getCodecInfo().getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC);
            MediaCodecInfo.VideoCapabilities vc=caps.getVideoCapabilities();
            activeFps=0;
            for(int candidate:new int[]{60,50,30,25,20}){
                if(candidate<=requestedFps&&vc.areSizeAndRateSupported(w,h,candidate)){activeFps=candidate;break;}
            }
            if(activeFps==0)throw new IllegalStateException("Encoder does not support this resolution; try 480p or 720p");
            int base=ultra?(quality==1080?3000000:quality==480?1000000:1500000):smooth?(quality==1080?4000000:quality==480?1000000:2000000):(quality==1080?6000000:quality==480?1500000:3500000);
            int bitrate=requestedMbps>0?requestedMbps*1000000:base;
            activeBitrate=initialBitrate=vc.getBitrateRange().clamp(Math.min(8000000,bitrate));
            fmt.setInteger(MediaFormat.KEY_BIT_RATE,activeBitrate);fmt.setInteger(MediaFormat.KEY_FRAME_RATE,activeFps);
            if(smooth){
                MediaCodecInfo.EncoderCapabilities ec=caps.getEncoderCapabilities();
                if(ec.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR))fmt.setInteger(MediaFormat.KEY_BITRATE_MODE,MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
                server.setTransportRate(transportRate(activeBitrate));
            }
            fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,gopSeconds);fmt.setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
            if(alpha){for(MediaCodecInfo.CodecProfileLevel pl:caps.profileLevels){if(pl.profile==MediaCodecInfo.CodecProfileLevel.AVCProfileConstrainedBaseline){fmt.setInteger(MediaFormat.KEY_PROFILE,pl.profile);break;}}}
            if(Build.VERSION.SDK_INT>=29)fmt.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);
            if(ultra){
                fmt.setInteger(MediaFormat.KEY_PRIORITY,0);
                fmt.setInteger(MediaFormat.KEY_OPERATING_RATE,activeFps);
                fmt.setInteger("latency",0);
            }
            // Non-standard encoder hint: devices may ignore it. Verify actual SPS below.
            if(lowRefs)fmt.setInteger("max-ref-frames",1);
            try{video.configure(fmt,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);}
            catch(IllegalArgumentException|MediaCodec.CodecException e){
                if(!ultra)throw e;
                if(lowRefs)referenceHint="encoder fallback (hint not applied)";
                String name=video.getName();releaseCodec(video);video=null;
                video=MediaCodec.createByCodecName(name);
                MediaFormat fallback=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,w,h);
                fallback.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                fallback.setInteger(MediaFormat.KEY_BIT_RATE,activeBitrate);fallback.setInteger(MediaFormat.KEY_FRAME_RATE,activeFps);
                fallback.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,gopSeconds);fallback.setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
                if(ecSupportsCbr(caps))fallback.setInteger(MediaFormat.KEY_BITRATE_MODE,MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
                if(Build.VERSION.SDK_INT>=29)fallback.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);
                video.configure(fallback,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
            }
            surface=video.createInputSurface();video.start();
            canvas=new ScreenCanvas(surface,w,h,sourceW,sourceH,fill,activeFps);
            if(withAudio)setupAudio();
            startNs=System.nanoTime();
            display=projection.createVirtualDisplay("Casty",sourceW,sourceH,dm.densityDpi,DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,canvas.input(),null,null);
            long nextRotationCheck=0;
            if(record!=null)record.startRecording();
            status="Encoding "+w+" × "+h+" @ "+activeFps+" FPS"+(activeFps<requestedFps?" (encoder fallback from "+requestedFps+")":"")+"; preparing stream...";
            while(active){
                long now=System.nanoTime();
                if(now>=nextRotationCheck){
                    nextRotationCheck=now+250_000_000L;
                    wm.getDefaultDisplay().getRealMetrics(dm);
                    if(dm.widthPixels!=sourceW||dm.heightPixels!=sourceH){
                        sourceW=dm.widthPixels;sourceH=dm.heightPixels;
                        canvas.resize(sourceW,sourceH);display.resize(sourceW,sourceH,dm.densityDpi);
                    }
                }
                if(withAudio)feedAudio();
                if(smooth&&server.consumeKeyframeRequest()){Bundle p=new Bundle();p.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0);video.setParameters(p);}
                drainVideo();
                canvas.draw();
                drainVideo();
                if(withAudio)drainAudio();
                if(!playIssued&&(direct?server.liveReady():server.count()>=3)){
                    playIssued=true;String url=server.url();
                    new Thread(()->{try{if(active){Dlna.play(control,url,direct,liveHint);if(active)status="Playback requested · "+w+" × "+h+(withAudio?" · AAC audio":" · video only");}}catch(Exception e){if(active){status="Receiver control failed: "+e.getMessage();active=false;stopSelf();}}},"lightcast-play").start();
                }
                if(playIssued&&now-lastDiagnosticNs>=2_000_000_000L){
                    if(lastDiagnosticNs>0&&active){
                        double measured=framesSinceReport*1e9/(now-lastDiagnosticNs);
                        if(adaptive)adjustBitrate(measured);
                        encoderMs=ageCount==0?-1:ageSumUs/ageCount/1000;senderMs=server.senderMs();queueMs=server.queueMs();
                        status=(liveRecovery?("Turbo live recovery "+transportMultiplier+"x"):videoOnly?("Turbo video-only "+transportMultiplier+"x"):turbo?"AlphaSAT Turbo":hybrid?"AlphaSAT Hybrid":alpha?"AlphaSAT optimized":liveHint?"DLNA live":ultra?"Direct ultra":smooth?"Direct smooth":direct?"Direct original":"HLS")+" · "+w+" × "+h+" · "+String.format(java.util.Locale.US,"%.1f / %d fps · %.1f Mbps",measured,activeFps,activeBitrate/1e6)+(activeFps<requestedFps?" (requested "+requestedFps+")":"")+" · max frame gap "+maxGapMs+" ms · session max frame gap "+sessionMaxGapMs+" ms · peak encode "+maxEncoderAgeUs/1000+" ms · max IDR "+maxKeyframeBytes/1024+" KiB · GOP "+gopSeconds+" s · "+(adaptive?"Auto congestion control · adjustments "+bitrateAdjustments+" · ":"")+server.diagnostics()+(alpha?" · "+avcInfo+" · Ref hint "+referenceHint+" · PCR margin "+receiverLead+" ms · TS "+String.format(java.util.Locale.US,"%.2f Mbps",transportRate(activeBitrate)/1e6):"");
                    }
                    lastDiagnosticNs=now;framesSinceReport=0;maxGapMs=0;ageSumUs=0;ageCount=0;
                }
                Thread.sleep(ultra||activeFps>=50?1:4);
            }
        }catch(Exception e){failure="Capture failed: "+e.getClass().getSimpleName()+": "+e.getMessage();android.util.Log.e("Casty",failure,e);}
        finally{
            active=false;
            if(display!=null)display.release();
            if(record!=null){try{record.stop();}catch(Exception ignored){}record.release();}
            if(canvas!=null)canvas.close();
            releaseCodec(video);releaseCodec(audio);
            if(surface!=null)surface.release();
            if(projection!=null)try{projection.stop();}catch(Exception ignored){}
            if(server!=null)server.close();
            if(wifiLock!=null&&wifiLock.isHeld())try{wifiLock.release();}catch(Exception ignored){}
            if(playIssued&&control!=null)try{Dlna.stop(control);}catch(Exception ignored){}
            running=false;
            if(failure!=null)status=failure;else if(!status.startsWith("Receiver control failed"))status="Stopped";
            stopSelf();
        }
    }
    private static boolean ecSupportsCbr(MediaCodecInfo.CodecCapabilities caps){return caps.getEncoderCapabilities().isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);}
    private int transportRate(int videoRate){return (turbo?Math.min(24000000,Math.max(transportMultiplier==2?2500000:transportMultiplier==3?4500000:6000000,videoRate*transportMultiplier)):ultra?Math.max(3500000,videoRate*2):videoRate+Math.max(1000000,videoRate/3))+(withAudio?192000:(silentTrack||videoOnly)?32000:0);}
    private void adjustBitrate(double measured){
        long[] pressure=server.pressure();
        long blocked=pressure[0]-previousBlockedNs,resyncs=pressure[1]-previousResyncs,overflows=pressure[2]-previousOverflows;
        previousBlockedNs=pressure[0];previousResyncs=pressure[1];previousOverflows=pressure[2];
        boolean congested=server.currentQueue()>=8||blocked>=150_000_000L||resyncs>0||overflows>0;
        if(congested){badWindows++;goodWindows=0;}else{goodWindows++;badWindows=0;}
        int target=activeBitrate;
        // React to measured delivery pressure, not an isolated encoder or UI stall.
        // Recover conservatively to avoid oscillating around the receiver's capacity.
        if(badWindows>=1){target=Math.max(Math.min(initialBitrate,750000),(int)(activeBitrate*0.75));badWindows=0;}
        else if(goodWindows>=10){target=Math.min(initialBitrate,(int)(activeBitrate*1.10));goodWindows=0;}
        if(target!=activeBitrate){
            try{Bundle p=new Bundle();p.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE,target);video.setParameters(p);activeBitrate=target;bitrateAdjustments++;server.setTransportRate(transportRate(target));}
            catch(Exception e){adaptive=false;android.util.Log.w("Casty","Adaptive bitrate unavailable",e);}
        }
    }
    private long nowUs(){return (System.nanoTime()-startNs)/1000;}
    private void setupAudio()throws Exception{
        AudioPlaybackCaptureConfiguration capture=new AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build();
        AudioFormat af=new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build();
        int min=AudioRecord.getMinBufferSize(48000,AudioFormat.CHANNEL_IN_STEREO,AudioFormat.ENCODING_PCM_16BIT);
        record=new AudioRecord.Builder().setAudioFormat(af).setBufferSizeInBytes(Math.max(16384,min*2)).setAudioPlaybackCaptureConfig(capture).build();
        if(record.getState()!=AudioRecord.STATE_INITIALIZED)throw new IllegalStateException("Playback audio unavailable");
        MediaFormat a=MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,48000,2);
        a.setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC);a.setInteger(MediaFormat.KEY_BIT_RATE,128000);a.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,16384);
        audio=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);audio.configure(a,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);audio.start();
    }
    private final ByteBuffer pcm=ByteBuffer.allocateDirect(4096);
    private byte[] pendingPcm;
    private long pendingPts;
    private void feedAudio(){
        if(pendingPcm==null){
            pcm.clear();int n=record.read(pcm,pcm.capacity(),AudioRecord.READ_NON_BLOCKING);
            if(n<=0)return;
            if(audioOffset<0)audioOffset=Math.max(0,nowUs()-(n/4L)*1000000/48000);
            pendingPts=audioOffset+audioFrames*1000000/48000;audioFrames+=n/4;
            pendingPcm=new byte[n];pcm.position(0);pcm.get(pendingPcm,0,n);
        }
        int i=audio.dequeueInputBuffer(0);if(i<0)return;
        ByteBuffer buf=audio.getInputBuffer(i);if(buf==null)throw new IllegalStateException("Missing audio input buffer");
        buf.clear();buf.put(pendingPcm);audio.queueInputBuffer(i,0,pendingPcm.length,pendingPts,0);pendingPcm=null;
    }
    private static byte[] bytes(ByteBuffer buffer,MediaCodec.BufferInfo info){ByteBuffer b=buffer.duplicate();b.position(info.offset);b.limit(info.offset+info.size);byte[] data=new byte[info.size];b.get(data);return data;}
    private static byte[] copy(ByteBuffer b){if(b==null)return new byte[0];ByteBuffer v=b.duplicate();byte[] x=new byte[v.remaining()];v.get(x);return TsMuxer.annexB(x);}
    private static byte[] concat(byte[] a,byte[] b){byte[] x=Arrays.copyOf(a,a.length+b.length);System.arraycopy(b,0,x,a.length,b.length);return x;}
    private void drainVideo(){
        MediaCodec.BufferInfo info=videoInfo;
        for(int n=0;n<12;n++){
            int idx=video.dequeueOutputBuffer(info,0);
            if(idx==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){MediaFormat f=video.getOutputFormat();config=concat(copy(f.getByteBuffer("csd-0")),copy(f.getByteBuffer("csd-1")));if(alpha)avcInfo=TsMuxer.describeSps(config)+" · SPS max refs "+TsMuxer.maxReferenceFrames(config);continue;}
            if(idx<0)break;
            try{
                ByteBuffer b=video.getOutputBuffer(idx);if(b==null||info.size==0)continue;
                byte[] data=TsMuxer.annexB(bytes(b,info));
                if((info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)!=0){config=data;if(alpha)avcInfo=TsMuxer.describeSps(config)+" · SPS max refs "+TsMuxer.maxReferenceFrames(config);continue;}
                if(firstVideoPts==Long.MIN_VALUE){firstVideoPts=info.presentationTimeUs;videoOffset=Math.max(0,nowUs()-50000);}
                long us=Math.max(lastVideoUs,info.presentationTimeUs-firstVideoPts+videoOffset);lastVideoUs=us;
                boolean key=(info.flags&MediaCodec.BUFFER_FLAG_KEY_FRAME)!=0;
                long frameNs=System.nanoTime();long ageUs=frameNs/1000-info.presentationTimeUs;
                boolean validAge=ageUs>=0&&ageUs<10000000;
                if(validAge){ageSumUs+=ageUs;ageCount++;maxEncoderAgeUs=Math.max(maxEncoderAgeUs,ageUs);}
                if(key)maxKeyframeBytes=Math.max(maxKeyframeBytes,data.length);
                if(lastFrameNs!=0){long gap=(frameNs-lastFrameNs)/1000000;maxGapMs=Math.max(maxGapMs,gap);sessionMaxGapMs=Math.max(sessionMaxGapMs,gap);}lastFrameNs=frameNs;framesSinceReport++;
                if(key&&(mux==null||(!smooth&&us-segmentStart>=segmentUs))){
                    if(mux!=null&&!direct)server.add((us-segmentStart)/1000000.0,mux.bytes());
                    mux=new TsMuxer(withAudio||silentTrack,continuity,alpha?receiverLead:ultra?90:smooth?180:0,alpha);segmentStart=us;syncRequested=false;lastTablesUs=us;
                    if(silentTrack)silentSamples=(us*48000L+999999)/1000000;
                }
                if(mux!=null){
                    if(smooth&&us!=lastTablesUs&&(key||us-lastTablesUs>=(hybrid?80000:100000))){mux.tables();lastTablesUs=us;}
                    mux.video(hybrid?TsMuxer.cleanAccessUnit(config,data,key):key?concat(config,data):data,us,key);
                    if(silentTrack){
                        long targetSamples=us*48000L/1000000;
                        if(targetSamples-silentSamples>4800)silentSamples=targetSamples;
                        while(silentSamples<=targetSamples){mux.audio(SILENT_AAC,silentSamples*1000000L/48000);silentSamples+=1024;}
                    }
                    if(direct){byte[] payload=mux.takeBytes();server.publish(payload,smooth?(key&&(!liveRecovery||TsMuxer.hasIdr(data))):key&&us==segmentStart,validAge?info.presentationTimeUs:-1);}
                    if(!smooth&&!syncRequested&&us-segmentStart>=segmentUs){Bundle p=new Bundle();p.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0);video.setParameters(p);syncRequested=true;}
                }
            }finally{video.releaseOutputBuffer(idx,false);}
        }
    }
    private void drainAudio(){
        MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
        for(int n=0;n<24;n++){
            int idx=audio.dequeueOutputBuffer(info,0);
            if(idx==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED)continue;
            if(idx<0)break;
            try{ByteBuffer b=audio.getOutputBuffer(idx);if(b!=null&&info.size>0&&(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0&&mux!=null&&info.presentationTimeUs>=segmentStart){mux.audio(bytes(b,info),info.presentationTimeUs);if(direct)server.publish(mux.takeBytes(),false);}}
            finally{audio.releaseOutputBuffer(idx,false);}
        }
    }
    private static void releaseCodec(MediaCodec c){if(c!=null){try{c.stop();}catch(Exception ignored){}c.release();}}
    @Override public void onDestroy(){active=false;super.onDestroy();}
}
