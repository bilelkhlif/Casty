package com.lightcast.app;

import android.graphics.SurfaceTexture;
import android.opengl.*;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import java.nio.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Composes the entire device display into a TV-shaped encoder surface. */
final class ScreenCanvas implements AutoCloseable {
    private EGLDisplay egl=EGL14.EGL_NO_DISPLAY;
    private EGLContext context=EGL14.EGL_NO_CONTEXT;
    private EGLSurface window=EGL14.EGL_NO_SURFACE;
    private SurfaceTexture texture;
    private Surface source;
    private int program,tex,position,uv,matrix,sampler;
    private int sourceW,sourceH;
    private final int outW,outH;
    private final boolean fill;
    private final AtomicBoolean available=new AtomicBoolean();
    private boolean hasFrame;
    private long nextNs;
    private final long periodNs;
    private final float[] transform=new float[16];
    private final FloatBuffer vertices=ByteBuffer.allocateDirect(16*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    ScreenCanvas(Surface target,int outW,int outH,int sourceW,int sourceH,boolean fill,int fps)throws Exception{
        this.outW=outW;this.outH=outH;this.fill=fill;this.periodNs=1_000_000_000L/fps;
        try{
            egl=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);int[] versions=new int[2];
            check(EGL14.eglInitialize(egl,versions,0,versions,1),"EGL initialize");
            int[] attrs={EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,EGL14.EGL_SURFACE_TYPE,EGL14.EGL_WINDOW_BIT,0x3142,1,EGL14.EGL_NONE};
            EGLConfig[] configs=new EGLConfig[1];int[] count=new int[1];
            check(EGL14.eglChooseConfig(egl,attrs,0,configs,0,1,count,0)&&count[0]>0,"EGL encoder config");
            context=EGL14.eglCreateContext(egl,configs[0],EGL14.EGL_NO_CONTEXT,new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE},0);
            check(context!=EGL14.EGL_NO_CONTEXT,"EGL context");
            window=EGL14.eglCreateWindowSurface(egl,configs[0],target,new int[]{EGL14.EGL_NONE},0);
            check(window!=EGL14.EGL_NO_SURFACE,"EGL encoder surface");
            check(EGL14.eglMakeCurrent(egl,window,window,context),"EGL make current");
            int[] id=new int[1];GLES20.glGenTextures(1,id,0);tex=id[0];GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,tex);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE);
            texture=new SurfaceTexture(tex);resize(sourceW,sourceH);source=new Surface(texture);
            texture.setOnFrameAvailableListener(t->available.set(true),new Handler(Looper.getMainLooper()));
            int vs=shader(GLES20.GL_VERTEX_SHADER,"attribute vec2 aPosition;attribute vec2 aUv;uniform mat4 uMatrix;varying vec2 vUv;void main(){gl_Position=vec4(aPosition,0.0,1.0);vUv=(uMatrix*vec4(aUv,0.0,1.0)).xy;}");
            int fs=shader(GLES20.GL_FRAGMENT_SHADER,"#extension GL_OES_EGL_image_external : require\nprecision mediump float;uniform samplerExternalOES uTexture;varying vec2 vUv;void main(){gl_FragColor=texture2D(uTexture,vUv);}");
            program=GLES20.glCreateProgram();GLES20.glAttachShader(program,vs);GLES20.glAttachShader(program,fs);GLES20.glLinkProgram(program);
            GLES20.glDeleteShader(vs);GLES20.glDeleteShader(fs);int[] ok=new int[1];GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,ok,0);
            if(ok[0]==0)throw new IllegalStateException(GLES20.glGetProgramInfoLog(program));
            position=GLES20.glGetAttribLocation(program,"aPosition");uv=GLES20.glGetAttribLocation(program,"aUv");
            matrix=GLES20.glGetUniformLocation(program,"uMatrix");sampler=GLES20.glGetUniformLocation(program,"uTexture");
            vertices.put(new float[]{-1,-1,0,0,1,-1,1,0,-1,1,0,1,1,1,1,1}).position(0);
        }catch(Exception e){close();throw e;}
    }
    Surface input(){return source;}
    void resize(int w,int h){sourceW=w;sourceH=h;texture.setDefaultBufferSize(w,h);}
    void draw(){
        long now=System.nanoTime();if(now<nextNs)return;
        if(available.getAndSet(false)){texture.updateTexImage();texture.getTransformMatrix(transform);hasFrame=true;}
        if(!hasFrame)return;
        nextNs=nextNs==0||now-nextNs>periodNs?now+periodNs:nextNs+periodNs;
        GLES20.glViewport(0,0,outW,outH);GLES20.glClearColor(0,0,0,1);GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        double sx=(double)outW/sourceW,sy=(double)outH/sourceH,k=fill?Math.max(sx,sy):Math.min(sx,sy);
        int w=Math.max(1,(int)Math.round(sourceW*k)),h=Math.max(1,(int)Math.round(sourceH*k));
        GLES20.glViewport((outW-w)/2,(outH-h)/2,w,h);
        GLES20.glUseProgram(program);GLES20.glActiveTexture(GLES20.GL_TEXTURE0);GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,tex);
        GLES20.glUniform1i(sampler,0);GLES20.glUniformMatrix4fv(matrix,1,false,transform,0);
        vertices.position(0);GLES20.glVertexAttribPointer(position,2,GLES20.GL_FLOAT,false,16,vertices);GLES20.glEnableVertexAttribArray(position);
        vertices.position(2);GLES20.glVertexAttribPointer(uv,2,GLES20.GL_FLOAT,false,16,vertices);GLES20.glEnableVertexAttribArray(uv);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);
        EGLExt.eglPresentationTimeANDROID(egl,window,now);
        check(EGL14.eglSwapBuffers(egl,window),"EGL swap");
    }
    private static int shader(int type,String text){
        int s=GLES20.glCreateShader(type);GLES20.glShaderSource(s,text);GLES20.glCompileShader(s);
        int[] ok=new int[1];GLES20.glGetShaderiv(s,GLES20.GL_COMPILE_STATUS,ok,0);if(ok[0]==0){String err=GLES20.glGetShaderInfoLog(s);GLES20.glDeleteShader(s);throw new IllegalStateException(err);}return s;
    }
    private static void check(boolean success,String what){if(!success)throw new IllegalStateException(what+" failed: 0x"+Integer.toHexString(EGL14.eglGetError()));}
    @Override public void close(){
        if(source!=null)source.release();if(texture!=null)texture.release();
        if(egl!=EGL14.EGL_NO_DISPLAY){
            if(context!=EGL14.EGL_NO_CONTEXT&&window!=EGL14.EGL_NO_SURFACE){if(program!=0)GLES20.glDeleteProgram(program);if(tex!=0)GLES20.glDeleteTextures(1,new int[]{tex},0);}
            EGL14.eglMakeCurrent(egl,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT);
            if(window!=EGL14.EGL_NO_SURFACE)EGL14.eglDestroySurface(egl,window);
            if(context!=EGL14.EGL_NO_CONTEXT)EGL14.eglDestroyContext(egl,context);
            EGL14.eglTerminate(egl);EGL14.eglReleaseThread();
        }
    }
}
