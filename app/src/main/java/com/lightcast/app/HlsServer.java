package com.lightcast.app;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.util.*;
import java.util.concurrent.*;

/** Memory-only HLS server, scoped to the selected receiver and one random session path. */
final class HlsServer implements AutoCloseable {
    static final class Segment { private final long id; private final double duration; private final byte[] data; Segment(long id,double duration,byte[] data){this.id=id;this.duration=duration;this.data=data;} long id(){return id;} double duration(){return duration;} byte[] data(){return data;} }
    private final ArrayDeque<Segment> segments=new ArrayDeque<>();
    private final ExecutorService clients=Executors.newFixedThreadPool(4);
    private final ServerSocket server;
    private final String prefix="/"+UUID.randomUUID()+"/";
    private final InetAddress receiver;
    private final InetAddress local;
    private long next;
    private final boolean fast,direct,paced,ultra,liveHint,turbo,liveRecovery,fastStart;
    private static final long RECOVERY_AGE_NS=450_000_000L, RECOVERY_COOLDOWN_NS=1_000_000_000L;
    private volatile long lastSenderMs=-1,lastSenderNs;
    long senderMs(){return System.nanoTime()-lastSenderNs>3000000000L?-1:lastSenderMs;}
    private void recordSent(Chunk chunk){recordQueueAge(chunk);if(chunk.captureUs>=0){lastSenderMs=Math.max(0,System.nanoTime()/1000-chunk.captureUs)/1000;lastSenderNs=System.nanoTime();}}
    synchronized long queueMs(){long max=-1;long now=System.nanoTime();for(LiveClient client:liveClients){Chunk first=client.queue.peek();if(first!=null)max=Math.max(max,(now-first.enqueuedNs)/1000000);else max=Math.max(max,0);if(client.inFlight!=null)max=Math.max(max,(now-client.inFlight.enqueuedNs)/1000000);}return max;}
    private volatile int transportRate=3000000;
    private boolean requestKeyframe;
    private long maxWriteMs,maxPacingLateNs,catchupTicks,discardedTicks,slowWrites,blockedWriteNs,maxQueueAgeMs,totalBytes,firstWriteNs,lastWriteNs;
    private int sendBufferBytes;
    private long skippedPaddingBytes,writeWaits,liveResyncs,staleChunks;
    private long startupWaitMs=-1,startupIdrMs=-1;
    void setTransportRate(int rate){transportRate=rate;}
    synchronized boolean consumeKeyframeRequest(){boolean result=requestKeyframe;requestKeyframe=false;return result;}
    private synchronized void recordWrite(long nanos,int bytes,long now){maxWriteMs=Math.max(maxWriteMs,nanos/1000000);if(nanos>=20_000_000L){slowWrites++;blockedWriteNs+=nanos;}if(firstWriteNs==0)firstWriteNs=now-nanos;lastWriteNs=now;totalBytes+=bytes;}
    private synchronized void recordStartup(long wait,long idr){startupWaitMs=wait/1000000;startupIdrMs=idr/1000000;}
    private synchronized void recordPaddingSkip(int bytes){skippedPaddingBytes+=bytes;}
    private synchronized void recordWait(){writeWaits++;}
    private synchronized void recordSendBuffer(int bytes){sendBufferBytes=bytes;}
    private synchronized void recordQueueAge(Chunk chunk){maxQueueAgeMs=Math.max(maxQueueAgeMs,(System.nanoTime()-chunk.enqueuedNs)/1000000);}
    private synchronized void recordLate(long nanos,long recovered,long discarded){maxPacingLateNs=Math.max(maxPacingLateNs,nanos);catchupTicks+=recovered;discardedTicks+=discarded;}
    private final ArrayList<LiveClient> liveClients=new ArrayList<>();
    private final ByteArrayOutputStream bootstrap=new ByteArrayOutputStream();
    private boolean ready,closed;
    private int connections,overflows,maxQueue;
    synchronized long[] pressure(){return new long[]{blockedWriteNs,liveResyncs,overflows};}
    synchronized int currentQueue(){int max=0;for(LiveClient client:liveClients)max=Math.max(max,client.queue.size());return max;}
    synchronized String diagnostics(){return "5 ms pacing · "+(fastStart?"Fast start":"Standard start")+" · first IDR wait/send "+startupWaitMs+"/"+startupIdrMs+" ms · GETs "+connections+" · queue "+maxQueue+"/64 · drops "+overflows+" · max socket write "+maxWriteMs+" ms · max pacing late "+(maxPacingLateNs/1000000)+" ms · recovered ticks "+catchupTicks+" · missed "+discardedTicks+" · TCP buffer "+sendBufferBytes/1024+" KiB · writes ≥20 ms "+slowWrites+" ("+blockedWriteNs/1000000+" ms total) · peak queue age "+maxQueueAgeMs+" ms · writable waits "+writeWaits+" · live resyncs "+liveResyncs+" · stale chunks skipped "+staleChunks+" · skipped padding "+skippedPaddingBytes/1024+" KiB · actual TS "+String.format(Locale.US,"%.2f Mbps",lastWriteNs>firstWriteNs?totalBytes*8000.0/(lastWriteNs-firstWriteNs):0.0);}
    private static final class Chunk {final byte[] data;final long captureUs,enqueuedNs;Chunk(byte[] d,long c){data=d;captureUs=c;enqueuedNs=System.nanoTime();}}
    private static final class LiveClient { final Socket socket; boolean waiting,recovering; long lastRecoveryNs; volatile Chunk inFlight; final ArrayBlockingQueue<Chunk> queue=new ArrayBlockingQueue<>(64); LiveClient(Socket s){socket=s;} }
    synchronized boolean liveReady(){return ready;}
    void publish(byte[] data,boolean key){publish(data,key,-1);}
    synchronized void publish(byte[] data,boolean key,long captureUs){
        if(data.length==0||closed)return;
        if(key){if(!paced)bootstrap.reset();ready=true;}
        if(!paced&&ready){if(bootstrap.size()+data.length<=4*1024*1024)bootstrap.write(data,0,data.length);else{bootstrap.reset();ready=false;}}
        if(liveClients.isEmpty())return;
        Chunk chunk=new Chunk(data,captureUs);
        Iterator<LiveClient> it=liveClients.iterator();
        while(it.hasNext()){
            LiveClient client=it.next();
            Chunk oldest=client.queue.peek();
            long now=System.nanoTime();
            if(liveRecovery&&!client.waiting&&oldest!=null&&
                (client.queue.size()>=48||(now-oldest.enqueuedNs>=RECOVERY_AGE_NS&&now-client.lastRecoveryNs>=RECOVERY_COOLDOWN_NS))){
                // Keep any in-flight access unit intact; only skip unsent complete chunks.
                ArrayList<Chunk> discarded=new ArrayList<>();
                client.queue.drainTo(discarded);staleChunks+=discarded.size();
                client.waiting=true;client.recovering=true;client.lastRecoveryNs=now;liveResyncs++;
                if(!key)requestKeyframe=true;
            }
            Chunk nextChunk=chunk;
            if(client.waiting){
                if(!key){if(client.recovering)staleChunks++;continue;}
                if(client.recovering)nextChunk=new Chunk(TsMuxer.markDiscontinuity(data),captureUs);
                client.waiting=false;client.recovering=false;
            }
            if(!client.queue.offer(nextChunk)){overflows++;it.remove();try{client.socket.close();}catch(IOException ignored){}}
            else maxQueue=Math.max(maxQueue,client.queue.size());
        }
    }
    private synchronized boolean register(LiveClient client){if(closed||liveClients.size()>=2)return false;if(paced){client.waiting=true;requestKeyframe=true;}else if(ready&&bootstrap.size()>0)client.queue.offer(new Chunk(bootstrap.toByteArray(),-1));liveClients.add(client);connections++;return true;}
    private synchronized void unregister(LiveClient client){liveClients.remove(client);}
    HlsServer(String control,boolean fast,boolean direct,boolean paced,boolean ultra,boolean liveHint,boolean turbo,boolean liveRecovery,boolean fastStart)throws Exception{
        this.fast=fast;this.direct=direct;this.paced=paced;this.ultra=ultra;this.liveHint=liveHint;this.turbo=turbo;this.liveRecovery=liveRecovery;this.fastStart=fastStart;
        URL url=new URL(control);receiver=InetAddress.getByName(url.getHost());
        local=Dlna.localAddress(receiver,url.getPort()==-1?80:url.getPort());
        if(local.isAnyLocalAddress()||local.isLoopbackAddress())throw new IOException("No local route to receiver");
        server=ServerSocketChannel.open().socket();server.bind(new InetSocketAddress(local,0));
        new Thread(()->{while(!server.isClosed()){try{Socket s=server.getChannel().accept().socket();clients.submit(()->serve(s));}catch(Exception e){if(!server.isClosed())android.util.Log.w("Casty","HTTP accept",e);}}},"lightcast-http").start();
    }
    String url(){return "http://"+local.getHostAddress()+":"+server.getLocalPort()+prefix+(direct?"live.ts":"live.m3u8");}
    synchronized void add(double duration,byte[] bytes){segments.addLast(new Segment(next++,duration,bytes));while(segments.size()>24)segments.removeFirst();}
    synchronized int count(){return segments.size();}
    private synchronized byte[] playlist(){
        List<Segment> list=new ArrayList<>(segments);int first=Math.max(0,list.size()-(fast?3:4));long seq=list.isEmpty()?0:list.get(first).id();
        int target=1;for(Segment s:list)target=Math.max(target,(int)Math.ceil(s.duration()));
        StringBuilder b=new StringBuilder("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:"+target+"\n#EXT-X-MEDIA-SEQUENCE:"+seq+"\n#EXT-X-INDEPENDENT-SEGMENTS\n");
        for(int i=first;i<list.size();i++){Segment s=list.get(i);b.append(String.format(Locale.US,"#EXTINF:%.3f,\nseg%d.ts\n",s.duration(),s.id()));}
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }
    private synchronized byte[] segment(long n){for(Segment s:segments)if(s.id()==n)return s.data();return null;}
    private void serve(Socket socket){
        try(socket){socket.setSoTimeout(4000);if(!receiver.equals(socket.getInetAddress()))return;
            BufferedReader in=new BufferedReader(new InputStreamReader(socket.getInputStream(),StandardCharsets.US_ASCII));
            String request=in.readLine();if(request==null)return;
            String[] parts=request.split(" ");if(parts.length<3)return;
            for(int i=0;i<100;i++){String line=in.readLine();if(line==null||line.isEmpty())break;}
            boolean head=parts[0].equals("HEAD");boolean get=parts[0].equals("GET");String path=parts[1].split("\\?",2)[0];
            if(direct&&(get||head)&&path.equals(prefix+"live.ts")){serveLive(socket,head);return;}
            byte[] data=null;String type="text/plain";
            if((head||get)&&path.equals(prefix+"live.m3u8")){data=playlist();type="application/vnd.apple.mpegurl";}
            else if((head||get)&&path.startsWith(prefix+"seg")&&path.endsWith(".ts")){
                try{data=segment(Long.parseLong(path.substring(prefix.length()+3,path.length()-3)));type="video/mp2t";}catch(NumberFormatException ignored){}
            }
            int status=data!=null?200:404;if(data==null)data=new byte[0];
            OutputStream out=socket.getOutputStream();
            out.write(("HTTP/1.0 "+status+(status==200?" OK":" Not Found")+"\r\nContent-Type: "+type+"\r\nContent-Length: "+data.length+"\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            if(!head)out.write(data);out.flush();
        }catch(IOException ignored){}
    }
    private void serveLive(Socket socket,boolean head)throws IOException{
        socket.setTcpNoDelay(true);
        if(ultra)socket.setSendBufferSize(65536);
        if(!head)recordSendBuffer(socket.getSendBufferSize());
        OutputStream out=socket.getOutputStream();
        String headers="HTTP/1.0 200 OK\r\nContent-Type: video/mp2t\r\nCache-Control: no-store\r\nConnection: close\r\n";
        if(liveHint)headers+="transferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: "+Dlna.LIVE_FEATURES+"\r\nAccept-Ranges: none\r\n";
        out.write((headers+"\r\n").getBytes(StandardCharsets.US_ASCII));out.flush();if(head)return;
        LiveClient client=new LiveClient(socket);if(!register(client))return;
        try{if(paced){servePaced(client);return;}while(!socket.isClosed()&&!server.isClosed()){
            Chunk chunk=client.queue.poll(5,TimeUnit.SECONDS);if(chunk==null)break;client.inFlight=chunk;out.write(chunk.data);out.flush();recordSent(chunk);client.inFlight=null;
        }}catch(InterruptedException e){Thread.currentThread().interrupt();}finally{unregister(client);}
    }
    private void servePaced(LiveClient client)throws IOException,InterruptedException{
        try{android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);}catch(Exception ignored){}
        // Start at a freshly requested IDR, not a stale cached GOP.
        long startupBegin=System.nanoTime();
        Chunk current=client.queue.poll(5,TimeUnit.SECONDS);if(current==null)return;client.inFlight=current;
        long startupReady=System.nanoTime();boolean firstIdr=true;
        int offset=0;
        long tickNs=TsPacer.TICK_NS;
        TsPacer clock=new TsPacer(tickNs);
        long next=System.nanoTime();
        SocketChannel channel=client.socket.getChannel();
        channel.configureBlocking(false);
        byte[] lastBuffer=null;ByteBuffer wire=null;
        try(Selector selector=Selector.open()){
        channel.register(selector,SelectionKey.OP_WRITE);
        while(!client.socket.isClosed()&&!server.isClosed()){
            long wait=next-System.nanoTime();if(wait>0)TimeUnit.NANOSECONDS.sleep(wait);
            long now=System.nanoTime();
            // Recover brief Android scheduling stalls without accumulating a large burst.
            long late=Math.max(0,now-next);
            long due=1+late/tickNs;
            int ticks=TsPacer.boundedTicks(due);
            if(due>1)recordLate(late,ticks-1,due-ticks);
            boolean priming=fastStart&&firstIdr;
            int packets=clock.packets(priming?TsPacer.startupRate(transportRate):transportRate,ticks);
            if(due>ticks)next=now-(ticks-1L)*tickNs;
            int limit=packets*188;
            byte[] batch=clock.buffer(packets);
            int position=0;Chunk completed=null;
            while(position<limit){
                if(current==null){current=client.queue.poll();offset=0;client.inFlight=current;if(current==null)break;}
                int count=Math.min(limit-position,current.data.length-offset);
                System.arraycopy(current.data,offset,batch,position,count);
                position+=count;offset+=count;
                if(offset==current.data.length){if(current.captureUs>=0)completed=current;current=null;offset=0;if(priming)break;}
            }
            // Accelerate the first complete access unit only; never send a startup flood of null packets.
            if(priming)limit=position;else TsPacer.fillNulls(batch,position,limit);
            // Only one pending batch. Never enqueue padding behind a blocked TCP socket.
            if(lastBuffer!=batch){lastBuffer=batch;wire=ByteBuffer.wrap(batch);}
            wire.clear();wire.limit(limit);
            long before=System.nanoTime();
            while(wire.hasRemaining()){
                if(!channel.isOpen()||server.isClosed())throw new EOFException("Stream closed");
                int written=channel.write(wire);
                if(written>0)continue;
                recordWait();
                // Discard only whole unsent null packets; preserve video and any partial TS packet.
                int keep=TsPacer.trimPadding(wire.position(),position,wire.limit());
                if(keep<wire.limit()){recordPaddingSkip(wire.limit()-keep);wire.limit(keep);}
                if(!wire.hasRemaining())break;
                selector.select(20);selector.selectedKeys().clear();
                if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            }
            long after=System.nanoTime();recordWrite(after-before,wire.position(),after);if(completed!=null)recordSent(completed);client.inFlight=current;
            if(firstIdr&&current==null){recordStartup(startupReady-startupBegin,after-startupReady);firstIdr=false;}
            next+=ticks*tickNs;
        }
        }
    }
    @Override public synchronized void close(){closed=true;for(LiveClient client:liveClients)try{client.socket.close();}catch(IOException ignored){}liveClients.clear();try{server.close();}catch(IOException ignored){}clients.shutdownNow();}
}
