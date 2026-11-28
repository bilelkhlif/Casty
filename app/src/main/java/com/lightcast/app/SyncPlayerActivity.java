package com.lightcast.app;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.*;
import android.widget.*;

public final class SyncPlayerActivity extends Activity implements SurfaceHolder.Callback {
    private static final int PICK=42;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private MediaPlayer picture,sound;
    private SurfaceHolder holder;
    private Uri uri;
    private boolean videoReady,audioReady,wantsPlay,buffering,audioSeeking,videoSeeking,ended,dragging;
    private int delay=1500,duration;
    private long lastCorrection;
    private FrameLayout frame;
    private LinearLayout controls;
    private TextView label,position;
    private Button play;
    private SeekBar timeline;
    private final Runnable hide=()->{if(wantsPlay)controls.setVisibility(View.GONE);};
    private final Runnable tick=new Runnable(){public void run(){updateSync();handler.postDelayed(this,80);}};
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        delay=getPreferences(MODE_PRIVATE).getInt("delay",1500);
        frame=new FrameLayout(this);frame.setBackgroundColor(0xff000000);
        SurfaceView view=new SurfaceView(this);holder=view.getHolder();holder.addCallback(this);
        frame.addView(view,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        controls=new LinearLayout(this);controls.setOrientation(LinearLayout.VERTICAL);controls.setPadding(18,8,18,10);controls.setBackgroundColor(0xdd151923);
        LinearLayout top=new LinearLayout(this);
        Button pick=new Button(this);pick.setText("Open video");pick.setOnClickListener(v->choose());
        Button url=new Button(this);url.setText("Open URL");url.setOnClickListener(v->askUrl());
        Button exit=new Button(this);exit.setText("Back");exit.setOnClickListener(v->finish());
        top.addView(pick);top.addView(url);top.addView(exit);controls.addView(top);
        label=new TextView(this);label.setTextColor(-1);controls.addView(label);refreshLabel();
        SeekBar sync=new SeekBar(this);sync.setMax(60);sync.setProgress(delay/50);controls.addView(sync);
        sync.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int p,boolean user){if(user){delay=p*50;refreshLabel();showControls();}}
            public void onStartTrackingTouch(SeekBar b){handler.removeCallbacks(hide);}
            public void onStopTrackingTouch(SeekBar b){getPreferences(MODE_PRIVATE).edit().putInt("delay",delay).apply();alignAudio(true);showControls();}
        });
        position=new TextView(this);position.setTextColor(-1);position.setText("Choose a video to start");controls.addView(position);
        timeline=new SeekBar(this);timeline.setMax(1000);controls.addView(timeline);
        timeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int p,boolean user){}
            public void onStartTrackingTouch(SeekBar b){dragging=true;handler.removeCallbacks(hide);}
            public void onStopTrackingTouch(SeekBar b){dragging=false;if(videoReady&&duration>0)seekTo((int)((long)duration*b.getProgress()/1000));showControls();}
        });
        play=new Button(this);play.setText("Play");play.setOnClickListener(v->toggle());controls.addView(play);
        frame.addView(controls,new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        view.setOnClickListener(v->{if(controls.getVisibility()==View.VISIBLE){handler.removeCallbacks(hide);controls.setVisibility(View.GONE);}else showControls();});
        setContentView(frame);fullscreen();handler.post(tick);
        choose();
    }
    private void fullscreen(){getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);}
    private void refreshLabel(){label.setText("Phone audio delay: +"+delay+" ms (adjust until lips match TV)");}
    private void showControls(){controls.setVisibility(View.VISIBLE);handler.removeCallbacks(hide);if(wantsPlay)handler.postDelayed(hide,3500);}
    private void choose(){Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("video/*");i.addCategory(Intent.CATEGORY_OPENABLE);try{startActivityForResult(i,PICK);}catch(Exception e){message("No file picker available");}}
    private void askUrl(){EditText input=new EditText(this);input.setSingleLine(true);input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);input.setHint("https://…/video.mp4");
        new android.app.AlertDialog.Builder(this).setTitle("Direct video URL").setMessage("Use a playable media URL, not a website or protected stream.").setView(input).setNegativeButton("Cancel",null).setPositiveButton("Open",(d,w)->{Uri u=Uri.parse(input.getText().toString().trim());String scheme=u.getScheme();if("https".equalsIgnoreCase(scheme)||"http".equalsIgnoreCase(scheme))load(u);else message("Enter an HTTP or HTTPS video URL");}).show();}
    @Override protected void onActivityResult(int req,int result,Intent data){super.onActivityResult(req,result,data);if(req==PICK&&result==RESULT_OK&&data!=null&&data.getData()!=null)load(data.getData());}
    private void load(Uri u){
        release();uri=u;ended=false;position.setText("Preparing video and delayed sound…");
        if(holder==null||!holder.getSurface().isValid())return;
        try{
            picture=new MediaPlayer();sound=new MediaPlayer();
            AudioAttributes attrs=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build();
            picture.setAudioAttributes(attrs);sound.setAudioAttributes(attrs);
            picture.setDataSource(this,u);sound.setDataSource(this,u);picture.setDisplay(holder);picture.setVolume(0,0);
            picture.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT);
            picture.setOnPreparedListener(p->{if(p!=picture)return;videoReady=true;duration=p.getDuration();ready();});
            sound.setOnPreparedListener(p->{if(p!=sound)return;audioReady=true;ready();});
            picture.setOnVideoSizeChangedListener((p,w,h)->{if(p==picture&&w>0&&h>0){View v=frame.getChildAt(0);int fw=frame.getWidth(),fh=frame.getHeight();if(fw>0&&fh>0){float k=Math.min((float)fw/w,(float)fh/h);v.setLayoutParams(new FrameLayout.LayoutParams(Math.round(w*k),Math.round(h*k),Gravity.CENTER));}}});
            picture.setOnInfoListener((p,what,extra)->{if(p==picture){if(what==MediaPlayer.MEDIA_INFO_BUFFERING_START){buffering=true;pauseSound();}else if(what==MediaPlayer.MEDIA_INFO_BUFFERING_END){buffering=false;alignAudio(true);}}return false;});
            picture.setOnSeekCompleteListener(p->{if(p==picture){videoSeeking=false;alignAudio(true);if(wantsPlay&&!buffering)p.start();}});
            sound.setOnSeekCompleteListener(p->{if(p==sound){audioSeeking=false;updateSync();}});
            picture.setOnCompletionListener(p->{if(p==picture){ended=true;play.setText("Replay");showControls();}});
            sound.setOnCompletionListener(p->{if(p==sound&&ended){wantsPlay=false;showControls();}});
            MediaPlayer.OnErrorListener error=(p,what,extra)->{if(p==picture||p==sound){release();position.setText("Playback error "+what+"/"+extra+" — try a local MP4.");showControls();}return true;};
            picture.setOnErrorListener(error);sound.setOnErrorListener(error);picture.prepareAsync();sound.prepareAsync();
        }catch(Exception e){release();message("Cannot open video: "+e.getMessage());}
    }
    private void ready(){if(videoReady&&audioReady){position.setText("Ready · "+duration/1000+" s");play.setText("Play");showControls();}}
    private void toggle(){
        if(!videoReady||!audioReady)return;
        if(ended){ended=false;wantsPlay=true;seekTo(0);play.setText("Pause");showControls();return;}
        if(wantsPlay){wantsPlay=false;pauseBoth();play.setText("Play");showControls();}
        else{wantsPlay=true;alignAudio(true);if(!videoSeeking)picture.start();play.setText("Pause");showControls();}
    }
    private void seekTo(int ms){
        if(!videoReady)return;ended=false;pauseBoth();videoSeeking=true;picture.seekTo(ms,MediaPlayer.SEEK_CLOSEST);
    }
    private void pauseSound(){try{if(audioReady&&sound.isPlaying())sound.pause();}catch(Exception ignored){}}
    private void pauseBoth(){pauseSound();try{if(videoReady&&picture.isPlaying())picture.pause();}catch(Exception ignored){}}
    private void alignAudio(boolean force){
        if(!videoReady||!audioReady||videoSeeking||audioSeeking||ended)return;
        try{int target=Math.max(0,picture.getCurrentPosition()-delay);int current=sound.getCurrentPosition();
            if(Math.abs(current-target)>(force?80:220)){pauseSound();audioSeeking=true;lastCorrection=android.os.SystemClock.elapsedRealtime();sound.seekTo(target,MediaPlayer.SEEK_CLOSEST);}
        }catch(Exception ignored){audioSeeking=false;}
    }
    private void updateSync(){
        if(!videoReady||!audioReady||videoSeeking)return;
        try{
            int v=ended?duration:picture.getCurrentPosition();
            if(!dragging&&duration>0)timeline.setProgress((int)((long)v*1000/duration));
            position.setText(String.format(java.util.Locale.US,"%d:%02d / %d:%02d",v/60000,(v/1000)%60,duration/60000,(duration/1000)%60));
            if(!wantsPlay||buffering||(!ended&&!picture.isPlaying())||(!ended&&v<delay)){pauseSound();return;}
            if(audioSeeking)return;
            if(!ended&&android.os.SystemClock.elapsedRealtime()-lastCorrection>1200)alignAudio(false);
            if(!audioSeeking&&!sound.isPlaying()&&(!ended||sound.getCurrentPosition()<sound.getDuration()-100))sound.start();
        }catch(Exception ignored){}
    }
    private void message(String text){position.setText(text);showControls();}
    private void release(){
        if(picture!=null){picture.release();picture=null;}if(sound!=null){sound.release();sound=null;}
        videoReady=audioReady=wantsPlay=buffering=audioSeeking=videoSeeking=ended=false;duration=0;lastCorrection=0;
    }
    @Override public void surfaceCreated(SurfaceHolder h){holder=h;if(uri!=null&&picture==null)load(uri);}
    @Override public void surfaceChanged(SurfaceHolder h,int format,int w,int height){}
    @Override public void surfaceDestroyed(SurfaceHolder h){release();}
    @Override protected void onPause(){super.onPause();wantsPlay=false;pauseBoth();if(play!=null)play.setText("Play");}
    @Override protected void onResume(){super.onResume();fullscreen();}
    @Override protected void onDestroy(){handler.removeCallbacksAndMessages(null);release();super.onDestroy();}
}
