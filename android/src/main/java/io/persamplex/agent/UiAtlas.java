package io.persamplex.agent;

import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import org.json.*;
import java.util.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;

// Structural memory only: no user text, notification content, editable values,
// coordinates, URLs, account names, screenshot or persistent device history.
final class UiAtlas {
    private static final Set<String> LABELS=new HashSet<>(Arrays.asList(
        "new","past","comments","ask","show","jobs","submit","back","close","cancel","search","search for country or city","settings","menu","more options",
        "customize and control google chrome","new tab","open the home page","clear","delete","equals","plus",
        "minus","multiply","divide","percent","calculator","converter","finance","world clock","alarm","stopwatch",
        "timer","add clock","reset","start","pause","resume","stop","next","previous","home","refresh","reload",
        "edit","done","ok","save","select","filter","sort","view","list","grid","editable field",
        "جستجو","جست‌وجو","بازگشت","بستن","لغو","تنظیمات","منو","تایمر","شروع","توقف","ساعت","ماشین حساب"
    ));
    static String safeLabel(String text) {
        String n=text==null?"":text.trim().toLowerCase(Locale.ROOT);
        return LABELS.contains(n)||n.matches("[0-9]")?n:"";
    }
    static JSONObject node(List<Integer> path,String role,String resource,String pkg,String label,JSONArray states) {
        String safeRole=role.matches("(android|androidx)\\.[A-Za-z0-9_.$]{1,90}")?role:"custom";
        String safeResource=resource.startsWith(pkg+":id/") && resource.substring(pkg.length()+4).matches("[A-Za-z_][A-Za-z0-9_]{0,80}")?resource:"";
        // Only standard resource names, not arbitrary app-defined IDs with
        // encoded content: retain a digest for structural matching instead.
        if (!safeResource.isEmpty()) safeResource=digest(safeResource);
        return HubService.object("path",new JSONArray(path),"role",safeRole,"resource_key",safeResource,
            "label",safeLabel(label),"states",states);
    }
    static String digest(String value) {
        try {
            byte[] data=MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out=new StringBuilder();
            final char[] hex="0123456789abcdef".toCharArray();
            for(int i=0;i<16;i++){int b=data[i]&255;out.append(hex[b>>>4]).append(hex[b&15]);}
            return out.toString();
        } catch(Exception e) {throw new IllegalStateException(e);}
    }
    static String scoreKey(String pkg,String role,String resource,String label) {
        String safe=safeLabel(label);
        // Only generic control labels are eligible for cross-task scores.
        // Never learn identities derived from arbitrary visible text.
        if(safe.isEmpty())return "";
        String r=resource.startsWith(pkg+":id/")?resource:"";
        return digest(pkg+"|"+role+"|"+r+"|"+safe);
    }
    private final LinkedHashMap<String,JSONObject> scores=new LinkedHashMap<>(16,.75f,true);
    void feedback(String key,String outcome) {
        if(key.isEmpty())return;
        long now=SystemClock.elapsedRealtime();
        Iterator<Map.Entry<String,JSONObject>> it=scores.entrySet().iterator();
        while(it.hasNext())if(now-it.next().getValue().optLong("last_ms")>86400000L)it.remove();
        JSONObject row=scores.get(key);
        if(row==null)row=new JSONObject();
        try {
            row.put(outcome,Math.min(100000,row.optInt(outcome)+1));row.put("last_ms",now);
            scores.put(key,row);
        }catch(JSONException ignored){}
        while(scores.size()>256)scores.remove(scores.keySet().iterator().next());
    }
    private final LinkedHashMap<String,JSONObject> memory=new LinkedHashMap<>(16,.75f,true);
    private final JSONObject counts=new JSONObject();
    private String previous="",pendingFrom="",pendingLabel="";
    private JSONArray pendingPath;
    private long pendingAt;
    void resetSession() {
        previous="";pendingFrom="";pendingLabel="";pendingPath=null;pendingAt=0;
        for (Iterator<String> it=counts.keys();it.hasNext();) {it.next();it.remove();}
    }
    void clear(){memory.clear();scores.clear();resetSession();}
    void event(int kind) {
        String key;
        switch(kind){
            case AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED:key="window";break;
            case AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED:key="content";break;
            case AccessibilityEvent.TYPE_VIEW_SCROLLED:key="scroll";break;
            case AccessibilityEvent.TYPE_VIEW_FOCUSED:key="focus";break;
            case AccessibilityEvent.TYPE_VIEW_SELECTED:key="select";break;
            case AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED:key="text_change";break;
            default:return;
        }
        try {counts.put(key,Math.min(100000,counts.optInt(key)+1));}catch(JSONException ignored){}
    }
    void action(String safe, List<Integer> path) {
        pendingFrom=previous;pendingLabel=safe;pendingPath=new JSONArray(path);pendingAt=SystemClock.elapsedRealtime();
    }
    JSONObject observe(String pkg,JSONArray nodes,boolean truncated) {
        long now=SystemClock.elapsedRealtime();
        Iterator<Map.Entry<String,JSONObject>> it=memory.entrySet().iterator();
        while(it.hasNext())if(now-it.next().getValue().optLong("last_ms")>86400000L)it.remove();
        String id=digest(pkg+"|"+truncated+"|"+nodes.toString());
        String key=pkg+"|"+id;
        JSONObject existing=memory.get(key);
        int seen=existing==null?1:Math.min(100000,existing.optInt("seen")+1);
        JSONObject state=HubService.object("state_id",id,"package_id",pkg,"nodes",nodes,"truncated",truncated,
            "seen",seen,"last_ms",now);
        memory.put(key,state);
        while(memory.size()>96) memory.remove(memory.keySet().iterator().next());
        JSONObject transition=null;
        if(!pendingFrom.isEmpty() && !pendingFrom.equals(id) && now-pendingAt<4000 && pendingPath!=null) {
            transition=HubService.object("from",pendingFrom,"to",id,"label",pendingLabel,"path",pendingPath,"kind","observed_after_click");
            pendingFrom="";pendingLabel="";pendingPath=null;
        } else if(now-pendingAt>=4000){pendingFrom="";pendingLabel="";pendingPath=null;}
        previous=id;
        JSONObject eventCopy=new JSONObject();
        for(Iterator<String> keys=counts.keys();keys.hasNext();) {
            String k=keys.next();try{eventCopy.put(k,counts.optInt(k));}catch(JSONException ignored){}
        }
        return HubService.object("state",state,"transition",transition==null?JSONObject.NULL:transition,"local_score_count",scores.size(),
            "event_counts",eventCopy,"local_states",memory.size());
    }
}
