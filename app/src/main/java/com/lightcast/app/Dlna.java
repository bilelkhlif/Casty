package com.lightcast.app;

import android.content.Context;
import android.net.wifi.WifiManager;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;
import org.json.*;

final class Dlna {
    private static final String AV="urn:schemas-upnp-org:service:AVTransport:1";
    private static volatile android.net.Network wifiNetwork;
    static android.net.Network wifi(Context context){
        android.net.ConnectivityManager cm=(android.net.ConnectivityManager)context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if(cm!=null)for(android.net.Network n:cm.getAllNetworks()){
            android.net.NetworkCapabilities c=cm.getNetworkCapabilities(n);
            if(c!=null&&c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI))return n;
        }
        return null;
    }
    private static final java.util.concurrent.ConcurrentHashMap<String,InetAddress> localRoutes=new java.util.concurrent.ConcurrentHashMap<>();
    static InetAddress localAddress(InetAddress receiver,int port)throws IOException{
        InetAddress known=localRoutes.get(receiver.getHostAddress());
        if(known!=null&&!known.isAnyLocalAddress()&&!known.isLoopbackAddress()){
            try{if(NetworkInterface.getByInetAddress(known)!=null)return known;}catch(SocketException ignored){}
        }
        try(Socket s=openSocket(receiver.getHostAddress(),port,3500)){return s.getLocalAddress();}
    }
    private static Socket openSocket(String host,int port,int timeout)throws IOException{
        Socket s=new Socket();
        try{
            s.connect(new InetSocketAddress(host,port),timeout);
            return s;
        }catch(IOException first){
            try{s.close();}catch(IOException ignored){}
            android.net.Network network=wifiNetwork;
            if(network==null)throw first;
            Socket fallback=new Socket();
            try{
                network.bindSocket(fallback);
                fallback.connect(new InetSocketAddress(host,port),timeout);
                return fallback;
            }catch(IOException second){
                try{fallback.close();}catch(IOException ignored){}
                throw new IOException("Default route: "+first.getMessage()+"; Wi-Fi fallback: "+second.getMessage(),first);
            }
        }
    }
    private static HttpURLConnection connection(URL u)throws IOException{
        android.net.Network n=wifiNetwork;
        return (HttpURLConnection)(n==null?u.openConnection(Proxy.NO_PROXY):n.openConnection(u,Proxy.NO_PROXY));
    }
    static JSONArray discover(Context context)throws Exception{
        wifiNetwork=wifi(context);
        WifiManager wifi=(WifiManager)context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock lock=wifi==null?null:wifi.createMulticastLock("casty");
        if(lock!=null)lock.acquire();
        Set<String> locations=new LinkedHashSet<>();
        try(DatagramSocket sock=new DatagramSocket(null)){
            sock.bind(new InetSocketAddress(0));
            String[] targets={"ssdp:all","upnp:rootdevice","urn:schemas-upnp-org:device:MediaRenderer:1","urn:schemas-upnp-org:service:AVTransport:1"};
            for(String target:targets){
                byte[] query=("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: "+target+"\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
                sock.send(new DatagramPacket(query,query.length,InetAddress.getByName("239.255.255.250"),1900));
            }
            long end=System.currentTimeMillis()+4500;
            while(System.currentTimeMillis()<end){
                sock.setSoTimeout((int)Math.max(1,end-System.currentTimeMillis()));
                byte[] buf=new byte[8192];DatagramPacket p=new DatagramPacket(buf,buf.length);
                try{sock.receive(p);}catch(SocketTimeoutException e){break;}
                String s=new String(p.getData(),0,p.getLength(),StandardCharsets.US_ASCII);
                for(String line:s.split("\\r?\\n"))if(line.toLowerCase(Locale.ROOT).startsWith("location:")){
                    String location=line.substring(9).trim();
                    try{
                        URL u=new URL(location);
                        if(u.getProtocol().equals("http"))locations.add(new URL("http",p.getAddress().getHostAddress(),u.getPort(),u.getFile()).toString());
                    }catch(Exception ignored){}
                }
            }
        }finally{if(lock!=null)lock.release();}
        JSONArray result=new JSONArray();Set<String> seen=new HashSet<>();
        for(String loc:locations)try{JSONObject item=describe(loc,1800);if(item!=null&&seen.add(item.getString("control")))result.put(item);}catch(Exception e){android.util.Log.d("Casty","Description rejected: "+loc,e);}
        return result;
    }
    static JSONArray manual(Context context,String input)throws Exception{
        wifiNetwork=wifi(context);
        String[] parts=input.trim().split(":",-1);
        if(parts.length>2||!parts[0].matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))throw new IOException("Enter a local IPv4 address, optionally :port.");
        for(String octet:parts[0].split("\\."))if(Integer.parseInt(octet)>255)throw new IOException("Invalid IP address.");
        InetAddress ip=InetAddress.getByName(parts[0]);
        if(!ip.isSiteLocalAddress())throw new IOException("Enter a private LAN IPv4 address.");
        String host=ip.getHostAddress();
        List<Integer> ports=new ArrayList<>();
        if(parts.length==2){
            int p;try{p=Integer.parseInt(parts[1]);}catch(NumberFormatException e){throw new IOException("Invalid port.");}
            if(p<1||p>65535)throw new IOException("Invalid port.");ports.add(p);
        }else{
            for(int p:new int[]{49160,49153,49152,80,8080,1900})ports.add(p);
            for(int p=49152;p<=49231;p++)if(!ports.contains(p))ports.add(p);
        }
        if(parts.length==2){
            JSONObject result=probeDetailed(host,ports.get(0),5000);
            return new JSONArray().put(result);
        }
        java.util.concurrent.ExecutorService pool=java.util.concurrent.Executors.newFixedThreadPool(12);
        java.util.concurrent.CompletionService<JSONObject> jobs=new java.util.concurrent.ExecutorCompletionService<>(pool);
        try{
            for(int p:ports)jobs.submit(()->probeReceiver(host,p,parts.length==2?3500:900));
            long deadline=System.currentTimeMillis()+12000;
            for(int i=0;i<ports.size();i++){
                java.util.concurrent.Future<JSONObject> next=jobs.poll(Math.max(1,deadline-System.currentTimeMillis()),java.util.concurrent.TimeUnit.MILLISECONDS);
                if(next==null)break;JSONObject item=next.get();if(item!=null)return new JSONArray().put(item);
            }
            return new JSONArray();
        }finally{pool.shutdownNow();}
    }
    private static JSONObject probeReceiver(String host,int port,int timeout){
        try{return probeDetailed(host,port,timeout);}catch(Exception e){return null;}
    }
    private static JSONObject probeDetailed(String host,int port,int timeout)throws Exception{
        String base="http://"+host+":"+port;
        String diagnostic;
        try{
            JSONObject item=describe(base+"/description.xml",timeout);
            if(item!=null)return item;
            diagnostic="description has no AVTransport service";
        }catch(Exception e){diagnostic="GET "+e.getClass().getSimpleName()+": "+e.getMessage();}
        String control=base+"/_urn:schemas-upnp-org:service:AVTransport_control";
        try{
            String response=soapResponse(control,"GetTransportInfo","<InstanceID>0</InstanceID>",timeout);
            if(!response.contains("GetTransportInfoResponse"))throw new IOException("Unexpected SOAP response");
            return new JSONObject().put("name","AlphaSAT / GX Renderer").put("host",host).put("control",control);
        }catch(Exception e){throw new IOException(diagnostic+"; SOAP "+e.getClass().getSimpleName()+": "+e.getMessage());}
    }
    private static String readLine(InputStream in)throws IOException{
        ByteArrayOutputStream b=new ByteArrayOutputStream();
        for(int i=0;i<8192;i++){
            int c=in.read();if(c<0)return b.size()==0?null:b.toString("US-ASCII");
            if(c==10)return b.toString("US-ASCII").replace("\r","");
            b.write(c);
        }
        throw new IOException("HTTP line too long");
    }
    private static void readBytes(InputStream in,ByteArrayOutputStream out,int count)throws IOException{
        if(count<0||count>131072-out.size())throw new IOException("Response too large");
        byte[] buf=new byte[4096];
        while(count>0){int n=in.read(buf,0,Math.min(count,buf.length));if(n<0)throw new EOFException("Truncated HTTP response");out.write(buf,0,n);count-=n;}
    }
    private static byte[] request(URL url,String action,byte[] payload,int timeout)throws Exception{
        if(!"http".equals(url.getProtocol()))throw new IOException("Expected HTTP receiver");
        int port=url.getPort()==-1?80:url.getPort();
        try(Socket s=openSocket(url.getHost(),port,timeout)){
            s.setSoTimeout(timeout);
            localRoutes.put(s.getInetAddress().getHostAddress(),s.getLocalAddress());
            String path=url.getFile().isEmpty()?"/":url.getFile();
            String header=(action==null?"GET":"POST")+" "+path+" HTTP/1.1\r\nHost: "+url.getHost()+":"+port+"\r\nUser-Agent: curl/8.22.0\r\nAccept: */*\r\n";
            if(action!=null)header+="Content-Type: text/xml; charset=\"utf-8\"\r\nSOAPAction: \""+AV+"#"+action+"\"\r\nContent-Length: "+payload.length+"\r\nConnection: close\r\n";
            OutputStream out=s.getOutputStream();out.write((header+"\r\n").getBytes(StandardCharsets.US_ASCII));if(payload!=null)out.write(payload);out.flush();
            InputStream in=new BufferedInputStream(s.getInputStream());
            String status=readLine(in);if(status==null)throw new IOException("No HTTP response");
            String[] tokens=status.split(" ",3);if(tokens.length<2||!tokens[1].equals("200"))throw new IOException(status);
            int length=-1;boolean chunked=false;boolean ended=false;
            for(int i=0;i<100;i++){
                String line=readLine(in);if(line==null)throw new EOFException("Incomplete headers");
                if(line.isEmpty()){ended=true;break;}
                int colon=line.indexOf(':');if(colon<0)continue;
                String key=line.substring(0,colon).trim(),val=line.substring(colon+1).trim();
                if(key.equalsIgnoreCase("Content-Length"))length=Integer.parseInt(val);
                if(key.equalsIgnoreCase("Transfer-Encoding"))chunked=val.toLowerCase(Locale.ROOT).contains("chunked");
            }
            if(!ended)throw new IOException("Too many HTTP headers");
            ByteArrayOutputStream body=new ByteArrayOutputStream();
            if(chunked){while(true){String line=readLine(in);if(line==null)throw new EOFException("Missing chunk");int count=Integer.parseInt(line.split(";",2)[0].trim(),16);if(count==0)break;readBytes(in,body,count);if(!"".equals(readLine(in)))throw new IOException("Invalid chunk delimiter");}}
            else if(length>=0)readBytes(in,body,length);
            else {byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1){if(body.size()+n>131072)throw new IOException("Response too large");body.write(buf,0,n);}}
            return body.toByteArray();
        }
    }
    private static JSONObject describe(String loc,int timeout)throws Exception{
        URL url=new URL(loc);byte[] raw=request(url,null,null,timeout);
        String xml=new String(raw,StandardCharsets.UTF_8).replace(String.valueOf((char)0),"");
        if(xml.toUpperCase(Locale.ROOT).contains("<!DOCTYPE"))throw new IOException("Unexpected XML declaration");
        DocumentBuilderFactory f=DocumentBuilderFactory.newInstance();f.setNamespaceAware(true);f.setExpandEntityReferences(false);
        try{f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);}catch(javax.xml.parsers.ParserConfigurationException ignored){}
        javax.xml.parsers.DocumentBuilder builder=f.newDocumentBuilder();
        builder.setEntityResolver((publicId,systemId)->{throw new org.xml.sax.SAXException("External XML entities are disabled");});
        Document doc=builder.parse(new ByteArrayInputStream(raw));
        NodeList list=doc.getElementsByTagNameNS("*","service");
        for(int n=0;n<list.getLength();n++){
            Element e=(Element)list.item(n);if(!AV.equals(value(e,"serviceType").trim()))continue;
            String controlPath=value(e,"controlURL").trim();if(controlPath.isEmpty())continue;
            URL control=new URL(url,controlPath);
            if(!control.getHost().equals(url.getHost())||!control.getProtocol().equals("http"))continue;
            String name=value(doc.getDocumentElement(),"friendlyName").trim();
            return new JSONObject().put("name",name.isEmpty()?"DLNA Renderer":name).put("host",url.getHost()).put("control",control.toString());
        }
        return null;
    }
    private static String value(Element e,String name){NodeList list=e.getElementsByTagNameNS("*",name);return list.getLength()==0?"":list.item(0).getTextContent();}
    static String esc(String s){return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;");}
    // Sender-paced, non-seekable, transcoded live streaming resource.
    static final String LIVE_FEATURES="DLNA.ORG_OP=00;DLNA.ORG_CI=1;DLNA.ORG_FLAGS=81100000000000000000000000000000";
    static void play(String control,String media,boolean direct,boolean liveHint)throws Exception{
        try{stop(control);}catch(Exception ignored){}
        String meta="<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"1\" parentID=\"0\" restricted=\"1\"><dc:title>Casty</dc:title><upnp:class>object.item.videoItem</upnp:class><res protocolInfo=\"http-get:*:"+(direct?"video/mp2t":"application/vnd.apple.mpegurl")+":"+(liveHint?LIVE_FEATURES:"*")+"\">"+esc(media)+"</res></item></DIDL-Lite>";
        soap(control,"SetAVTransportURI","<InstanceID>0</InstanceID><CurrentURI>"+esc(media)+"</CurrentURI><CurrentURIMetaData>"+esc(meta)+"</CurrentURIMetaData>");
        soap(control,"Play","<InstanceID>0</InstanceID><Speed>1</Speed>");
    }
    static void stop(String control)throws Exception{soap(control,"Stop","<InstanceID>0</InstanceID>");}
    static void soap(String control,String action,String args)throws Exception{soapResponse(control,action,args,5000);}
    private static String soapResponse(String control,String action,String args,int timeout)throws Exception{
        byte[] payload=("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:"+action+" xmlns:u=\""+AV+"\">"+args+"</u:"+action+"></s:Body></s:Envelope>").getBytes(StandardCharsets.UTF_8);
        return new String(request(new URL(control),action,payload,timeout),StandardCharsets.UTF_8);
    }
}
