package io.persamplex.agent;

import android.content.*;
import android.os.*;
import org.json.*;
import java.util.*;

/** Explicit, time-limited manual clock teaching; no raw events or arbitrary labels saved. */
final class Teaching {
    static final String[] TABS={"Alarm","Timer","Stopwatch","World clock"};
    static final Set<String> PACKAGES=Collections.unmodifiableSet(new HashSet<>(Arrays.asList("com.android.deskclock","com.google.android.deskclock")));
    private static Teaching instance;
    private final Context context;
    private final SharedPreferences prefs;
    private final Handler main=new Handler(Looper.getMainLooper());
    private String pkg="",last="",clickedTarget="";
    private long until,clickedAt,lastObserved;
    private boolean active,entered;
    private final Map<String,long[]> draft=new LinkedHashMap<>();
    private final Runnable timeout=()->stop();
    private Teaching(Context c){context=c.getApplicationContext();prefs=context.getSharedPreferences("clock_teaching_v1",Context.MODE_PRIVATE);}
    static synchronized Teaching get(Context c){if(instance==null)instance=new Teaching(c);return instance;}
    synchronized boolean start(String packageId){
        if(!PACKAGES.contains(packageId)||active||!draft.isEmpty())return false;
        pkg=packageId;last="";clickedTarget="";clickedAt=0;lastObserved=0;entered=false;until=SystemClock.elapsedRealtime()+60000;active=true;
        main.removeCallbacks(timeout);main.postDelayed(timeout,60000);return true;
    }
    synchronized String scope(){return active?pkg:"";}
    synchronized boolean accepts(String foreground){
        if(!active)return false;
        if(SystemClock.elapsedRealtime()>=until || !context.getSystemService(PowerManager.class).isInteractive()
            || context.getSystemService(android.app.KeyguardManager.class).isDeviceLocked()){stop();return false;}
        if(!pkg.equals(foreground)){
            if(entered)stop();
            return false;
        }
        entered=true;return true;
    }
    synchronized void click(String label){
        if(!active||!Arrays.asList(TABS).contains(label)||last.isEmpty())return;
        // Only a known clock navigation control, not arbitrary event text.
        if(!last.equals(label)&&SystemClock.elapsedRealtime()-lastObserved<15000){clickedAt=SystemClock.elapsedRealtime();clickedTarget=label;}
        else {clickedAt=0;clickedTarget="";}
    }
    synchronized void observe(String selected){
        if(!active||!Arrays.asList(TABS).contains(selected))return;
        long now=SystemClock.elapsedRealtime();
        if(!last.isEmpty()&&!last.equals(selected)&&selected.equals(clickedTarget)&&clickedAt>0&&now-clickedAt<=4000){
            String key=last.toLowerCase(Locale.ROOT)+"|"+selected.toLowerCase(Locale.ROOT);
            long[] pair=draft.get(key);
            if(pair==null){pair=new long[2];draft.put(key,pair);}
            if(pair[0]<1000){pair[0]++;pair[1]+=Math.max(1,now-clickedAt);}
        }
        if(!last.equals(selected)){clickedAt=0;clickedTarget="";}
        last=selected;lastObserved=now;
    }
    synchronized void stop(){active=false;last="";clickedTarget="";clickedAt=0;lastObserved=0;main.removeCallbacks(timeout);}
    synchronized void discard(){stop();draft.clear();pkg="";}
    synchronized boolean pending(){return !draft.isEmpty();}
    synchronized String review(){
        StringBuilder s=new StringBuilder();for(Map.Entry<String,long[]> e:draft.entrySet()){
            s.append(e.getKey().replace("|"," → ")).append("  ×").append(e.getValue()[0]).append('\n');
        }
        return s.toString();
    }
    synchronized int approve(){
        stop();if(!PACKAGES.contains(pkg)||draft.isEmpty())return 0;
        JSONArray out=new JSONArray();
        for(Map.Entry<String,long[]> e:draft.entrySet()){
            String[] k=e.getKey().split("\\|");long[] v=e.getValue();
            try{out.put(new JSONObject().put("from",k[0]).put("to",k[1]).put("count",v[0]).put("mean_ms",Math.max(1,v[1]/v[0])));}catch(JSONException ignored){}
        }
        // Replace, rather than silently accumulate, the reviewed teaching set.
        prefs.edit().putString(pkg,out.toString()).putLong(pkg+".stamp",System.currentTimeMillis()).apply();
        int n=out.length();draft.clear();pkg="";return n;
    }
    synchronized JSONArray export(String packageId){
        if(!PACKAGES.contains(packageId))return null;
        long stamp=prefs.getLong(packageId+".stamp",0);
        if(stamp<=0||System.currentTimeMillis()-stamp>30L*86400000L)return null;
        try{return new JSONArray(prefs.getString(packageId,"[]"));}catch(Exception e){return null;}
    }
    synchronized void clear(){discard();prefs.edit().clear().apply();}
}
