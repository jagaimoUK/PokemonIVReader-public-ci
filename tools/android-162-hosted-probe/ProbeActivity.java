package io.local.battlesyncprobe;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;

public final class ProbeActivity extends Activity {
    static ProbeActivity current;
    private AudioTrack player;
    private FlashView flash;
    private boolean asksCodec;
    private int lastPulse = -1;
    private static final int RATE = 48000;
    static final int[] PULSES = {2,4,6,8,10,12};

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        current = this;
        FrameLayout area = new FrameLayout(this);
        area.setKeepScreenOn(true);
        flash = new FlashView();
        area.addView(flash, new FrameLayout.LayoutParams(-1,-1));
        Button start = new Button(this);
        start.setText("Start sync capture");
        FrameLayout.LayoutParams button = new FrameLayout.LayoutParams(-2,-2);
        button.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        area.addView(start,button);
        start.setOnClickListener(v -> {
            asksCodec = getIntent().getBooleanExtra("codec",false);
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},7);
            } else {
                consent();
            }
        });
        setContentView(area);
    }

    private void consent() {
        MediaProjectionManager m = getSystemService(MediaProjectionManager.class);
        startActivityForResult(m.createScreenCaptureIntent(), 8);
    }

    @Override public void onRequestPermissionsResult(int requestCode,String[] permissions,int[] answers) {
        super.onRequestPermissionsResult(requestCode,permissions,answers);
        if(requestCode==7 && answers.length>0 && answers[0]==PackageManager.PERMISSION_GRANTED) consent();
    }

    @Override protected void onActivityResult(int r,int c,Intent data) {
        super.onActivityResult(r,c,data);
        if(r==8 && c==RESULT_OK && data!=null) startForegroundService(new Intent(this,ProbeService.class)
            .putExtra("permission",data).putExtra("code",c).putExtra("codec",asksCodec));
    }

    void play(ProbeService service) {
        short[] samples = new short[14*RATE];
        for(int sec:PULSES) for(int i=0; i<RATE/8; i++)
            samples[sec*RATE+i]=(short)(12000*Math.sin(2*Math.PI*1000*i/RATE));
        player = new AudioTrack.Builder().setAudioAttributes(new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(samples.length*2).setTransferMode(AudioTrack.MODE_STATIC).build();
        player.write(samples,0,samples.length);
        player.setVolume(0.05f);
        player.play();
        service.log("producer_play_ns",System.nanoTime());
        Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
            @Override public void doFrame(long frameTimeNanos) {
                if(player==null) return;
                int pos=player.getPlaybackHeadPosition();
                int pulse=-1;
                for(int j=0;j<PULSES.length;j++) if(pos>=PULSES[j]*RATE && pos<PULSES[j]*RATE+RATE/8) pulse=j;
                if(pulse!=lastPulse) {
                    flash.on=pulse>=0;
                    flash.invalidate();
                    if(pulse>=0) service.log("flash_"+pulse+"_callback_ns",frameTimeNanos);
                    lastPulse=pulse;
                }
                if(pos<13*RATE && service.active) Choreographer.getInstance().postFrameCallback(this);
                else { player.stop(); player.release(); player=null; service.finishCapture(); }
            }
        });
    }
    private class FlashView extends View {
        private final Paint paint=new Paint();
        boolean on;
        FlashView(){super(ProbeActivity.this);}
        @Override protected void onDraw(Canvas c){
            c.drawColor(Color.BLACK);
            paint.setColor(on?Color.WHITE:Color.BLACK);
            c.drawRect(getWidth()*.20f,getHeight()*.25f,getWidth()*.80f,getHeight()*.70f,paint);
        }
    }
}
