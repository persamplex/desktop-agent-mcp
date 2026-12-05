package io.persamplex.agent;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Local-only per-origin structural hints from explicitly authorized, verified
 * browser missions. No browsing history, raw URL, account content or selectors.
 * Historical hints are not action authority. */
final class WebMap {
    private static WebMap instance;
    private static final int MAX_SITES=32,MAX_SHAPES=12,MAX_EDGES=24;
    private static final long TTL=30L*86400000L;
    private final Context context;
    private final SharedPreferences prefs;
    private JSONObject sites;
    private byte[] secret;
    static synchronized WebMap get(Context c){if(instance==null)instance=new WebMap(c);return instance;}
    private WebMap(Context c){
        context=c.getApplicationContext();prefs=context.getSharedPreferences("web_map_v1",Context.MODE_PRIVATE);
        try{sites=new JSONObject(prefs.getString("sites","{}"));}catch(Exception e){sites=new JSONObject();}
        try{secret=android.util.Base64.decode(prefs.getString("salt",""),android.util.Base64.NO_WRAP);}catch(Exception e){secret=new byte[0];}
        if(secret.length!=32){secret=new byte[32];new SecureRandom().nextBytes(secret);sites=new JSONObject();save();}
        prune();
    }
    private static JSONObject obj(JSONObject parent,String key){JSONObject o=parent.optJSONObject(key);return o==null?new JSONObject():o;}
    private static void put(JSONObject o,String k,Object v){AppMap.put(o,k,v);}
    private static long now(){return System.currentTimeMillis();}
    private boolean enabled(){return AppMap.get(context).enabled()&&AdaptiveStats.get(context).enabled();}
    private String digest(String value){
        try{
            Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret,"HmacSHA256"));
            byte[] data=mac.doFinal(value.getBytes(StandardCharsets.UTF_8));StringBuilder out=new StringBuilder();
            for(int i=0;i<16;i++)out.append(String.format(Locale.ROOT,"%02x",data[i]&255));return out.toString();
        }catch(Exception e){return "";}
    }
    private String key(URI u){String o=WebMapPolicy.origin(u);return o.isEmpty()?"":digest("origin|"+o);}
    private void save(){prefs.edit().putString("salt",android.util.Base64.encodeToString(secret,android.util.Base64.NO_WRAP)).putString("sites",sites.toString()).apply();}
    private static void trim(JSONObject o,int cap){
        while(o.length()>cap){String oldest=null;long stamp=Long.MAX_VALUE;
            for(String k:AppMap.keys(o)){long t=obj(o,k).optLong("stamp");if(oldest==null||t<stamp){oldest=k;stamp=t;}}
            if(oldest==null)break;o.remove(oldest);
        }
    }
    private void prune(){
        long n=now();boolean changed=false;
        for(String k:AppMap.keys(sites)){
            JSONObject row=obj(sites,k);long stamp=row.optLong("stamp");
            if(stamp>n+60000||n-stamp>TTL){sites.remove(k);changed=true;}
        }
        if(changed)save();
    }
    synchronized void clear(){sites=new JSONObject();secret=new byte[32];new SecureRandom().nextBytes(secret);save();}
    synchronized boolean preferDeep(URI uri){
        if(!enabled())return false;
        prune();String k=key(uri);if(k.isEmpty())return false;
        JSONObject s=obj(sites,k);return WebMapPolicy.preferDeep(s.optInt("fast"),s.optInt("deep"));
    }
    /** One verified viewport observation, optionally following a verified
     * scroll. Only prefiltered navigation vocabulary is persisted. */
    synchronized String observe(URI uri,Set<String> labels,Map<String,Integer> roleCounts,boolean deep,long millis,String previous){
        if(!enabled())return "";
        String k=key(uri);if(k.isEmpty())return "";
        TreeSet<String> clean=new TreeSet<>();
        for(String label:labels){String safe=WebMapPolicy.label(label);if(!safe.isEmpty())clean.add(safe);}
        SortedMap<String,Integer> roles=WebMapPolicy.coarseRoles(roleCounts);
        if(clean.isEmpty()&&roles.isEmpty())return "";
        prune();JSONObject s=obj(sites,k),shapes=obj(s,"shapes"),edges=obj(s,"edges");
        // Anonymous role counts are advisory structure, never selectors.
        String shape=digest("shape_v2|"+k+"|"+String.join("|",clean)+"|"+roles.toString());if(shape.isEmpty())return "";
        JSONObject row=obj(shapes,shape);long n=now();
        put(row,"labels",new JSONArray(clean));put(row,"roles",new JSONObject(roles));put(row,"seen",WebMapPolicy.increment(row.optInt("seen")));put(row,"stamp",n);
        put(shapes,shape,row);trim(shapes,MAX_SHAPES);
        if(previous!=null&&!previous.isEmpty()&&!previous.equals(shape)&&shapes.has(previous)){
            String edge=digest("scroll|"+previous+"|"+shape);JSONObject e=obj(edges,edge);
            put(e,"from",previous);put(e,"to",shape);put(e,"seen",WebMapPolicy.increment(e.optInt("seen")));put(e,"stamp",n);
            put(edges,edge,e);
        }
        for(String id:AppMap.keys(edges)){JSONObject e=obj(edges,id);if(!shapes.has(e.optString("from"))||!shapes.has(e.optString("to")))edges.remove(id);}
        trim(edges,MAX_EDGES);
        if(previous==null||previous.isEmpty()){
            String method=deep?"deep":"fast";put(s,method,WebMapPolicy.increment(s.optInt(method)));
            int visits=WebMapPolicy.increment(s.optInt("visits"));put(s,"visits",visits);
            double ms=Math.max(1,Math.min(10000,millis));put(s,"mean_ms",visits==1?ms:.8*s.optDouble("mean_ms",ms)+.2*ms);
        }
        put(s,"shapes",shapes);put(s,"edges",edges);put(s,"stamp",n);put(sites,k,s);trim(sites,MAX_SITES);save();
        return shape;
    }
    synchronized JSONObject summary(){
        prune();int states=0,visits=0,edges=0;
        for(String k:AppMap.keys(sites)){JSONObject s=obj(sites,k);states+=obj(s,"shapes").length();edges+=obj(s,"edges").length();visits+=s.optInt("visits");}
        return HubService.object("sites",sites.length(),"states",states,"visits",visits,"scroll_transitions",edges);
    }
    synchronized JSONObject read(URI uri){
        if(!enabled()||!AppMap.get(context).sharing())return HubService.object("ok",false,"error_code","MAP_SHARING_DISABLED");
        prune();String k=key(uri);if(k.isEmpty())return HubService.object("ok",false,"error_code","INVALID_URL");
        JSONObject s=obj(sites,k),shapes=obj(s,"shapes"),edges=obj(s,"edges");JSONArray ss=new JSONArray(),ee=new JSONArray();
        for(String id:AppMap.keys(shapes)){JSONObject row=obj(shapes,id);ss.put(HubService.object("id",id,"labels",row.optJSONArray("labels"),"roles",obj(row,"roles"),"advisory_only",true,"visits",row.optInt("seen"),"stable",row.optInt("seen")>=2));}
        for(String id:AppMap.keys(edges)){JSONObject e=obj(edges,id);ee.put(HubService.object("from",e.optString("from"),"to",e.optString("to"),"action","scroll_down","observations",e.optInt("seen"),"advisory_only",true));}
        return HubService.object("ok",true,"historical_only",true,"learned",s.length()>0,"states",ss,"edges",ee,"visits",s.optInt("visits"),"fast",s.optInt("fast"),"deep",s.optInt("deep"),"prefer_deep",WebMapPolicy.preferDeep(s.optInt("fast"),s.optInt("deep")));
    }
}
