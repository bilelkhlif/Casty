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
    static JSONArray discover(Context context)throws Exception{
        WifiManager wifi=(WifiManager)context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock lock=wifi==null?null:wifi.createMulticastLock("lightcast");
        if(lock!=null)lock.acquire();
        Set<String> locations=new LinkedHashSet<>();
        try(DatagramSocket sock=new DatagramSocket()){
            byte[] query=("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
            sock.send(new DatagramPacket(query,query.length,InetAddress.getByName("239.255.255.250"),1900));
            long end=System.currentTimeMillis()+3500;
            while(System.currentTimeMillis()<end){
                sock.setSoTimeout((int)Math.max(1,end-System.currentTimeMillis()));
                byte[] buf=new byte[8192];DatagramPacket p=new DatagramPacket(buf,buf.length);
                try{sock.receive(p);}catch(SocketTimeoutException e){break;}
                String s=new String(p.getData(),0,p.getLength(),StandardCharsets.US_ASCII);
                for(String line:s.split("\\r?\\n"))if(line.toLowerCase(Locale.ROOT).startsWith("location:")){
                    String location=line.substring(9).trim();
                    try{URL u=new URL(location);if(u.getProtocol().equals("http")&&u.getHost().equals(p.getAddress().getHostAddress()))locations.add(location);}catch(Exception ignored){}
                }
            }
        }finally{if(lock!=null)lock.release();}
        JSONArray result=new JSONArray();
        for(String loc:locations)try{
            URL url=new URL(loc);HttpURLConnection c=(HttpURLConnection)url.openConnection();
            c.setConnectTimeout(2500);c.setReadTimeout(2500);c.setInstanceFollowRedirects(false);
            DocumentBuilderFactory f=DocumentBuilderFactory.newInstance();f.setNamespaceAware(true);f.setExpandEntityReferences(false);f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            Document doc;try(InputStream in=c.getInputStream()){doc=f.newDocumentBuilder().parse(in);}finally{c.disconnect();}
            NodeList list=doc.getElementsByTagNameNS("*","service");
            for(int n=0;n<list.getLength();n++){Element e=(Element)list.item(n);if(!AV.equals(value(e,"serviceType")))continue;
                URL control=new URL(url,value(e,"controlURL"));
                if(!control.getHost().equals(url.getHost())||!control.getProtocol().equals("http"))continue;
                result.put(new JSONObject().put("name",value(doc.getDocumentElement(),"friendlyName")).put("host",url.getHost()).put("control",control.toString()));break;
            }
        }catch(Exception ignored){}
        return result;
    }
    private static String value(Element e,String name){NodeList list=e.getElementsByTagNameNS("*",name);return list.getLength()==0?"":list.item(0).getTextContent();}
    static String esc(String s){return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;");}
    static void play(String control,String media)throws Exception{
        try{stop(control);}catch(Exception ignored){}
        String meta="<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"1\" parentID=\"0\" restricted=\"1\"><dc:title>Casty</dc:title><upnp:class>object.item.videoItem</upnp:class><res protocolInfo=\"http-get:*:application/vnd.apple.mpegurl:*\">"+esc(media)+"</res></item></DIDL-Lite>";
        soap(control,"SetAVTransportURI","<InstanceID>0</InstanceID><CurrentURI>"+esc(media)+"</CurrentURI><CurrentURIMetaData>"+esc(meta)+"</CurrentURIMetaData>");
        soap(control,"Play","<InstanceID>0</InstanceID><Speed>1</Speed>");
    }
    static void stop(String control)throws Exception{soap(control,"Stop","<InstanceID>0</InstanceID>");}
    static void soap(String control,String action,String args)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(control).openConnection();c.setConnectTimeout(5000);c.setReadTimeout(5000);c.setInstanceFollowRedirects(false);
        c.setRequestMethod("POST");c.setDoOutput(true);c.setRequestProperty("Content-Type","text/xml; charset=utf-8");c.setRequestProperty("SOAPAction","\""+AV+"#"+action+"\"");
        byte[] payload=("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:"+action+" xmlns:u=\""+AV+"\">"+args+"</u:"+action+"></s:Body></s:Envelope>").getBytes(StandardCharsets.UTF_8);
        try{try(OutputStream out=c.getOutputStream()){out.write(payload);}int code=c.getResponseCode();if(code!=200)throw new IOException(action+" HTTP "+code);}finally{c.disconnect();}
    }
}
