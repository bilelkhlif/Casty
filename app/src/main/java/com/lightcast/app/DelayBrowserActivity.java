package com.lightcast.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.webkit.*;
import android.widget.*;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;

/** Isolated web browser. No native JavaScript bridge is exposed to remote pages. */
public final class DelayBrowserActivity extends Activity {
    private final Handler handler=new Handler(Looper.getMainLooper());
    private WebView web;
    private FrameLayout root,fullscreen;
    private LinearLayout layout;
    private EditText address;
    private TextView status;
    private Button delayButton;
    private WebChromeClient.CustomViewCallback fullCallback;
    private int delayMs=1340;
    private String script="";
    private boolean alive=true,loaded=false;
    private final Runnable poll=new Runnable(){public void run(){
        if(!alive)return;
        if(loaded&&web!=null&&delayMs>0)web.evaluateJavascript(
            "typeof window.__castyAudioStatus==='function'?window.__castyAudioStatus():'Audio delay unavailable on this page'",
            value->{if(!alive)return;try{status.setText(new JSONArray("["+value+"]").optString(0,"Audio delay unavailable"));}catch(Exception ignored){}});
        handler.postDelayed(this,2500);
    }};
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        delayMs=Math.max(0,Math.min(3000,getPreferences(MODE_PRIVATE).getInt("delayMs",1340)));
        try(InputStream in=getAssets().open("delay-browser.js");ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buffer=new byte[4096];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);
            script=new String(out.toByteArray(),StandardCharsets.UTF_8);
        }catch(Exception e){script="";}
        root=new FrameLayout(this);root.setBackgroundColor(0xff0b101c);
        layout=new LinearLayout(this);layout.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);
        Button back=new Button(this);back.setText("‹");back.setContentDescription("Previous page");back.setOnClickListener(v->{if(web.canGoBack())web.goBack();else finish();});
        address=new EditText(this);address.setSingleLine(true);address.setHint("Website or search");address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);address.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
        address.setOnEditorActionListener((v,id,event)->{if(id==android.view.inputmethod.EditorInfo.IME_ACTION_GO||(event!=null&&event.getKeyCode()==KeyEvent.KEYCODE_ENTER&&event.getAction()==KeyEvent.ACTION_DOWN)){navigate();return true;}return false;});
        Button go=new Button(this);go.setText("Go");go.setOnClickListener(v->navigate());
        top.addView(back);top.addView(address,new LinearLayout.LayoutParams(0,-2,1));top.addView(go);layout.addView(top);
        LinearLayout tools=new LinearLayout(this);
        delayButton=new Button(this);delayButton.setOnClickListener(v->chooseDelay());refreshDelay();
        Button reload=new Button(this);reload.setText("Reload");reload.setOnClickListener(v->web.reload());
        Button exit=new Button(this);exit.setText("Casty");exit.setOnClickListener(v->finish());
        tools.addView(delayButton,new LinearLayout.LayoutParams(0,-2,1));tools.addView(reload);tools.addView(exit);layout.addView(tools);
        status=new TextView(this);status.setTextColor(0xffb9caff);status.setPadding(12,6,12,8);status.setText("Open a site, then tap Play. Compatible HTML5 media only.");layout.addView(status);
        web=new WebView(this);WebSettings settings=web.getSettings();
        settings.setJavaScriptEnabled(true);settings.setDomStorageEnabled(true);settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setSafeBrowsingEnabled(true);settings.setSupportMultipleWindows(false);settings.setJavaScriptCanOpenWindowsAutomatically(false);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){return !isWeb(request.getUrl());}
            @Override public void onPageStarted(WebView view,String url,android.graphics.Bitmap icon){loaded=false;status.setText("Loading…");}
            @Override public void onPageFinished(WebView view,String url){
                if(!isWeb(Uri.parse(url)))return;loaded=true;address.setText(url);installDelay();
            }
        });
        web.setWebChromeClient(new WebChromeClient(){
            @Override public void onPermissionRequest(PermissionRequest req){req.deny();}
            @Override public void onShowCustomView(View view,CustomViewCallback callback){
                if(fullscreen!=null){callback.onCustomViewHidden();return;}
                fullCallback=callback;fullscreen=new FrameLayout(DelayBrowserActivity.this);fullscreen.setBackgroundColor(Color.BLACK);
                fullscreen.addView(view,new FrameLayout.LayoutParams(-1,-1));root.addView(fullscreen,new FrameLayout.LayoutParams(-1,-1));layout.setVisibility(View.GONE);
                getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            }
            @Override public void onHideCustomView(){leaveFullscreen();}
        });
        layout.addView(web,new LinearLayout.LayoutParams(-1,0,1));root.addView(layout,new FrameLayout.LayoutParams(-1,-1));setContentView(root);
        web.loadDataWithBaseURL(null,"<html><meta name='viewport' content='width=device-width,initial-scale=1'><body style='background:#0b101c;color:#e8efff;font:18px sans-serif;padding:20px'><h2>Casty browser</h2><p>Enter a website or search above. Play a video normally; compatible audio is delayed for your TV.</p><p>Some cross-origin players, embedded frames, DRM and protected video do not support this feature. Set Audio to 0 ms and reload if playback fails.</p></body></html>","text/html","UTF-8",null);
        handler.postDelayed(poll,2500);
    }
    private static boolean isWeb(Uri uri){return uri!=null&&("https".equalsIgnoreCase(uri.getScheme())||"http".equalsIgnoreCase(uri.getScheme()))&&uri.getHost()!=null;}
    private void navigate(){
        String s=address.getText().toString().trim();if(s.isEmpty())return;
        Uri uri=Uri.parse(s);
        if(!isWeb(uri)){
            if(s.matches("(?i)^[a-z0-9.-]+\\.[a-z]{2,}([/:?#].*)?$"))uri=Uri.parse("https://"+s);
            else uri=Uri.parse("https://www.google.com/search?q="+Uri.encode(s));
        }
        if(!isWeb(uri))return;
        InputMethodManager keyboard=(InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);if(keyboard!=null)keyboard.hideSoftInputFromWindow(address.getWindowToken(),0);
        web.loadUrl(uri.toString());
    }
    private void installDelay(){
        if(!loaded)return;
        if(delayMs==0){status.setText("Normal audio · no delay");return;}
        if(script.isEmpty()){status.setText("Audio delay script unavailable");return;}
        status.setText("Tap Play on the page to activate delayed audio");
        web.evaluateJavascript("window.__castyRequestedDelay="+delayMs+";\n"+script,null);
    }
    private void refreshDelay(){delayButton.setText("Audio +"+delayMs+" ms");}
    private void chooseDelay(){
        LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);content.setPadding(24,12,24,12);
        TextView label=new TextView(this);label.setText("Audio delay: "+delayMs+" ms");content.addView(label);
        SeekBar seek=new SeekBar(this);seek.setMax(300);seek.setProgress(delayMs/10);content.addView(seek);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int p,boolean user){label.setText("Audio delay: "+p*10+" ms");}
            public void onStartTrackingTouch(SeekBar s){}
            public void onStopTrackingTouch(SeekBar s){}
        });
        new AlertDialog.Builder(this).setTitle("Sync sound with TV").setView(content).setMessage("Adjust 0–3,000 ms. Bluetooth adds its own delay; tune by ear. Zero restores normal audio after reload.")
            .setNegativeButton("Cancel",null).setNeutralButton("Reset 1340",(d,w)->applyDelay(1340)).setPositiveButton("Apply",(d,w)->applyDelay(seek.getProgress()*10)).show();
    }
    private void applyDelay(int next){
        int old=delayMs;delayMs=next;getPreferences(MODE_PRIVATE).edit().putInt("delayMs",next).apply();refreshDelay();
        if(!loaded)return;
        if(next==0){if(old>0)web.reload();else status.setText("Normal audio · no delay");}
        else if(old==0)installDelay();
        else web.evaluateJavascript("window.__castyRequestedDelay="+next+";if(typeof window.__castySetAudioDelay==='function')window.__castySetAudioDelay("+next+");",null);
    }
    private void leaveFullscreen(){
        if(fullscreen==null)return;fullscreen.removeAllViews();root.removeView(fullscreen);fullscreen=null;layout.setVisibility(View.VISIBLE);
        getWindow().getDecorView().setSystemUiVisibility(0);
        WebChromeClient.CustomViewCallback callback=fullCallback;fullCallback=null;if(callback!=null)callback.onCustomViewHidden();
    }
    @Override public void onBackPressed(){if(fullscreen!=null)leaveFullscreen();else if(web.canGoBack())web.goBack();else finish();}
    @Override protected void onPause(){super.onPause();if(web!=null)web.onPause();}
    @Override protected void onResume(){super.onResume();if(web!=null)web.onResume();}
    @Override protected void onDestroy(){alive=false;handler.removeCallbacksAndMessages(null);leaveFullscreen();if(web!=null){web.stopLoading();web.loadUrl("about:blank");web.destroy();web=null;}super.onDestroy();}
}
