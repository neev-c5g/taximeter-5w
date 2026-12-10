package dev.neevc5g.taximeter;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.graphics.Bitmap;
import android.view.View;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.widget.RemoteViews;
import kr.blackr.split.sdk.WidgetProtocol;
import kr.blackr.split.sdk.WidgetPalette;
import taximeter.HorseTempo;

/** Meter frames are published only while the selected custom panel subscribes. */
public final class SplitMeterProvider extends Service {
    private static volatile SplitMeterProvider active;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Messenger client;
    private String instance;
    private RemoteViews latest;
    private boolean moving;
    private WidgetPalette palette=WidgetPalette.automatic(0xff20242b);
    private float speedKmh;
    private int phase;
    private final Bitmap[] horseFrames = new Bitmap[8];
    private final Runnable animate = new Runnable() { public void run() {
        if (client == null || instance == null || latest == null) return;
        RemoteViews frame = latest.clone();
        if (MigrationGate.conflict(SplitMeterProvider.this)) {
            frame.setTextViewText(R.id.meter_warning,"기존 앱 기록 충돌: 데이터 확인 필요");
            frame.setViewVisibility(R.id.meter_warning, View.VISIBLE);
            frame.setBoolean(R.id.meter_outside,"setEnabled",false);
        }
        frame.setViewVisibility(R.id.meter_horse, View.VISIBLE);
        int current=moving ? (phase++ & 7) : 0;
        if(horseFrames[current]==null) horseFrames[current]=HorsePainter.frame(current);
        frame.setImageViewBitmap(R.id.meter_horse,horseFrames[current]);
        Message message = Message.obtain(null, WidgetProtocol.FRAME);
        Bundle data = new Bundle();data.putInt(WidgetProtocol.KEY_VERSION, WidgetProtocol.VERSION);
        data.putString(WidgetProtocol.KEY_INSTANCE,instance);data.putParcelable(WidgetProtocol.KEY_REMOTE_VIEWS,frame);message.setData(data);
        try { client.send(message); main.postDelayed(this,moving ? HorseTempo.frameDelayMs(speedKmh) : 1000); }
        catch(RemoteException e) { stopUpdates(); }
    }};
    private void stopUpdates() { main.removeCallbacks(animate);client=null;instance=null;latest=null;moving=false; }

    private final Messenger incoming = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message message) {
            Bundle data = message.getData();
            String token = data == null ? null : data.getString(WidgetProtocol.KEY_INSTANCE);
            if (token == null || token.length() > 128) return;
            if (message.what == WidgetProtocol.SUBSCRIBE && message.replyTo != null
                    && data.getInt(WidgetProtocol.KEY_VERSION, -1) == WidgetProtocol.VERSION) {
                client = message.replyTo;
                instance = token;
                palette=WidgetPalette.fromSubscription(data);
                startService(new Intent(SplitMeterProvider.this, MeterService.class).setAction(MeterService.REFRESH));
            } else if (message.what == WidgetProtocol.UNSUBSCRIBE && token.equals(instance)) {
                stopUpdates();
            }
        }
    });
    @Override public void onCreate() { super.onCreate(); HorsePainter.init(getResources()); active = this; }
    @Override public IBinder onBind(Intent intent) { return MigrationGate.ready(this) ? incoming.getBinder() : null; }
    static void publish(final RemoteViews views, final boolean moving, final float speedKmh) {
        final SplitMeterProvider provider = active;
        if (provider == null) return;
        provider.main.post(new Runnable() { public void run() {
            if (active != provider || provider.client == null || provider.instance == null) return;
            provider.latest=views.clone();
            WidgetPalette palette=provider.palette;
            int primary=palette.foreground;
            int secondary=primary;
            int status=palette.accent;
            provider.latest.setTextColor(R.id.meter_fare,primary);
            provider.latest.setTextColor(R.id.meter_outside_status,status);
            provider.latest.setTextColor(R.id.meter_status,status);
            for(int id:new int[]{R.id.meter_distance,R.id.meter_elapsed,R.id.meter_slow,R.id.meter_countdown,R.id.meter_breakdown})provider.latest.setTextColor(id,secondary);
            provider.latest.setTextColor(R.id.meter_warning,primary);
            for(int id:new int[]{R.id.meter_toggle,R.id.meter_open,R.id.meter_outside}){
                provider.latest.setTextColor(id,palette.buttonForeground);
                provider.latest.setInt(id,"setBackgroundColor",palette.buttonBackground);
            }
            provider.latest.setInt(R.id.meter_root,"setBackgroundColor",android.graphics.Color.TRANSPARENT);
            provider.moving=moving;provider.speedKmh=speedKmh;provider.main.removeCallbacks(provider.animate);provider.main.post(provider.animate);
        }});
    }
    @Override public boolean onUnbind(Intent intent) { stopUpdates(); return false; }
    @Override public void onDestroy() {
        if (active == this) active = null;
        stopUpdates();main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
