package io.persamplex.agent;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.*;
import java.util.*;

/** Bounded, local, aggregate learning. No labels, inputs, URLs, pixels or refs. */
final class AdaptiveStats {
    private static AdaptiveStats instance;
    private static final String STORE="adaptive_metrics_v1";
    private static final int MAX_APPS=24, MAX_HISTORY=40;
    private final SharedPreferences prefs;
    private JSONObject apps;
    private boolean dirty;
    private AdaptiveStats(Context c) {
        prefs=c.getApplicationContext().getSharedPreferences(STORE,Context.MODE_PRIVATE);
        if(!prefs.getBoolean("default_181",false))prefs.edit().putBoolean("default_181",true).putBoolean("enabled",true).apply();
        try { apps=new JSONObject(prefs.getString("apps","{}")); }
        catch(Exception e){apps=new JSONObject();}
    }
    static synchronized AdaptiveStats get(Context c) {
        if(instance==null)instance=new AdaptiveStats(c);
        return instance;
    }
    synchronized boolean enabled(){return prefs.getBoolean("enabled",true);}
    synchronized void setEnabled(boolean on){prefs.edit().putBoolean("enabled",on).apply();}
    synchronized void clear(){apps=new JSONObject();dirty=false;prefs.edit().remove("apps").apply();}
    synchronized JSONObject snapshot(){try{return new JSONObject(apps.toString());}catch(Exception e){return new JSONObject();}}
    synchronized void flush(){if(dirty){prefs.edit().putString("apps",apps.toString()).apply();dirty=false;}}
    private static JSONObject obj(JSONObject parent,String key){
        JSONObject x=parent.optJSONObject(key);
        if(x==null){x=new JSONObject();put(parent,key,x);}
        return x;
    }
    private static void put(JSONObject o,String k,Object v){try{o.put(k,v);}catch(JSONException ignored){}}
    private static void inc(JSONObject o,String k){put(o,k,Math.min(1000000,o.optInt(k)+1));}
    private static boolean valid(String pkg){return pkg!=null&&pkg.length()<=255&&pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");}
    private JSONObject app(String pkg) {
        JSONObject a=obj(apps,pkg);put(a,"seen",System.currentTimeMillis());
        if(apps.length()>MAX_APPS){
            String oldest=null;long stamp=Long.MAX_VALUE;
            for(Iterator<String> it=apps.keys();it.hasNext();){String k=it.next();if(k.equals(pkg))continue;
                long s=apps.optJSONObject(k).optLong("seen");if(s<stamp){stamp=s;oldest=k;}}
            if(oldest!=null)apps.remove(oldest);
        }
        dirty=true;return a;
    }
    private static String kind(String op){return ("click".equals(op)||"type".equals(op))?op:"selected".equals(op)?"selected":"wait";}
    private static JSONObject method(JSONObject a,String op,String method){return obj(obj(obj(a,"indexers"),kind(op)),method);}
    private static boolean allowedMethod(String m){return "native".equals(m)||"tree".equals(m)||"focused_editor".equals(m);}
    private static void mean(JSONObject o,String k,long ms,int n){
        double v=o.optDouble(k,ms);put(o,k,n<=1?(double)ms:.82*v+.18*ms);
    }
    /** A search hit is not accuracy. Actual verified actions are tracked separately. */
    synchronized void probe(String pkg,String op,String method,long millis,int matches,boolean incomplete,String evidence){
        if(!enabled()||!valid(pkg)||!allowedMethod(method))return;
        JSONObject a=app(pkg),m=method(a,op,method);inc(m,"attempts");
        mean(m,"mean_ms",Math.max(1,Math.min(10000,millis)),m.optInt("attempts"));
        if(matches>=2)inc(m,"ambiguous");
        else if(matches==1 && (!incomplete||"wait".equals(kind(op))||"selected".equals(kind(op))))inc(m,"hits");
        else if(incomplete)inc(m,"unknown");
        else inc(m,"misses");
        if(matches==1 && evidence!=null && Arrays.asList("text","description","hint","semantic","focus").contains(evidence))
            inc(obj(m,"evidence"),evidence);
    }
    private static double cost(JSONObject m){
        if(m==null)return Double.POSITIVE_INFINITY;
        // Beta-smoothed useful yield, and a penalty for uncertainty.
        double n=m.optInt("attempts"),hits=m.optInt("hits"),unknown=m.optInt("unknown");
        double yield=(2+hits)/(4+n);
        double verified=(2+m.optInt("verified"))/(4.0+m.optInt("verified")+m.optInt("unverified"));
        return Math.max(1,m.optDouble("mean_ms",100))/Math.max(.05,yield*verified)*(1+unknown/(n+4));
    }
    static String preferred(JSONObject a,String op,boolean chrome){
        String def=chrome?"tree":"native";
        JSONObject i=a==null?null:a.optJSONObject("indexers"),group=i==null?null:i.optJSONObject(kind(op));
        if(group==null)return def;
        JSONObject nativeM=group.optJSONObject("native"),tree=group.optJSONObject("tree");
        // Require independent observations and a meaningful margin. Until
        // then retain the original app-specific policy.
        if(nativeM==null||tree==null||nativeM.optInt("attempts")<4||tree.optInt("attempts")<4)return def;
        double n=cost(nativeM),t=cost(tree);
        if(n<t*.85)return "native";
        if(t<n*.85)return "tree";
        return def;
    }
    synchronized String choose(String pkg,String op,boolean chrome,boolean explore){
        String def=chrome?"tree":"native";
        if(!enabled()||!valid(pkg))return def;
        JSONObject a=apps.optJSONObject(pkg);String best=preferred(a,op,chrome);
        if(a==null||!explore)return best;
        JSONObject i=a.optJSONObject("indexers"),group=i==null?null:i.optJSONObject(kind(op));
        if(group==null)return best;
        JSONObject nm=group.optJSONObject("native"),tm=group.optJSONObject("tree");
        int n=nm==null?0:nm.optInt("attempts"),t=tm==null?0:tm.optInt("attempts");
        // Deterministic bounded exploration for presence checks only.
        // Never explore by performing a click or typing twice.
        if(n+t>=4&&(n+t)%7==0)return "native".equals(best)?"tree":"native";
        return best;
    }
    synchronized void action(String pkg,String op,String resolver,boolean verified,boolean unknown,long ms){
        if(!enabled()||!valid(pkg)||!allowedMethod(resolver))return;
        JSONObject m=method(app(pkg),op,resolver);
        inc(m,unknown?"outcome_unknown":verified?"verified":"unverified");
        inc(m,"actions");mean(m,"action_ms",Math.max(1,Math.min(10000,ms)),m.optInt("actions"));
    }
    synchronized void mission(String pkg,String op,boolean ok,long millis,int units){
        if(!enabled()||!valid(pkg)||!Arrays.asList("android_batch","android_browse").contains(op))return;
        JSONObject a=app(pkg),m=obj(obj(a,"missions"),op);
        inc(m,"runs");inc(m,ok?"success":"failure");
        if(ok && units>0){
            // Batch sizes / page counts vary. Normalize only successful
            // missions per completed unit; do not mix search/mission latency.
            long per=Math.max(1,Math.min(10000,millis/units));inc(m,"samples");
            int n=m.optInt("samples");mean(m,"mean_ms",per,n);
            if(n<=3)put(m,"baseline_sum",m.optLong("baseline_sum")+per);
            JSONArray h=m.optJSONArray("history"),next=new JSONArray();
            if(h!=null)for(int j=Math.max(0,h.length()-MAX_HISTORY+1);j<h.length();j++)next.put(h.optLong(j));
            next.put(per);put(m,"history",next);
        }
    }
}
