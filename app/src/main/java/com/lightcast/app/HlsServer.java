package com.lightcast.app;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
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
    private final boolean fast,direct,paced;
    private volatile int transportRate=3000000;
    private boolean requestKeyframe;
    private long maxWriteMs;
    void setTransportRate(int rate){transportRate=rate;}
    synchronized boolean consumeKeyframeRequest(){boolean result=requestKeyframe;requestKeyframe=false;return result;}
    private synchronized void recordWrite(long nanos){maxWriteMs=Math.max(maxWriteMs,nanos/1000000);}
    private final ArrayList<LiveClient> liveClients=new ArrayList<>();
    private final ByteArrayOutputStream bootstrap=new ByteArrayOutputStream();
    private boolean ready,closed;
    private int connections,overflows,maxQueue;
    synchronized int currentQueue(){int max=0;for(LiveClient client:liveClients)max=Math.max(max,client.queue.size());return max;}
    synchronized String diagnostics(){return "GETs "+connections+" · queue "+maxQueue+"/64 · drops "+overflows;}
    private static final class LiveClient { final Socket socket; boolean waiting; final ArrayBlockingQueue<byte[]> queue=new ArrayBlockingQueue<>(64); LiveClient(Socket s){socket=s;} }
    synchronized boolean liveReady(){return ready;}
    synchronized void publish(byte[] data,boolean key){
        if(data.length==0||closed)return;
        if(key){bootstrap.reset();ready=true;}
        if(ready){if(bootstrap.size()+data.length<=4*1024*1024)bootstrap.write(data,0,data.length);else{bootstrap.reset();ready=false;}}
        Iterator<LiveClient> it=liveClients.iterator();while(it.hasNext()){LiveClient client=it.next();if(client.waiting){if(!key)continue;client.waiting=false;}if(!client.queue.offer(data)){overflows++;it.remove();try{client.socket.close();}catch(IOException ignored){}}else maxQueue=Math.max(maxQueue,client.queue.size());}
    }
    private synchronized boolean register(LiveClient client){if(closed||liveClients.size()>=2)return false;if(paced){client.waiting=true;requestKeyframe=true;}else if(ready&&bootstrap.size()>0)client.queue.offer(bootstrap.toByteArray());liveClients.add(client);connections++;return true;}
    private synchronized void unregister(LiveClient client){liveClients.remove(client);}
    HlsServer(String control,boolean fast,boolean direct,boolean paced)throws Exception{
        this.fast=fast;this.direct=direct;this.paced=paced;
        URL url=new URL(control);receiver=InetAddress.getByName(url.getHost());
        local=Dlna.localAddress(receiver,url.getPort()==-1?80:url.getPort());
        if(local.isAnyLocalAddress()||local.isLoopbackAddress())throw new IOException("No local route to receiver");
        server=new ServerSocket();server.bind(new InetSocketAddress(local,0));
        new Thread(()->{while(!server.isClosed()){try{Socket s=server.accept();clients.submit(()->serve(s));}catch(Exception e){if(!server.isClosed())android.util.Log.w("Casty","HTTP accept",e);}}},"lightcast-http").start();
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
        OutputStream out=socket.getOutputStream();
        out.write(("HTTP/1.0 200 OK\r\nContent-Type: video/mp2t\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));out.flush();if(head)return;
        LiveClient client=new LiveClient(socket);if(!register(client))return;
        try{if(paced){servePaced(client,out);return;}while(!socket.isClosed()&&!server.isClosed()){
            byte[] data=client.queue.poll(5,TimeUnit.SECONDS);if(data==null)break;out.write(data);out.flush();
        }}catch(InterruptedException e){Thread.currentThread().interrupt();}finally{unregister(client);}
    }
    private void servePaced(LiveClient client,OutputStream out)throws IOException,InterruptedException{
        // Start at a freshly requested IDR, not a stale cached GOP.
        byte[] current=client.queue.poll(5,TimeUnit.SECONDS);if(current==null)return;
        int offset=0;
        TsPacer clock=new TsPacer();
        long next=System.nanoTime();
        while(!client.socket.isClosed()&&!server.isClosed()){
            long wait=next-System.nanoTime();if(wait>0)TimeUnit.NANOSECONDS.sleep(wait);
            long now=System.nanoTime();
            // Don't burst multiple missed ticks after a scheduler or network stall.
            if(now-next>TsPacer.TICK_NS*2)next=now;
            int packets=clock.packets(transportRate);
            byte[] batch=TsPacer.nullBatch(packets);
            int position=0;
            while(position<batch.length){
                if(current==null){current=client.queue.poll();offset=0;if(current==null)break;}
                int count=Math.min(batch.length-position,current.length-offset);
                System.arraycopy(current,offset,batch,position,count);
                position+=count;offset+=count;
                if(offset==current.length){current=null;offset=0;}
            }
            long before=System.nanoTime();out.write(batch);out.flush();recordWrite(System.nanoTime()-before);
            next+=TsPacer.TICK_NS;
        }
    }
    @Override public synchronized void close(){closed=true;for(LiveClient client:liveClients)try{client.socket.close();}catch(IOException ignored){}liveClients.clear();try{server.close();}catch(IOException ignored){}clients.shutdownNow();}
}
