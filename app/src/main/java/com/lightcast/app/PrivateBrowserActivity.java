package com.lightcast.app;

import android.webkit.CookieManager;
import android.webkit.WebStorage;
import android.webkit.WebViewDatabase;

/** Separate process and WebView data directory; never clears normal browser data. */
public final class PrivateBrowserActivity extends DelayBrowserActivity {
    @Override protected boolean privateMode(){return true;}
    @Override protected void onDestroy(){
        super.onDestroy();
        if(isFinishing()){
            try{
                WebStorage.getInstance().deleteAllData();
                WebViewDatabase db=WebViewDatabase.getInstance(this);
                db.clearHttpAuthUsernamePassword();db.clearFormData();
                CookieManager.getInstance().removeAllCookies(value->{CookieManager.getInstance().flush();android.os.Process.killProcess(android.os.Process.myPid());});
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(()->android.os.Process.killProcess(android.os.Process.myPid()),1000);
            }catch(Exception e){android.os.Process.killProcess(android.os.Process.myPid());}
        }
    }
}
