package io.persamplex.agent;

import org.json.*;
import java.util.*;

final class LiveWire {
    static JSONObject update(JSONObject frame,JSONObject base,long now) {
        long revision=frame.optLong("revision"),capture=frame.optLong("captured_ms");
        if (now-capture>2500 || now<capture) return null;
        if (base!=null && revision==base.optLong("revision") && capture==base.optLong("captured_ms")) return null;
        JSONObject out=HubService.object("stream_id",frame.optString("stream_id"),"revision",revision,
            "state",frame.optString("state"),"package_id",frame.optString("package_id"),
            "window_id",frame.optString("window_id"),"scan_truncated",frame.optBoolean("scan_truncated"),
            "nodes_scanned",frame.optInt("nodes_scanned"),"scan_ms",frame.optLong("scan_ms"),"capture_age_ms",now-capture);
        try {
            if (base==null || !frame.optString("stream_id").equals(base.optString("stream_id")) ||
                !frame.optString("window_id").equals(base.optString("window_id")) ||
                !frame.optString("state").equals(base.optString("state"))) {
                out.put("kind","full");out.put("elements",frame.optJSONArray("elements"));
            } else {
                out.put("kind","delta");out.put("base_revision",base.optLong("revision"));
                Map<String,JSONObject> before=map(base.optJSONArray("elements")),after=map(frame.optJSONArray("elements"));
                JSONArray upsert=new JSONArray(),removed=new JSONArray(),order=new JSONArray();
                for (Map.Entry<String,JSONObject> e:after.entrySet()) {
                    order.put(e.getKey());
                    if (!e.getValue().toString().equals(String.valueOf(before.get(e.getKey())))) upsert.put(e.getValue());
                }
                for (String id:before.keySet()) if (!after.containsKey(id)) removed.put(id);
                out.put("upsert",upsert);out.put("removed",removed);out.put("order",order);
            }
            JSONObject atlas=frame.optJSONObject("atlas");
            if(atlas!=null)out.put("atlas",atlas);
            return out;
        } catch (JSONException invalid) {return null;}
    }
    private static Map<String,JSONObject> map(JSONArray rows) {
        Map<String,JSONObject> result=new LinkedHashMap<>();
        if(rows!=null) for(int i=0;i<rows.length();i++) {
            JSONObject row=rows.optJSONObject(i);
            if(row!=null)result.put(row.optString("id"),row);
        }
        return result;
    }
}
