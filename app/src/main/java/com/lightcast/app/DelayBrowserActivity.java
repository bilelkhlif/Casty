package com.lightcast.app;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import java.util.Locale;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.io.ByteArrayInputStream;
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
import org.json.JSONObject;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Isolated web browser. No native JavaScript bridge is exposed to remote pages. */
public class DelayBrowserActivity extends Activity {
    private final Handler handler=new Handler(Looper.getMainLooper());
    private WebView web;
    private FrameLayout pages;
    private TextView tabButton;
    private final ArrayList<Tab> tabs=new ArrayList<>();
    private Tab selected;
    private static final int MAX_TABS=8;
    private static final String SESSION_KEY="normalTabsV1";
    // CookieManager.flush may perform disk I/O; coalesce requests off the UI thread.
    private static final ExecutorService COOKIE_IO=Executors.newSingleThreadExecutor();
    private static final AtomicBoolean cookieFlushRunning=new AtomicBoolean(),cookieFlushPending=new AtomicBoolean();
    private boolean restoring,foreground;
    private String lastSnapshot="";
    private long lastCookieFlush;
    private final Runnable saveLater=()->saveSession();
    protected boolean privateMode(){return false;}
    private static final class Tab {
        WebView view; boolean loaded; volatile String host=""; final AtomicInteger blocked=new AtomicInteger();
        String url="",title="",deferredUrl="";
    }
    private FrameLayout root,fullscreen;
    private LinearLayout layout,top,tools;
    private View progress;
    private TextView shield,backButton,forwardButton;
    private boolean immersive=false;
    private long inputTap;
    private float touchX,touchY;
    private static final String EDITABLE_TEST="(function(){var e=document.activeElement;while(e&&e.shadowRoot&&e.shadowRoot.activeElement)e=e.shadowRoot.activeElement;if(!e||e.disabled||e.readOnly||e.inputMode==='none')return false;if(e.isContentEditable||e.tagName==='TEXTAREA')return true;return e.tagName==='INPUT'&&/^(text|search|url|tel|email|password|number)$/.test(e.type);})()";
    private volatile boolean blockAds=true;

    private final ArrayList<String> bookmarks=new ArrayList<>();
    private static final int BG=0xff101521,PANEL=0xff1b2536,FG=0xffeef4ff,ACCENT=0xffa5c9ff,MUTED=0xffaebdd2;
    private static final String[] AD_HOSTS={"doubleclick.net","googlesyndication.com","googleadservices.com","adservice.google.com","adnxs.com","adsrvr.org","adform.net","rubiconproject.com","pubmatic.com","openx.net","criteo.com","criteo.net","taboola.com","outbrain.com","adsafeprotected.com","amazon-adsystem.com","scorecardresearch.com","adtechus.com","advertising.com"};
    private EditText address;
    private TextView status;
    private TextView delayButton;
    private WebChromeClient.CustomViewCallback fullCallback;
    private int delayMs=1340;
    private String script="";
    private boolean alive=true;
    private final Runnable poll=new Runnable(){public void run(){
        if(!alive)return;
        if(foreground){refreshChrome();saveSession();if(!privateMode()&&android.os.SystemClock.elapsedRealtime()-lastCookieFlush>=15000)flushCookies();}
        final Tab current=selected;
        if(foreground&&current!=null&&current.loaded&&web!=null&&delayMs>0)web.evaluateJavascript(
            "typeof window.__castyAudioStatus==='function'?window.__castyAudioStatus():'Audio delay unavailable on this page'",
            value->{if(!alive||selected!=current)return;try{status.setText(new JSONArray("["+value+"]").optString(0,"Audio delay unavailable"));}catch(Exception ignored){}});
        handler.postDelayed(this,2500);
    }};
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        delayMs=Math.max(0,Math.min(3000,getPreferences(MODE_PRIVATE).getInt("delayMs",1340)));
        blockAds=getPreferences(MODE_PRIVATE).getBoolean("blockAds",true);
        CookieManager.getInstance().setAcceptCookie(true);
        if(!privateMode())try{JSONArray savedMarks=new JSONArray(getPreferences(MODE_PRIVATE).getString("bookmarks","[]"));for(int i=0;i<savedMarks.length();i++){String url=savedMarks.optString(i);if(isWeb(Uri.parse(url)))bookmarks.add(url);}}catch(Exception ignored){}
        getWindow().setStatusBarColor(privateMode()?0xff29213c:BG);getWindow().setNavigationBarColor(BG);
        try(InputStream in=getAssets().open("delay-browser.js");ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buffer=new byte[4096];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);
            script=new String(out.toByteArray(),StandardCharsets.UTF_8);
        }catch(Exception e){script="";}
        root=new FrameLayout(this);root.setBackgroundColor(BG);
        layout=new LinearLayout(this);layout.setOrientation(LinearLayout.VERTICAL);layout.setBackgroundColor(BG);
        layout.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);top.setPadding(dp(8),dp(6),dp(8),dp(6));
        shield=action("◈","Ad blocker",v->toggleAds());shield.setTextColor(ACCENT);
        address=new EditText(this);address.setSingleLine(true);address.setHint("Search or enter URL");address.setTextSize(15);address.setTextColor(FG);address.setHintTextColor(MUTED);
        address.setBackground(pill(PANEL,22));address.setPadding(dp(14),0,dp(12),0);address.setSelectAllOnFocus(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);address.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
        address.setOnEditorActionListener((v,id,event)->{if(id==android.view.inputmethod.EditorInfo.IME_ACTION_GO||(event!=null&&event.getKeyCode()==KeyEvent.KEYCODE_ENTER&&event.getAction()==KeyEvent.ACTION_DOWN)){navigate();return true;}return false;});
        TextView go=action("→","Go to address",v->navigate());
        top.addView(shield,new LinearLayout.LayoutParams(dp(44),dp(48)));
        top.addView(address,new LinearLayout.LayoutParams(0,dp(46),1));top.addView(go,new LinearLayout.LayoutParams(dp(44),dp(48)));layout.addView(top);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        ((ProgressBar)progress).setMax(100);((ProgressBar)progress).setProgressTintList(android.content.res.ColorStateList.valueOf(ACCENT));progress.setVisibility(View.GONE);layout.addView(progress,new LinearLayout.LayoutParams(-1,dp(2)));
        status=new TextView(this);status.setTextColor(MUTED);status.setTextSize(11);status.setPadding(dp(14),dp(3),dp(14),dp(4));status.setSingleLine(true);status.setEllipsize(TextUtils.TruncateAt.END);status.setText("Audio sync ready · tap to adjust");status.setOnClickListener(v->chooseDelay());
        layout.addView(status);
        tools=new LinearLayout(this);tools.setGravity(Gravity.CENTER_VERTICAL);tools.setPadding(dp(4),dp(4),dp(4),dp(4));tools.setBackgroundColor(BG);
        backButton=action("‹","Back",v->{if(web.canGoBack())web.goBack();});
        forwardButton=action("›","Forward",v->{if(web.canGoForward())web.goForward();});
        TextView home=action("⌂","Home",v->home());
        delayButton=action("","Adjust audio delay",v->chooseDelay());delayButton.setTextSize(13);delayButton.setTypeface(null,Typeface.BOLD);delayButton.setTextColor(ACCENT);delayButton.setBackground(pill(PANEL,20));refreshDelay();
        tabButton=action("1","Switch tabs",v->showTabs());tabButton.setTextSize(15);tabButton.setTypeface(null,Typeface.BOLD);
        TextView menu=action("⋮","Browser menu",v->showMenu(v));
        tools.addView(backButton,new LinearLayout.LayoutParams(dp(44),dp(48)));
        tools.addView(forwardButton,new LinearLayout.LayoutParams(dp(44),dp(48)));
        tools.addView(home,new LinearLayout.LayoutParams(dp(44),dp(48)));
        tools.addView(delayButton,new LinearLayout.LayoutParams(0,dp(44),1));
        tools.addView(tabButton,new LinearLayout.LayoutParams(dp(40),dp(48)));
        tools.addView(menu,new LinearLayout.LayoutParams(dp(40),dp(48)));
        pages=new FrameLayout(this);layout.addView(pages,new LinearLayout.LayoutParams(-1,0,1));layout.addView(tools);root.addView(layout,new FrameLayout.LayoutParams(-1,-1));setContentView(root);
        if(privateMode()||!restoreSession())newTab();handler.postDelayed(poll,2500);
    }
    private WebView createPage(final Tab tab){
        final WebView page=new WebView(this);tab.view=page;
        page.setFocusable(true);page.setFocusableInTouchMode(true);
        if(privateMode())page.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        page.setOnTouchListener((v,event)->{
            if(selected!=tab)return false;
            if(event.getActionMasked()==MotionEvent.ACTION_DOWN){
                inputTap++;touchX=event.getX();touchY=event.getY();
                if(!page.hasFocus())page.requestFocus(View.FOCUS_DOWN);
            }else if(event.getActionMasked()==MotionEvent.ACTION_UP){
                float slop=ViewConfiguration.get(this).getScaledTouchSlop();
                if(Math.abs(event.getX()-touchX)<=slop&&Math.abs(event.getY()-touchY)<=slop){
                    long tap=inputTap;handler.postDelayed(()->ensureEditableKeyboard(tap),160);
                }
            }else if(event.getActionMasked()==MotionEvent.ACTION_CANCEL)inputTap++;
            return false; // Keep all native WebView touch handling.
        });
        WebSettings settings=page.getSettings();
        if(privateMode()){settings.setCacheMode(WebSettings.LOAD_NO_CACHE);settings.setSaveFormData(false);CookieManager.getInstance().setAcceptThirdPartyCookies(page,false);}
        else CookieManager.getInstance().setAcceptThirdPartyCookies(page,true); // Login compatibility in normal mode only.
        settings.setJavaScriptEnabled(true);settings.setDomStorageEnabled(true);settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setSafeBrowsingEnabled(true);settings.setSupportMultipleWindows(false);settings.setJavaScriptCanOpenWindowsAutomatically(false);
        page.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){return !isWeb(request.getUrl());}
            @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest req){
                if(blockAds&&!req.isForMainFrame()&&isAdHost(req.getUrl().getHost(),tab.host)){tab.blocked.incrementAndGet();return new WebResourceResponse("text/plain","UTF-8",new ByteArrayInputStream(new byte[0]));}
                return null;
            }
            @Override public void onPageStarted(WebView view,String url,android.graphics.Bitmap icon){tab.loaded=false;rememberUrl(tab,url);String host=Uri.parse(url).getHost();tab.host=host==null?"":host;tab.blocked.set(0);if(selected==tab){inputTap++;status.setText("Loading…");refreshChrome();}}
            @Override public void doUpdateVisitedHistory(WebView view,String url,boolean reload){if(alive&&tabs.contains(tab))rememberUrl(tab,url);}
            @Override public void onPageFinished(WebView view,String url){
                if(!alive||!tabs.contains(tab))return;
                if(!isWeb(Uri.parse(url))){if(selected==tab)refreshChrome();return;}
                tab.loaded=true;rememberUrl(tab,view.getUrl());tab.title=view.getTitle()==null?"":view.getTitle();scheduleSave();flushCookies();installDelay(tab);if(selected==tab){if(!address.hasFocus())address.setText(url);refreshChrome();}else pausePage(tab);
            }
        });
        page.setWebChromeClient(new WebChromeClient(){
            @Override public void onReceivedTitle(WebView v,String title){if(!alive||!tabs.contains(tab))return;tab.title=title==null?"":title;scheduleSave();}
            @Override public void onProgressChanged(WebView v,int value){if(selected!=tab)return;((ProgressBar)progress).setProgress(value);progress.setVisibility(value<100?View.VISIBLE:View.GONE);refreshChrome();}
            @Override public void onPermissionRequest(PermissionRequest req){req.deny();}
            @Override public void onShowCustomView(View view,CustomViewCallback callback){
                if(selected!=tab||fullscreen!=null){callback.onCustomViewHidden();return;}
                fullCallback=callback;fullscreen=new FrameLayout(DelayBrowserActivity.this);fullscreen.setBackgroundColor(Color.BLACK);
                fullscreen.addView(view,new FrameLayout.LayoutParams(-1,-1));root.addView(fullscreen,new FrameLayout.LayoutParams(-1,-1));layout.setVisibility(View.GONE);
                getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            }
            @Override public void onHideCustomView(){if(selected==tab)leaveFullscreen();}
        });
        return page;
    }
    private void rememberUrl(Tab tab,String url){
        if(!alive||!tabs.contains(tab)||!tab.deferredUrl.isEmpty())return;
        if(url==null)return;
        if(isWeb(Uri.parse(url)))tab.url=url;
        else if(url.startsWith("data:")||url.equals("about:blank"))tab.url="";
        scheduleSave();
    }
    private void scheduleSave(){
        if(privateMode()||restoring||!alive)return;
        handler.removeCallbacks(saveLater);handler.postDelayed(saveLater,250);
    }
    private void saveSession(){
        if(privateMode()||restoring||!alive||tabs.isEmpty())return;
        try{
            JSONArray list=new JSONArray();
            for(Tab tab:tabs)list.put(new JSONObject().put("url",tab.url).put("title",tab.title));
            String snapshot=new JSONObject().put("tabs",list).put("selected",Math.max(0,tabs.indexOf(selected))).toString();
            if(!snapshot.equals(lastSnapshot)){
                getPreferences(MODE_PRIVATE).edit().putString(SESSION_KEY,snapshot).apply();
                lastSnapshot=snapshot;
            }
        }catch(org.json.JSONException ignored){}
    }
    private boolean restoreSession(){
        if(privateMode())return false;
        String saved=getPreferences(MODE_PRIVATE).getString(SESSION_KEY,"");
        if(saved.isEmpty())return false;
        restoring=true;
        try{
            JSONObject session=new JSONObject(saved);
            JSONArray list=session.getJSONArray("tabs");
            for(int i=0;i<Math.min(MAX_TABS,list.length());i++){
                JSONObject item=list.optJSONObject(i);if(item==null)continue;
                Tab tab=new Tab();String url=item.optString("url","");
                if(isWeb(Uri.parse(url)))tab.url=tab.deferredUrl=url;
                tab.title=item.optString("title","");
                tabs.add(tab);createPage(tab);pages.addView(tab.view,new FrameLayout.LayoutParams(-1,-1));tab.view.setVisibility(View.GONE);tab.view.onPause();
            }
            if(tabs.isEmpty())return false;
            selectTab(tabs.get(Math.max(0,Math.min(tabs.size()-1,session.optInt("selected",0)))));
            return true;
        }catch(Exception e){
            for(Tab tab:tabs){if(tab.view!=null){pages.removeView(tab.view);tab.view.destroy();}}
            tabs.clear();selected=null;web=null;return false;
        }finally{restoring=false;}
    }
    private void flushCookies(){
        if(privateMode())return;
        lastCookieFlush=android.os.SystemClock.elapsedRealtime();
        cookieFlushPending.set(true);
        if(!cookieFlushRunning.compareAndSet(false,true))return;
        COOKIE_IO.execute(()->{
            do{
                cookieFlushPending.set(false);
                try{CookieManager.getInstance().flush();}catch(Exception ignored){}
            }while(cookieFlushPending.get());
            cookieFlushRunning.set(false);
            // Avoid losing a request arriving just as the worker exits.
            if(cookieFlushPending.get())handler.post(()->flushCookies());
        });
    }
    private void returnToCasty(){
        if(privateMode()){finish();return;}
        if(fullscreen!=null)leaveFullscreen();
        if(immersive)exitImmersive();
        saveSession();flushCookies();
        Intent intent=new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        startActivity(intent);
    }
    private void newTab(){
        if(tabs.size()>=MAX_TABS){Toast.makeText(this,"Close a tab first (8-tab limit)",Toast.LENGTH_SHORT).show();return;}
        Tab tab=new Tab();tabs.add(tab);createPage(tab);pages.addView(tab.view,new FrameLayout.LayoutParams(-1,-1));tab.view.setVisibility(View.GONE);
        selectTab(tab);saveSession();
    }
    private void pausePage(Tab tab){
        if(tab==null||tab.view==null)return;
        tab.view.evaluateJavascript("document.querySelectorAll('video,audio').forEach(function(m){m.pause();})",null);
        tab.view.onPause();
    }
    private void selectTab(Tab tab){
        if(selected==tab)return;
        if(fullscreen!=null)leaveFullscreen();
        if(immersive)exitImmersive();
        inputTap++;
        InputMethodManager ime=(InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
        if(ime!=null)ime.hideSoftInputFromWindow(address.getWindowToken(),0);
        if(selected!=null){pausePage(selected);selected.view.setVisibility(View.GONE);}
        selected=tab;web=tab.view;web.setVisibility(View.VISIBLE);web.onResume();web.requestFocus();
        address.setText(tab.url);
        status.setText(privateMode()?"Private browsing · audio sync ready":"Audio sync ready · tap to adjust");
        ((ProgressBar)progress).setProgress(web.getProgress());progress.setVisibility(web.getProgress()<100?View.VISIBLE:View.GONE);
        refreshChrome();
        if(!tab.deferredUrl.isEmpty()){
            String pending=tab.deferredUrl;tab.deferredUrl="";web.loadUrl(pending);
        }else if(web.getUrl()==null&&tab.url.isEmpty())home();
        saveSession();
    }
    private void closeTab(Tab tab){
        if(!tabs.contains(tab))return;
        if(fullscreen!=null&&selected==tab)leaveFullscreen();
        int index=tabs.indexOf(tab);boolean wasSelected=selected==tab;
        if(wasSelected){selected=null;web=null;inputTap++;}
        tabs.remove(tab);pages.removeView(tab.view);tab.view.stopLoading();tab.view.destroy();tab.view=null;
        if(tabs.isEmpty()){if(privateMode())finish();else newTab();}
        else if(wasSelected)selectTab(tabs.get(Math.min(index,tabs.size()-1)));
        else refreshChrome();
        saveSession();
    }
    private String tabTitle(Tab tab){
        String title=tab.title;if(title==null||title.trim().isEmpty())title=tab.url;
        if(title==null||title.trim().isEmpty())title=tab.view.getTitle();
        return title==null||title.trim().isEmpty()||title.startsWith("data:")||title.equals("about:blank")?"New tab":title;
    }
    private void showTabs(){
        ScrollView scroll=new ScrollView(this);LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);list.setPadding(dp(12),dp(8),dp(12),dp(8));scroll.addView(list);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(privateMode()?"Private tabs":"Tabs").setView(scroll)
            .setPositiveButton("+ New tab",(d,w)->newTab())
            .setNeutralButton(privateMode()?"Close private session":"Private browsing",(d,w)->{if(privateMode())finish();else openPrivate();})
            .setNegativeButton("Cancel",null).create();
        for(Tab tab:new ArrayList<>(tabs)){
            LinearLayout row=new LinearLayout(this);row.setGravity(Gravity.CENTER_VERTICAL);
            TextView title=new TextView(this);title.setText((tab==selected?"●  ":"○  ")+tabTitle(tab));title.setTextSize(15);title.setTextColor(tab==selected?ACCENT:FG);title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);title.setPadding(dp(8),dp(12),dp(8),dp(12));title.setOnClickListener(v->{dialog.dismiss();selectTab(tab);});
            TextView close=action("×","Close tab",v->{dialog.dismiss();closeTab(tab);if(alive&&!isFinishing())showTabs();});
            row.addView(title,new LinearLayout.LayoutParams(0,-2,1));row.addView(close,new LinearLayout.LayoutParams(dp(44),dp(48)));list.addView(row);
        }
        dialog.show();
    }
    private void openPrivate(){
        if(privateMode())return;
        pausePage(selected);startActivity(new Intent(this,PrivateBrowserActivity.class));
    }
    private void ensureEditableKeyboard(long tap){
        if(!alive||tap!=inputTap||web==null||!web.hasFocus()||!web.hasWindowFocus()||fullscreen!=null||address.hasFocus())return;
        // Ask the page only whether its focused element is editable, never read typed content.
        web.evaluateJavascript(EDITABLE_TEST,result->{
            if(!alive||tap!=inputTap||web==null||!web.hasFocus()||!web.hasWindowFocus()||fullscreen!=null||address.hasFocus())return;
            if(!"true".equals(result))return;
            // Immersive fullscreen can prevent adjustResize on older Android versions.
            if(immersive)exitImmersive();
            InputMethodManager ime=(InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
            if(ime!=null)ime.showSoftInput(web,InputMethodManager.SHOW_IMPLICIT);
        });
    }
    private int dp(float value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private GradientDrawable pill(int color,int radius){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));return d;}
    private TextView action(String text,String description,View.OnClickListener click){
        TextView v=new TextView(this);v.setText(text);v.setContentDescription(description);v.setTextColor(FG);v.setTextSize(24);v.setGravity(Gravity.CENTER);v.setMinHeight(dp(44));v.setFocusable(true);v.setFocusableInTouchMode(false);v.setClickable(true);v.setOnClickListener(click);return v;
    }
    private void refreshChrome(){
        if(web==null)return;
        tabButton.setText((privateMode()?"◉ ":"")+tabs.size());tabButton.setContentDescription(tabs.size()+(privateMode()?" private tabs":" tabs"));
        backButton.setEnabled(web.canGoBack());backButton.setAlpha(web.canGoBack()?1f:0.35f);
        forwardButton.setEnabled(web.canGoForward());forwardButton.setAlpha(web.canGoForward()?1f:0.35f);
        shield.setTextColor(blockAds?ACCENT:MUTED);shield.setContentDescription(blockAds?"Ad blocking enabled, tap to disable":"Ad blocking disabled, tap to enable");
    }
    private static boolean hostMatches(String host,String domain){return host.equals(domain)||host.endsWith("."+domain);}
    static boolean isAdHost(String host,String firstParty){
        if(host==null)return false;host=host.toLowerCase(Locale.ROOT);if(host.endsWith("."))host=host.substring(0,host.length()-1);
        for(String domain:AD_HOSTS)if(hostMatches(host,domain)&&!hostMatches(firstParty==null?"":firstParty.toLowerCase(Locale.ROOT),domain))return true;
        return false;
    }
    private void toggleAds(){
        blockAds=!blockAds;getPreferences(MODE_PRIVATE).edit().putBoolean("blockAds",blockAds).apply();refreshChrome();
        Toast.makeText(this,blockAds?"Basic ad blocking on":"Ad blocking off",Toast.LENGTH_SHORT).show();if(selected!=null&&selected.loaded)web.reload();
    }
    private void home(){
        selected.loaded=false;selected.url="";selected.title="";selected.deferredUrl="";saveSession();inputTap++;address.setText("");web.requestFocus();status.setText("Audio sync ready · tap to adjust");
        web.loadDataWithBaseURL(null,"<html><meta name='viewport' content='width=device-width,initial-scale=1'><style>body{margin:0;background:#101521;color:#eef4ff;font:16px system-ui,sans-serif}main{max-width:420px;margin:auto;padding:54px 24px;text-align:center}h1{font-size:34px;margin:12px 0}p{color:#aebdd2;line-height:1.55}small{color:#a5c9ff}a{display:inline-block;color:#eef4ff;background:#1b2536;border-radius:16px;text-decoration:none;padding:16px 20px;margin:6px}</style><main><small>"+(privateMode()?"CASTY PRIVATE":"CASTY BROWSER")+"</small><h1>"+(privateMode()?"Private browsing":"Watch. Cast. Sync.")+"</h1><p>Search above or open a website. Your audio delay stays ready while you watch.</p><a href='https://www.google.com/'>Google</a><a href='https://duckduckgo.com/'>DuckDuckGo</a><p><small>Audio delay and ad blocking are controlled from the toolbar.</small></p></main></html>","text/html","UTF-8",null);
    }
    private void showMenu(View anchor){
        PopupMenu menu=new PopupMenu(this,anchor);
        menu.getMenu().add(0,1,0,"Reload");
        if(!privateMode()){menu.getMenu().add(0,2,1,"Bookmarks");menu.getMenu().add(0,3,2,"Add bookmark");}
        menu.getMenu().add(0,4,3,(blockAds?"Ad blocking on":"Ad blocking off")+" · "+(selected==null?0:selected.blocked.get())+" blocked");
        menu.getMenu().add(0,5,4,"Fullscreen browsing");
        menu.getMenu().add(0,6,5,"Audio delay");
        menu.getMenu().add(0,8,6,"New tab");
        menu.getMenu().add(0,9,7,privateMode()?"Close private session":"New private session");
        menu.getMenu().add(0,7,8,privateMode()?"Return to normal browser":"Return to Casty");
        menu.setOnMenuItemClickListener(item->{switch(item.getItemId()){
            case 1:web.reload();break;
            case 2:showBookmarks();break;
            case 3:saveBookmark();break;
            case 4:toggleAds();break;
            case 5:enterImmersive();break;
            case 6:chooseDelay();break;
            case 7:returnToCasty();break;
            case 8:newTab();break;
            case 9:if(privateMode())finish();else openPrivate();break;
            default:return false;
        }return true;});menu.show();
    }
    private void saveBookmark(){
        String url=web.getUrl();if(url==null||!isWeb(Uri.parse(url)))return;
        if(!bookmarks.contains(url)){bookmarks.add(url);persistBookmarks();}
        Toast.makeText(this,"Bookmark saved",Toast.LENGTH_SHORT).show();
    }
    private void persistBookmarks(){getPreferences(MODE_PRIVATE).edit().putString("bookmarks",new JSONArray(bookmarks).toString()).apply();}
    private void showBookmarks(){
        if(bookmarks.isEmpty()){new AlertDialog.Builder(this).setTitle("Bookmarks").setMessage("Use the menu to save a page.").setPositiveButton("OK",null).show();return;}
        String[] items=bookmarks.toArray(new String[0]);new AlertDialog.Builder(this).setTitle("Bookmarks").setItems(items,(d,i)->{address.setText(items[i]);navigate();}).setNeutralButton("Manage",(d,w)->new AlertDialog.Builder(this).setTitle("Remove bookmark").setItems(items,(dlg,i)->{bookmarks.remove(items[i]);persistBookmarks();}).setNegativeButton("Cancel",null).show()).setNegativeButton("Close",null).show();
    }
    private void enterImmersive(){if(fullscreen!=null)return;immersive=true;top.setVisibility(View.GONE);tools.setVisibility(View.GONE);status.setVisibility(View.GONE);getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);Toast.makeText(this,"Press Back to show browser controls",Toast.LENGTH_SHORT).show();}
    private void exitImmersive(){immersive=false;top.setVisibility(View.VISIBLE);tools.setVisibility(View.VISIBLE);status.setVisibility(View.VISIBLE);getWindow().getDecorView().setSystemUiVisibility(0);}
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
        inputTap++;selected.url=uri.toString();selected.title="";selected.deferredUrl="";saveSession();address.setText(uri.toString());web.requestFocus();web.loadUrl(uri.toString());
    }
    private void installDelay(Tab tab){
        if(tab==null||!tab.loaded)return;
        if(delayMs==0){if(selected==tab)status.setText("Normal audio · no delay");return;}
        if(script.isEmpty()){if(selected==tab)status.setText("Audio delay script unavailable");return;}
        if(selected==tab)status.setText("Tap Play on the page to activate delayed audio");
        tab.view.evaluateJavascript("window.__castyRequestedDelay="+delayMs+";\n"+script,null);
    }
    private void refreshDelay(){delayButton.setText("♪  +"+delayMs+" ms");}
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
        for(Tab tab:tabs){if(!tab.loaded)continue;
            if(next==0){if(old>0)tab.view.reload();else if(tab==selected)status.setText("Normal audio · no delay");}
            else if(old==0)installDelay(tab);
            else tab.view.evaluateJavascript("window.__castyRequestedDelay="+next+";if(typeof window.__castySetAudioDelay==='function')window.__castySetAudioDelay("+next+");",null);
        }
    }
    private void leaveFullscreen(){
        if(fullscreen==null)return;fullscreen.removeAllViews();root.removeView(fullscreen);fullscreen=null;layout.setVisibility(View.VISIBLE);web.requestFocus();
        if(immersive)enterImmersive();else getWindow().getDecorView().setSystemUiVisibility(0);
        WebChromeClient.CustomViewCallback callback=fullCallback;fullCallback=null;if(callback!=null)callback.onCustomViewHidden();
    }
    @Override public void onBackPressed(){if(fullscreen!=null)leaveFullscreen();else if(immersive)exitImmersive();else if(web!=null&&web.canGoBack())web.goBack();else returnToCasty();}
    @Override protected void onPause(){super.onPause();foreground=false;inputTap++;saveSession();flushCookies();if(selected!=null)pausePage(selected);}
    @Override protected void onResume(){super.onResume();foreground=true;if(web!=null)web.onResume();refreshChrome();}
    @Override protected void onStop(){saveSession();flushCookies();super.onStop();}
    @Override protected void onDestroy(){saveSession();flushCookies();alive=false;handler.removeCallbacksAndMessages(null);leaveFullscreen();for(Tab tab:new ArrayList<>(tabs)){pages.removeView(tab.view);tab.view.stopLoading();tab.view.destroy();tab.view=null;}tabs.clear();selected=null;web=null;super.onDestroy();}
}
