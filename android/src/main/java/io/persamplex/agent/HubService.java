package io.persamplex.agent;

import android.app.*;
import android.content.*;
import android.graphics.PixelFormat;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.handshake.ServerHandshake;
import org.json.*;
import java.net.URI;
import java.security.*;
import java.util.concurrent.*;

public final class HubService extends Service {
    static final String STOP = "io.persamplex.agent.STOP";
    static volatile HubService current;
    static volatile String status = "Offline";
    static volatile String activity = "None";
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile WebSocketClient socket;
    private volatile boolean stopped;
    private volatile boolean control;
    private volatile boolean authenticated;
    private String controlScope="";
    private static final long CONTROL_HEARTBEAT_MS=150, IDLE_HEARTBEAT_MS=950;
    private boolean started;
    private Thread worker;
    private WindowManager wm;
    private WindowManager.LayoutParams position;
    private volatile Island island;
    private int anchorX, anchorY; // Top-left of the idle island, independent of the expanded window.
    private int tint = 0xffa0aabf;
    private int eyeTint = tint;
    private String taskLabel = "";
    private final Runnable idle = this::renderIdle;
    private final Runnable taskExpired = () -> updateTask(null,0);

    static JSONObject object(Object... fields) {
        JSONObject out = new JSONObject();
        try { for (int i=0;i<fields.length;i+=2) out.put((String)fields[i],fields[i+1]); }
        catch (JSONException error) { throw new IllegalArgumentException(error); }
        return out;
    }
    static String id(String credential) { return credential.substring(0,credential.indexOf('.')); }
    static byte[] key(String credential) { return Wire.decode(credential.substring(credential.indexOf('.')+1)); }
    static URI endpoint(String input) throws Exception {
        URI uri = new URI(input);
        String scheme = uri.getScheme();
        if ((!"wss".equals(scheme) && !"ws".equals(scheme))
            || uri.getHost()==null || uri.getUserInfo()!=null || uri.getFragment()!=null)
            throw new IllegalArgumentException("Enter a WebSocket server URL");
        return uri;
    }
    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (started) return START_NOT_STICKY;
        String address = intent.getStringExtra("address");
        String credential = intent.getStringExtra("credential");
        try {
            URI uri = endpoint(address);
            if (!id(credential).matches("[A-Za-z0-9_-]{1,100}") || key(credential).length!=32) throw new IllegalArgumentException();
            controlScope=controlScope(uri,credential);
            SharedPreferences prefs=KeyStorePrefs.prefs(this);
            control=controlScope.equals(prefs.getString("remote_control_scope",""))&&!controlScope.isEmpty();
            // Changing the pairing invalidates the remembered authorization.
            if(!control)prefs.edit().remove("remote_control_scope").apply();
            started = true;
            current = this;
            startForeground(1,notification());
            transition("Connecting…",0xffa5b1ff);
            refreshOverlay();
            worker = new Thread(() -> run(uri,id(credential),key(credential)),"hub-connection");
            worker.start();
        } catch (Exception error) { stopSelf(); }
        return START_NOT_STICKY;
    }
    private Notification notification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel("hub","Hub connection",NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this,1,new Intent(this,HubService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,"hub").setSmallIcon(R.drawable.island).setContentTitle("Desktop Agent Hub")
            .setContentText("Hub session running").setContentIntent(open).setOngoing(true)
            .addAction(new Notification.Action.Builder(null,"Disconnect",stop).build()).build();
    }
    private static String controlScope(URI uri,String credential) throws Exception {
        MessageDigest sha=MessageDigest.getInstance("SHA-256");
        sha.update(Wire.bytes("remote-control-v1\n"+uri.toASCIIString()+"\n"+id(credential)+"\n"));
        sha.update(key(credential));
        return Wire.encode(sha.digest());
    }
    boolean isControl() { return control; }
    void setControl(boolean enabled) {
        if(enabled && (!authenticated || PhoneAccess.current==null || controlScope.isEmpty()))return;
        control=enabled;
        SharedPreferences.Editor edit=KeyStorePrefs.prefs(this).edit();
        if(enabled)edit.putString("remote_control_scope",controlScope);else edit.remove("remote_control_scope");
        edit.apply();
    }
    void suspendControl(){control=false;KeyStorePrefs.prefs(this).edit().remove("remote_control_scope").apply();}
    boolean isAuthenticated(){return authenticated&&!stopped;}
    String controlBlocker() {
        if (stopped || !authenticated) return "session_stopped";
        if (PhoneAccess.current == null) return "accessibility_disabled";
        if (!control) return "local_control_disabled";
        if (!getSystemService(PowerManager.class).isInteractive()) return "screen_off";
        if (getSystemService(KeyguardManager.class).isKeyguardLocked()) return "device_locked";
        return "";
    }
    boolean authorized() { return controlBlocker().isEmpty(); }
    private void transition(String label,int color) {
        status = label;
        ui.post(() -> updateTask(null,0));
        updateIsland(label,false,color,color);
    }
    private void connected(long ping) {
        status = "Connected  |  "+ping+" ms";
        int latencyColor = ping>300 ? 0xfffa697b : ping>100 ? Island.LATENCY_WARNING : 0xff57e5b3;
        updateIsland("Connected",true,0xff57e5b3,latencyColor);
    }
    private void updateIsland(String label,boolean online,int color,int eyes) {
        ui.post(() -> {
            boolean changed = tint != color;
            tint = color;
            eyeTint = eyes;
            if (island != null) {
                island.tint = tint;
                island.eyeTint = eyeTint;
                island.online = online;
                if (changed) showActivity(label,"thinking",4000);
                island.invalidate();
            }
        });
    }
    private void updateTask(JSONObject state,long roundTrip) {
        long remaining = state == null ? 0 : Math.max(0,state.optLong("remaining_ms")-roundTrip);
        String label = remaining == 0 ? "" : state.optString("label","Thinking…");
        boolean changed = !taskLabel.equals(label);
        taskLabel = label;
        ui.removeCallbacks(taskExpired);
        if (remaining > 0) ui.postDelayed(taskExpired,remaining);
        if (changed && !ui.hasCallbacks(idle)) renderIdle();
    }
    private void renderIdle() {
        render(taskLabel,taskLabel.isEmpty() ? "" : "thinking");
    }
    private void showActivity(String label,String kind,int time) {
        render(label,kind);
        ui.removeCallbacks(idle);
        ui.postDelayed(idle,Math.max(100,Math.min(10000,time)));
    }
    private void publish(String label,String kind,int time) {
        if (label.isEmpty()) return;
        activity = label;
        ui.post(() -> showActivity(label,kind,time));
    }
    void refreshOverlay() {
        boolean enabled = Settings.canDrawOverlays(this) && KeyStorePrefs.prefs(this).getBoolean("overlay",true);
        if (!enabled) { removeIsland(); return; }
        if (island != null || stopped) return;
        wm = getSystemService(WindowManager.class);
        island = new Island(this);
        island.tint = tint;
        island.eyeTint = eyeTint;
        island.online = status.startsWith("Connected");
        position = new WindowManager.LayoutParams(dp(58),dp(26),WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,PixelFormat.TRANSLUCENT);
        position.gravity = Gravity.TOP | Gravity.LEFT;
        position.setFitInsetsTypes(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        position.setFitInsetsIgnoringVisibility(true);
        anchorX = KeyStorePrefs.prefs(this).getInt("x",Math.max(0,(available().width()-dp(58))/2));
        anchorY = KeyStorePrefs.prefs(this).getInt("y",dp(50));
        placeIsland();
        island.setOnTouchListener(new View.OnTouchListener() {
            float x,y;
            int left,top;
            boolean dragging;
            @Override public boolean onTouch(View view, android.view.MotionEvent e) {
                int action = e.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    x=e.getRawX(); y=e.getRawY(); left=anchorX; top=anchorY; dragging=false;
                    return true;
                }
                if (action == MotionEvent.ACTION_MOVE) {
                    int dx=(int)(e.getRawX()-x), dy=(int)(e.getRawY()-y);
                    dragging |= Math.abs(dx)+Math.abs(dy)>dp(6);
                    if (dragging) {
                        android.graphics.Rect area = available();
                        anchorX=OverlayPosition.origin(left+dx, dp(58), dp(58), area.width());
                        anchorY=OverlayPosition.origin(top+dy, dp(26), dp(26), area.height());
                        placeIsland();
                        if (island != null) wm.updateViewLayout(island,position);
                    }
                    return true;
                }
                if (action == MotionEvent.ACTION_UP) {
                    if (dragging) KeyStorePrefs.prefs(HubService.this).edit().putInt("x",anchorX).putInt("y",anchorY).apply();
                    else startActivity(new Intent(HubService.this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                }
                return true;
            }
        });
        try { wm.addView(island,position); renderIdle(); } catch (RuntimeException error) { island = null; }
    }
    private android.graphics.Rect available() {
        WindowMetrics metrics = wm.getCurrentWindowMetrics();
        android.graphics.Rect area = new android.graphics.Rect(metrics.getBounds());
        android.graphics.Insets insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        area.inset(insets.left,insets.top,insets.right,insets.bottom);
        return area;
    }
    int dp(float value) { return Math.round(value*getResources().getDisplayMetrics().density); }
    private void placeIsland() {
        android.graphics.Rect area = available();
        int idleWidth = dp(58), idleHeight = dp(26);
        position.x = OverlayPosition.origin(anchorX, idleWidth, position.width, area.width());
        position.y = OverlayPosition.origin(anchorY, idleHeight, position.height, area.height());
    }
    @Override public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        if (island != null) render(island.caption,island.kind);
    }
    void resetOverlay() {
        KeyStorePrefs.prefs(this).edit().remove("x").remove("y").apply();
        removeIsland();
        refreshOverlay();
    }
    private void render(String text,String kind) {
        if (island == null) return;
        position.width = Math.min(available().width(),dp(text.isEmpty()?58:Math.min(320,Math.max(128,86+7*text.length()))));
        position.height = dp(text.isEmpty() ? 26 : 34);
        placeIsland();
        island.caption = text; island.kind = kind;
        try { wm.updateViewLayout(island,position); island.invalidate(); }
        catch (RuntimeException error) { removeIsland(); }
    }
    private void removeIsland() {
        if (island == null) return;
        try { wm.removeView(island); } catch (RuntimeException ignored) {}
        island = null;
    }
    @Override public void onDestroy() {
        stopped = true;
        authenticated = false;
        control = false;
        if (worker != null) worker.interrupt();
        WebSocketClient live = socket;
        if (live != null) live.close();
        ui.removeCallbacksAndMessages(null);
        removeIsland();
        if (current == this) { current = null; status = "Offline"; }
        super.onDestroy();
    }
    private static String next(BlockingQueue<String> queue) throws Exception {
        String message = queue.poll(8,TimeUnit.SECONDS);
        if (message==null || message.isEmpty()) throw new java.io.IOException("No hub response");
        return message;
    }
    private void run(URI uri,String agent,byte[] secret) {
        int delay=1;
        while (!stopped) {
            BlockingQueue<String> messages = new ArrayBlockingQueue<>(4);
            WebSocketClient live = new WebSocketClient(uri, new Draft_6455(java.util.Collections.emptyList(),1048576),null,8000) {
                @Override public void onOpen(ServerHandshake handshake) {}
                @Override public void onMessage(String message) {
                    if (message.length()>1048576 || !messages.offer(message)) close();
                }
                @Override public void onClose(int code,String reason,boolean remote) { messages.offer(""); }
                @Override public void onError(Exception error) { messages.offer(""); }
            };
            socket = live;
            try {
                if (stopped) return;
                if (!live.connectBlocking(8,TimeUnit.SECONDS)) throw new java.io.IOException("Connection failed");
                byte[] nonce = new byte[32]; new SecureRandom().nextBytes(nonce);
                String cn = Wire.encode(nonce);
                live.send(object("agent",agent,"nonce",cn).toString());
                JSONObject hello = new JSONObject(next(messages));
                String sn = hello.getString("nonce");
                if (Wire.decode(sn).length!=32 || !sn.matches("[A-Za-z0-9_-]{43}=")) throw new SecurityException();
                byte[] transcript = Wire.bytes("[1,\""+agent+"\",\""+cn+"\",\""+sn+"\"]");
                if (!MessageDigest.isEqual(Wire.decode(hello.getString("proof")),Wire.proof(secret,"server",transcript)))
                    throw new SecurityException();
                live.send(object("proof",Wire.encode(Wire.proof(secret,"client",transcript))).toString());
                Wire wire = new Wire(secret,transcript);
                if (!"ready".equals(wire.open(next(messages)).getString("type"))) throw new SecurityException();
                authenticated=true;
                delay=1;
                JSONObject result = null;
                String preview = null;
                JSONObject streamConfig=null,ackFrame=null,lastSentFrame=null;
                while (!stopped) {
                    long sent = SystemClock.elapsedRealtime();
                    WindowManager manager = getSystemService(WindowManager.class);
                    android.graphics.Rect display = manager.getCurrentWindowMetrics().getBounds();
                    String blocker = controlBlocker();
                    JSONObject info=object("os","Android","release",Build.VERSION.RELEASE,
                        "monitors",new JSONArray().put(object("name","Android display","width",display.width(),"height",display.height())),
                        "preview_supported",true,"remote_supported",true,"remote_enabled",blocker.isEmpty(),"control_blocker",blocker,
                        "native_supported",PhoneAccess.current!=null,"file_supported",false,"file_enabled",false,
                        "terminal_supported",false,"terminal_enabled",false,"client_version","android-"+BuildConfig.VERSION_NAME,
                        "android_app_tools",true,"android_find_elements",true,"android_observe",true,
                        "android_fast_dispatch",true,"android_batch",true,"android_ui_cache",true,"android_workflow_v2",true,"android_reflex_v3",true,"android_reflex_v4",true,"android_reflex_v5",true,"android_browse_v6",true,"android_live_v7",true,"android_atlas_v8",true,"android_learning_v9",true,"android_skills_v10",true,"android_stable_v11",true,"android_decision_v12",true,"android_adaptive_v13",true,"android_appmap_v15",true,"android_webmap_v16",true,"android_browser_scope_v17",true,"android_page_report",true,"task_state_supported",true,"overlay_visible",island!=null,
                        "battery_exempt",getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName()));
                    JSONObject beat=object("type","heartbeat","sent",sent,"info",info);
                    if (preview!=null) beat.put("preview_ack",preview);
                    if (result!=null && authorized()) beat.put("action_result",result);
                    PhoneAccess accessForStream=PhoneAccess.current;
                    JSONObject frame=accessForStream==null?null:accessForStream.liveFrame();
                    lastSentFrame=null;
                    if (blocker.isEmpty() && streamConfig!=null && frame!=null &&
                        streamConfig.optString("id").equals(frame.optString("stream_id"))) {
                        JSONObject update=LiveWire.update(frame,ackFrame,sent);
                        if (update!=null) {beat.put("live_ui",update);lastSentFrame=frame;}
                    }
                    live.send(wire.seal(beat));
                    JSONObject ack = wire.open(next(messages));
                    if (!"ack".equals(ack.getString("type")) || ack.getLong("sent")!=sent) throw new SecurityException();
                    boolean fastDispatch=ack.optBoolean("fast_dispatch",false);
                    long ping=Math.max(0,SystemClock.elapsedRealtime()-sent-ack.optLong("server_wait_ms",0));
                    connected(ping);
                    streamConfig=ack.optJSONObject("live_ui");
                    if (streamConfig==null || !blocker.isEmpty()) ackFrame=null;
                    else if (lastSentFrame!=null && streamConfig.optLong("revision",-1)==lastSentFrame.optLong("revision") &&
                        streamConfig.optString("id").equals(lastSentFrame.optString("stream_id"))) ackFrame=lastSentFrame;
                    else if (ackFrame!=null && (!streamConfig.optString("id").equals(ackFrame.optString("stream_id")) ||
                        streamConfig.optLong("revision",-1)!=ackFrame.optLong("revision"))) ackFrame=null;
                    PhoneAccess streamAccess=PhoneAccess.current;
                    if (streamAccess!=null) streamAccess.configureLive(this,streamConfig,ping);
                    JSONObject taskState = ack.optJSONObject("task_session");
                    ui.post(() -> updateTask(taskState,ping));
                    preview=ack.optString("preview_job","");
                    if (!preview.matches("[a-f0-9]{24}")) preview=null;
                    JSONObject notice=ack.optJSONObject("activity");
                    if (notice!=null) {
                        String text=notice.optString("text");
                        publish(text.isEmpty() ? "Thinking…" : text,notice.optString("kind"),notice.optInt("remaining_ms",3000));
                    }
                    JSONObject job=ack.optJSONObject("remote_job");
                    result=null;
                    if (job!=null && authorized()) {
                        long budget=Math.min(8500,job.optInt("remaining_ms")-ping);
                        if (budget>0) {
                            JSONObject args=job.optJSONObject("args");
                            if (args==null) args=new JSONObject();
                            String op=job.optString("operation");
                            String kind=op.contains("type") || op.equals("keyboard") ? "keyboard"
                                : op.contains("click") || op.equals("mouse") ? "mouse" : "screen_info";
                            publish(args.optString("label","Remote activity"),kind,(int)budget);
                            PhoneAccess access=PhoneAccess.current;
                            JSONObject response=access==null ? object("ok",false,"error","Accessibility disconnected")
                                : access.perform(this,op,args,budget);
                            response.put("link_timing",object("estimated_rtt_ms",ping));
                            result=object("id",job.getString("id"),"result",response);
                        }
                    }
                    if (preview==null && result==null && !fastDispatch) {
                        long interval=blocker.isEmpty()?CONTROL_HEARTBEAT_MS:IDLE_HEARTBEAT_MS;
                        Thread.sleep(Math.max(0,interval-(SystemClock.elapsedRealtime()-sent)));
                    }
                }
            } catch (InterruptedException interrupted) { return; }
            catch (Exception error) {
                if (!stopped) transition(error instanceof SecurityException ? "Hub authentication failed" : "Reconnecting in "+delay+"s",0xffff8c9c);
            } finally { authenticated=false; PhoneAccess access=PhoneAccess.current;if(access!=null) access.disconnectLive(this);live.close(); }
            try { Thread.sleep(delay*1000L); } catch (InterruptedException interrupted) { return; }
            delay=Math.min(30,delay*2);
        }
    }
}
