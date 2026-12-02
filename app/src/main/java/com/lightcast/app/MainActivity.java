package com.lightcast.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceRequest;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final int AUDIO=10, CAPTURE=11;
    private volatile JSONArray devices=new JSONArray();
    private volatile boolean scanning,capturePending;
    private volatile long startingUntil;
    private String pendingControl;
    private int pendingQuality,pendingFps,pendingMbps,pendingLead;
    private boolean pendingAdaptive;
    private boolean pendingAudio,pendingFill;
    private String pendingMode;
    private MediaProjectionManager manager;

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        manager=(MediaProjectionManager)getSystemService(MEDIA_PROJECTION_SERVICE);
        WebView web=new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest r){return true;}
        });
        web.addJavascriptInterface(new Bridge(),"Casty");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
    }
    private void askCapture(){try{startActivityForResult(manager.createScreenCaptureIntent(),CAPTURE);}catch(Exception e){capturePending=false;CastService.status="Cannot request screen capture: "+e.getMessage();}}
    @Override public void onRequestPermissionsResult(int req,String[] p,int[] results){
        super.onRequestPermissionsResult(req,p,results);
        if(req==AUDIO){if(results.length>0&&results[0]==PackageManager.PERMISSION_GRANTED)askCapture();else {capturePending=false;CastService.status="Audio permission denied. Disable audio or grant permission.";}}
    }
    @Override protected void onActivityResult(int req,int result,Intent data){
        super.onActivityResult(req,result,data);
        if(req!=CAPTURE)return;
        capturePending=false;
        if(result!=RESULT_OK||data==null){CastService.status="Screen capture cancelled.";return;}
        Intent i=new Intent(this,CastService.class);
        i.putExtra("result",result).putExtra("data",data).putExtra("control",pendingControl).putExtra("quality",pendingQuality).putExtra("audio",pendingAudio).putExtra("mode",pendingMode).putExtra("fill",pendingFill).putExtra("fps",pendingFps).putExtra("mbps",pendingMbps).putExtra("adaptive",pendingAdaptive).putExtra("receiverLead",pendingLead);
        try{startingUntil=android.os.SystemClock.elapsedRealtime()+5000;startForegroundService(i);}catch(Exception e){startingUntil=0;CastService.status="Cannot start capture: "+e.getMessage();}
    }
    // Main may have the retained browser beneath it; Back should leave Casty, not reopen it.
    @Override public void onBackPressed(){moveTaskToBack(true);}
    final class Bridge {
        @JavascriptInterface public String state(){
            try{if(CastService.running)startingUntil=0;return new JSONObject().put("connecting",capturePending||android.os.SystemClock.elapsedRealtime()<startingUntil).put("devices",devices).put("scanning",scanning).put("running",CastService.running).put("internalAudioSupported",android.os.Build.VERSION.SDK_INT>=29).put("encoderMs",CastService.encoderMs).put("senderMs",CastService.senderMs).put("queueMs",CastService.queueMs).put("status",CastService.status).toString();}
            catch(Exception e){return "{}";}
        }
        @JavascriptInterface public void discover(){
            if(scanning||CastService.running||capturePending||android.os.SystemClock.elapsedRealtime()<startingUntil)return;
            scanning=true;devices=new JSONArray();CastService.status="Searching local network...";
            new Thread(()->{try{devices=Dlna.discover(MainActivity.this);CastService.status=devices.length()==0?"No renderer found. Open DLNA DMR and check Wi-Fi.":"Receiver discovered.";}
            catch(Exception e){CastService.status="Discovery failed: "+e.getMessage();}finally{scanning=false;}},"ssdp").start();
        }
        @JavascriptInterface public void manual(String address){
            if(scanning||CastService.running)return;
            scanning=true;devices=new JSONArray();CastService.status="Searching receiver at "+address+"...";
            new Thread(()->{try{devices=Dlna.manual(MainActivity.this,address);CastService.status=devices.length()==0?"No renderer at this address. Check IP and DLNA DMR mode; try IP:port.":"Receiver discovered.";}
            catch(Exception e){CastService.status="Manual discovery failed: "+e.getMessage();}finally{scanning=false;}},"manual-discovery").start();
        }
        @JavascriptInterface public void start(String control,int quality,boolean audio,String mode,boolean fill,int fps,int mbps,boolean adaptive,int receiverLead){
            boolean found=false;JSONArray snapshot=devices;
            for(int n=0;n<snapshot.length();n++){JSONObject d=snapshot.optJSONObject(n);if(d!=null&&control.equals(d.optString("control")))found=true;}
            if(!found||CastService.running||capturePending)return;
            runOnUiThread(()->{if(capturePending||CastService.running||android.os.SystemClock.elapsedRealtime()<startingUntil)return;capturePending=true;CastService.status="Waiting for screen-sharing permission...";pendingControl=control;pendingQuality=quality==480||quality==720?quality:1080;pendingFps=(fps==20||fps==25||fps==30||fps==50||fps==60)?fps:30;pendingMbps=Math.max(0,Math.min(8,mbps));pendingAdaptive=adaptive;pendingLead=receiverLead==0?0:60;pendingAudio=audio&&android.os.Build.VERSION.SDK_INT>=29;pendingMode=mode;pendingFill=fill;
                if(pendingAudio&&checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},AUDIO);else askCapture();});
        }
        @JavascriptInterface public void openBrowser(){runOnUiThread(()->startActivity(new Intent(MainActivity.this,DelayBrowserActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)));}
        @JavascriptInterface public void syncPlayer(){runOnUiThread(()->{if(CastService.running)startActivity(new Intent(MainActivity.this,SyncPlayerActivity.class));else CastService.status="Start mirroring before opening the sync player.";});}
        @JavascriptInterface public void stop(){runOnUiThread(()->{startingUntil=0;stopService(new Intent(MainActivity.this,CastService.class));});}
    }
}
