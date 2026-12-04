package io.persamplex.agent;

import android.content.Context;
import android.graphics.*;
import android.hardware.*;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.View;
import android.view.Surface;

final class Island extends View implements SensorEventListener {
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.text.TextPaint words = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private final SensorManager sensors;
    private final Sensor tiltSensor;
    private boolean listening;
    private float targetX, targetY, gazeX, gazeY;
    String caption = "";
    String kind = "";
    int tint = 0xffa0aabf;
    int eyeTint = tint;
    static final int LATENCY_WARNING = 0xffffd166;
    boolean online;
    final long start = SystemClock.uptimeMillis();
    long blinkAt = 2800;
    Island(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        sensors = context.getSystemService(SensorManager.class);
        Sensor acceleration = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        tiltSensor = acceleration != null || sensors == null ? acceleration : sensors.getDefaultSensor(Sensor.TYPE_GRAVITY);
        setContentDescription("Desktop Agent Hub status");
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        updateSensor(getWindowVisibility());
    }
    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        updateSensor(visibility);
    }
    @Override protected void onDetachedFromWindow() {
        updateSensor(GONE);
        super.onDetachedFromWindow();
    }
    private void updateSensor(int visibility) {
        if (tiltSensor == null) return;
        boolean active = visibility == VISIBLE && isAttachedToWindow();
        if (active && !listening) listening = sensors.registerListener(this,tiltSensor,SensorManager.SENSOR_DELAY_GAME);
        if (!active && listening) {
            sensors.unregisterListener(this);
            listening = false;
            targetX = targetY = 0;
        }
    }
    @Override public void onAccuracyChanged(Sensor sensor,int accuracy) {}
    @Override public void onSensorChanged(SensorEvent event) {
        float x = -event.values[0], y = event.values[1];
        int rotation = getDisplay() == null ? Surface.ROTATION_0 : getDisplay().getRotation();
        float horizontal = x, vertical = y;
        switch (rotation) {
            case Surface.ROTATION_90: horizontal = y; vertical = -x; break;
            case Surface.ROTATION_180: horizontal = -x; vertical = -y; break;
            case Surface.ROTATION_270: horizontal = -y; vertical = x; break;
            default: break;
        }
        targetX = Math.max(-4.2f,Math.min(4.2f,horizontal*.75f));
        targetY = Math.max(-2.8f,Math.min(2.8f,vertical*.38f));
    }

    private void rect(Canvas c, float l, float t, float r, float b, float radius, int color) {
        p.setColor(color);
        c.drawRoundRect(l,t,r,b,radius,radius,p);
    }
    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        long now = SystemClock.uptimeMillis() - start;
        if (now > blinkAt + 185) blinkAt = now + 2400 + (long)(Math.random()*3100);
        float blink = now < blinkAt ? 1f : Math.max(.12f, Math.abs((now-blinkAt-90)/90f));
        float w = getWidth()/density, h = getHeight()/density, cy = h/2f;
        boolean idle = caption.isEmpty();
        c.save();
        c.scale(density,density);
        boolean latencyWarning = eyeTint == LATENCY_WARNING;
        int outline = latencyWarning ? eyeTint : tint;
        rect(c,.8f,.8f,w-.8f,h-.8f,cy,latencyWarning ? 0xf23a2d16 : 0xf20d1119);
        p.setColor((outline & 0x00ffffff) | (idle ? 0x55000000 : 0x69000000));
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1f);
        c.drawRoundRect(.8f,.8f,w-.8f,h-.8f,cy,cy,p);
        p.setStyle(Paint.Style.FILL);
        gazeX += (targetX - gazeX) * .19f;
        gazeY += (targetY - gazeY) * .19f;
        float center = idle ? w/2 : 19;
        float eyeW = idle ? 7.5f : 4.5f;
        float eyeH = (idle ? 10f : 7f)*blink;

        float dist = (eyeW + (idle ? 6 : 3.5f))/2;
        if (idle || kind.equals("thinking") || kind.isEmpty()) {
            center += gazeX;
            cy += gazeY + (float)Math.sin(now/920d)*.65f;
            for (float x : new float[]{center-dist,center+dist}) {
                rect(c,x-eyeW/2-2,cy-eyeH/2-2,x+eyeW/2+2,cy+eyeH/2+2,4,(eyeTint & 0xffffff) | 0x19000000);
                rect(c,x-eyeW/2,cy-eyeH/2,x+eyeW/2,cy+eyeH/2,eyeW/2,eyeTint);
            }
        } else {
            p.setColor(tint);
            p.setStrokeWidth(1.3f);
            if (kind.equals("mouse")) {
                Path arrow = new Path();
                arrow.moveTo(center-5,cy-7); arrow.lineTo(center+7,cy+2);
                arrow.lineTo(center+1,cy+2); arrow.lineTo(center-2,cy+7); arrow.close();
                c.drawPath(arrow,p);
            } else {
                p.setStyle(Paint.Style.STROKE);
                c.drawRoundRect(center-8,cy-5,center+8,cy+5,2,2,p);
                p.setStyle(Paint.Style.FILL);
                if (kind.equals("keyboard")) {
                    for (int i=0;i<5;i++) rect(c,center-5+i*2.3f,cy-1,center-4+i*2.3f,cy+1,.4f,tint);
                } else c.drawLine(center-4,cy+7,center+4,cy+7,p);
            }
        }
        if (!idle) {
            words.setTextSize(13);
            words.setColor(0xffeaf1ff);
            words.setTextAlign(Paint.Align.CENTER);
            String text = TextUtils.ellipsize(caption,words,Math.max(1,w-76),TextUtils.TruncateAt.END).toString();
            c.drawText(text,w/2+3,h/2-(words.ascent()+words.descent())/2,words);
            for (int i=0;i<4;i++) rect(c,w-22+3.1f*i,h/2+5-(3+2.5f*i),w-20+3.1f*i,h/2+5,1,
                (tint & 0xffffff) | (online ? 0xdc000000 : 0x2a000000));
        }
        c.restore();
        if (isShown()) postInvalidateDelayed(32);
    }
}
