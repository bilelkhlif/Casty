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
    HlsServer(String control)throws Exception{
        URL url=new URL(control);receiver=InetAddress.getByName(url.getHost());
        try(DatagramSocket route=new DatagramSocket()){Dlna.bindWifi(route);route.connect(receiver,url.getPort()==-1?80:url.getPort());local=route.getLocalAddress();}
        if(local.isAnyLocalAddress()||local.isLoopbackAddress())throw new IOException("No local route to receiver");
        server=new ServerSocket();server.bind(new InetSocketAddress(local,0));
        new Thread(()->{while(!server.isClosed()){try{Socket s=server.accept();clients.submit(()->serve(s));}catch(Exception e){if(!server.isClosed())android.util.Log.w("Casty","HTTP accept",e);}}},"lightcast-http").start();
    }
    String url(){return "http://"+local.getHostAddress()+":"+server.getLocalPort()+prefix+"live.m3u8";}
    synchronized void add(double duration,byte[] bytes){segments.addLast(new Segment(next++,duration,bytes));while(segments.size()>24)segments.removeFirst();}
    synchronized int count(){return segments.size();}
    private synchronized byte[] playlist(){
        List<Segment> list=new ArrayList<>(segments);int first=Math.max(0,list.size()-4);long seq=list.isEmpty()?0:list.get(first).id();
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
    @Override public void close(){try{server.close();}catch(IOException ignored){}clients.shutdownNow();}
}
