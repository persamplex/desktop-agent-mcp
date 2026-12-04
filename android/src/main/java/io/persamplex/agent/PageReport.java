package io.persamplex.agent;

import org.json.*;
import java.util.*;

// Compact view of the existing redacted snapshot; no extra scan or persistence.
final class PageReport {
    private static final int ACTION_LIMIT=64, TEXT_LIMIT=40, DELTA_LIMIT=16;
    private static final class Collected {
        final JSONArray actions=new JSONArray(), texts=new JSONArray();
        final Set<String> names=new LinkedHashSet<>();
        int actionCount,textCount,scrollable;
        String focus="";
        void walk(JSONObject n) {
            if (n==null || "protected".equals(n.optString("role"))) return;
            JSONArray states=n.optJSONArray("states");
            boolean visible=n.optBoolean("visible"),editable=has(states,"editable");
            String name=editable?"Editable field":n.optString("name");
            if (visible) {
                if (has(states,"scrollable")) scrollable++;
                if (has(states,"focused")) focus=name;
                if (!name.isEmpty()) names.add(name);
                if (n.has("ref_id")) {
                    actionCount++;
                    if (actions.length()<ACTION_LIMIT) actions.put(PhoneAccess.response(
                        "name",name,"role",n.optString("role"),"ref_id",n.optString("ref_id"),
                        "states",states,"bounds",n.optJSONObject("bounds")));
                } else if (!name.isEmpty() && !editable) {
                    textCount++;
                    if (texts.length()<TEXT_LIMIT) texts.put(name);
                }
            }
            JSONArray children=n.optJSONArray("children");
            if (children!=null) for (int i=0;i<children.length();i++) walk(children.optJSONObject(i));
        }
    }
    private static boolean has(JSONArray a,String name) {
        if (a!=null) for (int i=0;i<a.length();i++) if (name.equals(a.optString(i))) return true;
        return false;
    }
    private static JSONArray difference(Set<String> a,Set<String> b) {
        JSONArray out=new JSONArray();
        for (String value:a) if (!b.contains(value) && out.length()<DELTA_LIMIT) out.put(value);
        return out;
    }
    static JSONObject build(JSONObject data,JSONObject previous) {
        Collected c=new Collected(); c.walk(data.optJSONObject("tree"));
        JSONObject delta=PhoneAccess.response("available",false);
        if (previous!=null && !previous.optBoolean("truncated") && !data.optBoolean("truncated")) {
            Collected p=new Collected(); p.walk(previous.optJSONObject("tree"));
            delta=PhoneAccess.response("available",true,"base_revision",previous.optString("revision"),
                "added_labels",difference(c.names,p.names),"removed_labels",difference(p.names,c.names),
                "label_delta_limit",DELTA_LIMIT);
        }
        return PhoneAccess.response("window_id",data.optString("window_id"),"app",data.optString("app"),
            "revision",data.optString("revision"),"actionable",c.actions,"visible_text",c.texts,
            "actionable_count",c.actionCount,"text_count",c.textCount,"scrollable_count",c.scrollable,
            "focused",c.focus,"scan_truncated",data.optBoolean("truncated"),
            "report_truncated",c.actionCount>ACTION_LIMIT || c.textCount>TEXT_LIMIT,"delta",delta);
    }
}
