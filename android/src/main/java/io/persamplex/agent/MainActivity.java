package io.persamplex.agent;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.InputType;
import android.view.*;
import android.widget.*;

public final class MainActivity extends Activity {
    private static final int PAGE=0xff101622, CARD=0xff1b2638, EDGE=0xff35445c, TEXT=0xffeaf1ff, MUTED=0xffa0aabf, ACCENT=0xff526ce8;
    private SharedPreferences prefs;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private LinearLayout content;
    private EditText url,key;
    private Switch remember,control,overlay,autoConnect;
    private Button connect,accessButton,overlayButton,batteryButton;
    private static final int ENABLED_GREEN=0xff57e5b3;
    private static final ColorStateList SWITCH_ENABLED=new ColorStateList(
        new int[][]{{android.R.attr.state_checked},{ }},new int[]{ENABLED_GREEN,MUTED});
    private static final ColorStateList SWITCH_NEUTRAL=ColorStateList.valueOf(MUTED);
    private TextView status,last;
    private Island mascot;
    private boolean updating, didAutoConnect;
    private final Runnable tick=new Runnable() {
        @Override public void run() { sync(); ui.postDelayed(this,500); }
    };

    int dp(float value) { return Math.round(value*getResources().getDisplayMetrics().density); }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs=KeyStorePrefs.prefs(this);
        getWindow().setStatusBarColor(PAGE);
        getWindow().setNavigationBarColor(PAGE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ScrollView scroll=new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(PAGE);
        content=new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(18),dp(16),dp(18),dp(22));
        content.setFocusableInTouchMode(true);
        scroll.addView(content);
        LinearLayout shell=new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(PAGE);
        shell.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        shell.addView(new BottomNavigation(this,false,()->{},()->startActivity(new Intent(this,LearningActivity.class))),new LinearLayout.LayoutParams(-1,-2));
        setContentView(shell);

        LinearLayout header=new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title=label("Desktop Agent Hub",23,TEXT);
        title.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        title.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(title,new LinearLayout.LayoutParams(0,dp(52),1));
        mascot=new Island(this);
        header.addView(mascot,new LinearLayout.LayoutParams(dp(58),dp(26)));
        add(content,header,5);
        status=label("Offline",14,MUTED);
        status.setPadding(dp(12),dp(11),dp(12),dp(11));
        status.setBackground(shape(CARD,9,true));
        add(content,status,13);

        LinearLayout connection=card();
        add(connection,label("Server URL",13,TEXT),6);
        url=field("wss://example.com/agent",false);
        url.setText(prefs.getString("address",""));
        add(connection,url,11);
        add(connection,label("Device API key",13,TEXT),6);
        key=field("Device ID and key",true);
        key.setText(KeyStorePrefs.load(this));
        add(connection,key,6);
        remember=toggle("Remember key",prefs.getBoolean("remember",false));
        remember.setOnCheckedChangeListener((button,checked) -> {
            prefs.edit().putBoolean("remember",checked).apply();
            if (!checked) { prefs.edit().remove("key").remove("remote_control_scope").apply(); HubService session=HubService.current;if(session!=null)session.setControl(false); }
        });
        add(connection,remember,0);
        autoConnect=toggle("Connect when the app opens",prefs.getBoolean("auto",false));
        autoConnect.setOnCheckedChangeListener((button,checked) -> prefs.edit().putBoolean("auto",checked).apply());
        add(connection,autoConnect,7);
        connect=button("Connect",true);
        connect.setOnClickListener(v -> {
            if (HubService.current!=null) {
                stopService(new Intent(this,HubService.class));
            } else begin(false);
        });
        add(connection,connect,0);

        LinearLayout perms=card();
        heading(perms,"Permissions");
        accessButton=button("Open Accessibility settings",false);
        accessButton.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        add(perms,accessButton,5);
        control=toggle("Allow remote screen control",!prefs.getString("remote_control_scope","").isEmpty());
        control.setOnCheckedChangeListener((button,checked) -> {
            if (updating) return;
            HubService session=HubService.current;
            if (!checked) {
                if(session!=null)session.setControl(false);
                else prefs.edit().remove("remote_control_scope").apply();
                sync();return;
            }
            if(session==null||!session.isAuthenticated()){sync();return;}
            new AlertDialog.Builder(this).setTitle("Allow this hub to control your screen?")
                .setMessage("This enrolled hub can view active apps, take screenshots, tap and enter text while connected and unlocked. Permission is remembered for this exact server and device key until you turn it off. A different pairing requires approval.")
                .setNegativeButton("Cancel",(d,w) -> sync())
                .setPositiveButton("Allow",(d,w) -> { if (HubService.current==session) session.setControl(true); sync(); })
                .setOnCancelListener(d -> sync()).show();
            sync();
        });
        add(perms,control,0);

        LinearLayout battery=card();
        heading(battery,"Battery");
        batteryButton=button("Allow unrestricted battery use",false);
        batteryButton.setOnClickListener(v -> openBatterySettings());
        add(battery,batteryButton,0);

        LinearLayout dock=card();
        heading(dock,"Overlay");
        overlay=toggle("Show floating island",prefs.getBoolean("overlay",true));
        overlay.setOnCheckedChangeListener((button,checked) -> {
            prefs.edit().putBoolean("overlay",checked).apply();
            HubService service=HubService.current;
            if (service!=null) service.refreshOverlay();
            if (checked && !Settings.canDrawOverlays(this)) overlayPermission();
        });
        add(dock,overlay,2);
        overlayButton=button("Allow display over other apps",false);
        overlayButton.setOnClickListener(v -> overlayPermission());
        add(dock,overlayButton,6);
        Button reset=button("Reset position",false);
        reset.setOnClickListener(v -> {
            prefs.edit().remove("x").remove("y").apply();
            if (HubService.current!=null) HubService.current.resetOverlay();
        });
        add(dock,reset,0);
        last=label("Last activity: None",12,MUTED);
        add(content,last,0);
        content.requestFocus();
        UiMotion.enter(content);
    }
    private void begin(boolean automatic) {
        String address=url.getText().toString().trim(), credential=key.getText().toString().trim();
        boolean valid;
        try {
            HubService.endpoint(address);
            valid=HubService.id(credential).matches("[A-Za-z0-9_-]{1,100}") && HubService.key(credential).length==32;
        } catch (Exception failure) { valid=false; }
        if (!valid) {
            if (!automatic) {
                HubService.status="Enter a WebSocket URL and a valid device API key";
                sync();
            }
            return;
        }
        if (Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED
            && !prefs.getBoolean("notification_asked",false)) {
            prefs.edit().putBoolean("notification_asked",true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},17);
            return;
        }
        prefs.edit().putString("address",address).apply();
        if (remember.isChecked()) {
            try { KeyStorePrefs.save(this,credential); }
            catch (Exception error) { Toast.makeText(this,"Could not remember key",Toast.LENGTH_SHORT).show(); }
        }
        HubService.activity="None";
        HubService.status="Connecting…";
        startForegroundService(new Intent(this,HubService.class).putExtra("address",address).putExtra("credential",credential));
        ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(key.getWindowToken(),0);
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] outcomes) {
        super.onRequestPermissionsResult(code,permissions,outcomes);
        if (code==17 && HubService.current==null) begin(false);
    }
    private boolean batteryExempt() {
        return getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
    }
    private void openBatterySettings() {
        if (!batteryExempt()) {
            try {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:"+getPackageName())));
                return;
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                // Some Android builds only provide the list in Settings.
            }
        }
        try {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        } catch (ActivityNotFoundException unavailable) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:"+getPackageName())));
        }
    }
    private void overlayPermission() {
        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+getPackageName())));
    }
    @Override protected void onResume() {
        super.onResume();
        if (HubService.current!=null) HubService.current.refreshOverlay();
        sync();
        ui.removeCallbacks(tick);ui.postDelayed(tick,500);
        if (!didAutoConnect) {
            didAutoConnect=true;
            if (autoConnect.isChecked() && HubService.current==null) begin(true);
        }
    }
    @Override protected void onPause() { ui.removeCallbacks(tick); super.onPause(); }
    private void sync() {
        HubService session=HubService.current;
        boolean running=session!=null;
        boolean accessible=PhoneAccess.current!=null;
        String state=HubService.status;
        setLabel(status,state);
        boolean online=state.startsWith("Connected");
        int paint=online ? 0xff57e5b3 : state.startsWith("Connecting") ? 0xffa5b1ff :
            state.equals("Offline") ? MUTED : 0xffff8c9c;
        if(status.getCurrentTextColor()!=paint)status.setTextColor(paint);
        if(mascot.tint!=paint || mascot.online!=online){mascot.tint=paint;mascot.eyeTint=paint;mascot.online=online;mascot.invalidate();}
        setLabel(connect,running?"Disconnect":"Connect");
        url.setEnabled(!running); key.setEnabled(!running);
        setLabel(accessButton,accessible?"Accessibility enabled · Manage":"Open Accessibility settings");
        accessButton.setTextColor(accessible?ENABLED_GREEN:Color.WHITE);
        updating=true;
        boolean remembered=running?session.isControl():!prefs.getString("remote_control_scope","").isEmpty();
        control.setEnabled(remembered || (running && accessible && session.isAuthenticated()));
        control.setChecked(remembered);
        updating=false;
        boolean unrestricted=batteryExempt();
        setLabel(batteryButton,unrestricted?"Battery unrestricted · Manage":"Allow unrestricted battery use");
        batteryButton.setTextColor(unrestricted?ENABLED_GREEN:Color.WHITE);
        boolean overlayAllowed=Settings.canDrawOverlays(this);
        overlay.setThumbTintList(overlayAllowed?SWITCH_ENABLED:SWITCH_NEUTRAL);
        overlay.setTextColor(overlayAllowed && overlay.isChecked()?ENABLED_GREEN:TEXT);
        setLabel(overlayButton,overlayAllowed?"Overlay permission enabled · Manage":"Allow display over other apps");
        overlayButton.setTextColor(overlayAllowed?ENABLED_GREEN:Color.WHITE);
        overlayButton.setVisibility(overlay.isChecked() || overlayAllowed ? View.VISIBLE : View.GONE);
        control.setTextColor(running && session.authorized()?ENABLED_GREEN:TEXT);
        remember.setTextColor(remember.isChecked()?ENABLED_GREEN:TEXT);
        autoConnect.setTextColor(autoConnect.isChecked()?ENABLED_GREEN:TEXT);
        setLabel(last,"Last activity: "+HubService.activity);
    }
    private void setLabel(TextView view,String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }
    private GradientDrawable shape(int color,int radius,boolean border) {
        GradientDrawable d=new GradientDrawable();
        d.setColor(color); d.setCornerRadius(dp(radius));
        if (border) d.setStroke(dp(1),EDGE);
        return d;
    }
    private TextView label(String name,int size,int color) {
        TextView out=new TextView(this);
        out.setText(name); out.setTextColor(color); out.setTextSize(size);
        return out;
    }
    private void heading(LinearLayout section,String title) {
        TextView heading=label(title,15,TEXT);
        heading.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        add(section,heading,8);
    }
    private EditText field(String hint,boolean secret) {
        EditText out=new EditText(this);
        out.setTextColor(TEXT); out.setHintTextColor(MUTED);
        out.setTextSize(15); out.setSingleLine(true); out.setHint(hint);
        out.setInputType(InputType.TYPE_CLASS_TEXT | (secret?InputType.TYPE_TEXT_VARIATION_PASSWORD:InputType.TYPE_TEXT_VARIATION_URI));
        out.setPadding(dp(12),dp(11),dp(12),dp(11));
        out.setBackground(shape(PAGE,8,true));
        return out;
    }
    private Switch toggle(String text,boolean checked) {
        Switch out=new Switch(this);
        out.setText(text); out.setTextColor(TEXT); out.setChecked(checked); out.setMinHeight(dp(44));
        out.setThumbTintList(SWITCH_ENABLED);
        return out;
    }
    private Button button(String text,boolean primary) {
        Button out=new Button(this);
        out.setText(text); out.setAllCaps(false); out.setTextColor(Color.WHITE);
        out.setMinHeight(dp(45)); out.setBackground(UiMotion.ripple(shape(primary?ACCENT:PAGE,12,!primary),0x38ffffff));
        return out;
    }
    private LinearLayout card() {
        LinearLayout out=new LinearLayout(this);
        out.setOrientation(LinearLayout.VERTICAL);
        out.setPadding(dp(13),dp(12),dp(13),dp(12));
        out.setBackground(shape(CARD,15,true));
        add(content,out,12);
        return out;
    }
    private void add(LinearLayout parent,View child,int after) {
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.bottomMargin=dp(after);
        parent.addView(child,lp);
    }
}
