package com.lightcast.app;

import android.app.Application;
import android.webkit.WebView;
import java.io.File;

/** Android 9+ process-scoped WebView storage. */
public final class CastyApplication extends Application {
    @Override public void onCreate(){
        super.onCreate();
        if((getPackageName()+":private_browser").equals(Application.getProcessName())){
            // The private process is the sole owner of this directory.
            File directory=new File(getApplicationInfo().dataDir,"app_webview_casty_private");
            if(!erase(directory))throw new IllegalStateException("Cannot reset private browser storage");
            WebView.setDataDirectorySuffix("casty_private");
        }
    }
    private static boolean erase(File file){
        if(!file.exists())return true;
        if(file.isDirectory()){File[] children=file.listFiles();if(children==null)return false;for(File child:children)if(!erase(child))return false;}
        return file.delete();
    }
}
