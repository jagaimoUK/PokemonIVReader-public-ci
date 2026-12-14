package io.local.battlesyncprobe;

import android.app.*;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.*;
import android.media.projection.*;
import android.os.*;
import android.view.Surface;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ProbeService extends Service {
    private final Handler main=new Handler(Looper.getMainLooper());
    private static final int RATE=48000;
    private final AtomicBoolean stop=new AtomicBoolean();
    private MediaProjection projection;
    private VirtualDisplay display;
    private MediaRecorder recorder;
    private MediaCodec encoder;
    private Surface input;
    private AudioRecord audio;
    private Thread audioThread,videoThread;
    private volatile PrintWriter trace;
    volatile boolean active;
    private boolean codec;
    private final MediaProjection.Callback callback=new MediaProjection.Callback(){
        @Override public void onStop(){finishCapture();}
    };
    @Override public IBinder onBind(Intent i){return null;}
    @Override public int onStartCommand(Intent i,int flags,int startId){
        if(active || i==null)return START_NOT_STICKY;
        active=true;
        codec=i.getBooleanExtra("codec",false);
        try{
            trace=new PrintWriter(new File(getFilesDir(),"probe.csv"));
            getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel("capture","Capture",NotificationManager.IMPORTANCE_LOW));
            startForeground(99,new Notification.Builder(this,"capture").setSmallIcon(android.R.drawable.presence_video_online)
                .setContentTitle("Synthetic calibration capture").build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            projection=getSystemService(MediaProjectionManager.class).getMediaProjection(
                i.getIntExtra("code",0),i.getParcelableExtra("permission",Intent.class));
            projection.registerCallback(callback,main);
            final int width=360,height=800;
            if(codec){
                encoder=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
                MediaFormat f=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,width,height);
                f.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
                f.setInteger(MediaFormat.KEY_BIT_RATE,700000);
                f.setInteger(MediaFormat.KEY_FRAME_RATE,30);
                f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1);
                encoder.configure(f,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
                input=encoder.createInputSurface();
                log("video_start_before_ns",System.nanoTime());
                encoder.start();
                log("video_start_return_ns",System.nanoTime());
                videoThread=new Thread(this::drainVideo,"probe-video");videoThread.start();
            } else {
                recorder=new MediaRecorder(this);
                recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
                recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
                recorder.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
                recorder.setVideoSize(width,height);
                recorder.setVideoFrameRate(30);
                recorder.setVideoEncodingBitRate(700000);
                recorder.setOutputFile(new File(getFilesDir(),"probe.mp4").getAbsolutePath());
                recorder.prepare();
                input=recorder.getSurface();
            }
            display=projection.createVirtualDisplay("SyntheticSync",width,height,resources().getDisplayMetrics().densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,input,null,main);
            if(recorder!=null){
                log("video_start_before_ns",System.nanoTime());
                recorder.start();
                log("video_start_return_ns",System.nanoTime());
            }
            AudioPlaybackCaptureConfiguration ac=new AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUid(android.os.Process.myUid()).addMatchingUsage(AudioAttributes.USAGE_GAME).build();
            int min=AudioRecord.getMinBufferSize(RATE,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
            audio=new AudioRecord.Builder().setAudioPlaybackCaptureConfig(ac)
                .setAudioFormat(new AudioFormat.Builder().setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).build()).setBufferSizeInBytes(min*2).build();
            audio.startRecording();
            log("audio_record_start_return_ns",System.nanoTime());
            audioThread=new Thread(this::writeAudio,"probe-audio");audioThread.start();
            main.postDelayed(()->{if(ProbeActivity.current!=null)ProbeActivity.current.play(this);},1500);
            main.postDelayed(this::finishCapture,20000);
        }catch(Exception e){log("failed."+e.getClass().getSimpleName(),1);finishCapture();}
        return START_NOT_STICKY;
    }

    private android.content.res.Resources resources(){return getResources();}
    synchronized void log(String key,long n){
        if(trace!=null){trace.println(key+","+n);trace.flush();}
    }
    private void writeAudio(){
        long frames=0,last=0;
        AudioTimestamp stamp=new AudioTimestamp();
        byte[] chunk=new byte[4096];
        try(OutputStream f=new FileOutputStream(new File(getFilesDir(),"probe.pcm"))){
            while(!stop.get()){
                int n=audio.read(chunk,0,chunk.length,AudioRecord.READ_BLOCKING);
                if(n>0){
                    f.write(chunk,0,n);
                    frames+=n/2;
                    if(frames>=last+RATE/4 && audio.getTimestamp(stamp,AudioTimestamp.TIMEBASE_MONOTONIC)==AudioRecord.SUCCESS){
                        log("audio_origin_ns",stamp.nanoTime-stamp.framePosition*1000000000L/RATE);
                        last=frames;
                    }
                } else if(!stop.get())throw new IOException("Audio frame unavailable");
            }
        }catch(Exception e){log("audio_failed."+e.getClass().getSimpleName(),1);}
        finally{log("audio_frames",frames);}
    }
    private void drainVideo(){
        boolean started=false; int track=-1,count=0; MediaMuxer mux=null;
        try{
            mux=new MediaMuxer(new File(getFilesDir(),"probe.mp4").getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            while(!stop.get() || count==0){
                int id=encoder.dequeueOutputBuffer(info,10000);
                if(id==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                    track=mux.addTrack(encoder.getOutputFormat());mux.start();started=true;
                }else if(id>=0){
                    if(info.size>0 && (info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                        if(count==0)log("first_codec_pts_us",info.presentationTimeUs);
                        mux.writeSampleData(track,encoder.getOutputBuffer(id),info);count++;
                    }
                    boolean end=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
                    encoder.releaseOutputBuffer(id,false);
                    if(end)break;
                }
            }
        }catch(Exception e){log("video_codec_failed."+e.getClass().getSimpleName(),1);}
        finally{if(mux!=null){if(started)try{mux.stop();}catch(Exception ignored){}mux.release();} log("video_frames",count);}
    }
    void finishCapture(){
        if(!active)return;active=false;
        main.removeCallbacksAndMessages(null);
        log("finish_before_ns",System.nanoTime());
        stop.set(true);
        if(audio!=null)try{audio.stop();}catch(Exception ignored){}
        if(recorder!=null)try{recorder.stop();}catch(Exception e){log("video_stop_failed",1);}
        if(display!=null)display.release();
        if(encoder!=null)try{encoder.signalEndOfInputStream();}catch(Exception ignored){}
        new Thread(()->{
            try{if(audioThread!=null)audioThread.join(2000);if(videoThread!=null)videoThread.join(2000);}catch(InterruptedException ignored){}
            if(audio!=null)audio.release();
            if(recorder!=null)recorder.release();
            if(encoder!=null){try{encoder.stop();}catch(Exception ignored){}encoder.release();}
            if(input!=null)input.release();
            if(projection!=null){projection.unregisterCallback(callback);projection.stop();}
            log("finished",1);
            if(trace!=null)trace.close();
            main.post(()->{stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();});
        },"probe-finish").start();
    }
}
