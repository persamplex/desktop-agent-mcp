package io.persamplex.agent;

import android.content.*;
import android.content.pm.*;
import android.os.*;
import android.view.accessibility.AccessibilityNodeInfo;
import org.json.*;
import java.util.*;

/** Persistent, consent-scoped UI chrome graph. Never stores arbitrary screen text,
 * coordinates, paths by child index, raw resource names, or event history. */
final class AppMap {
    private static AppMap instance;
    static synchronized AppMap get(Context c){if(instance==null)instance=new AppMap(c);return instance;}
    private final Context context;
    private final SharedPreferences prefs;
    private final JSONObject apps;
    private final Set<String> approved;
    static final int MAX_APPS=24,MAX_STATES=20,MAX_NODES=48,MAX_EDGES=64;
    static final long TTL=30L*86400000L;
    // Static UI vocabulary; content is not retained even if it recurs.
    private static final Set<String> NAV=new HashSet<>(Arrays.asList(
      "back","close","cancel","search","search or type web address","search for country or city","settings","menu","more options",
      "customize and control google chrome","new tab","open the home page","history","downloads","bookmarks","recent tabs",
      "find in page","new incognito tab","desktop site","reload","refresh","home","tabs","tab switcher","close tab",
      "alarm","timer","stopwatch","world clock","add clock","calculator","converter","finance",
      "clear","equals","plus","minus","multiply","divide","percent","reset","start","pause","resume","stop",
      "navigation menu","open navigation drawer","close navigation drawer","filter","sort","view","list","grid","next","previous",
      "جستجو","جست وجو","بازگشت","بستن","لغو","تنظیمات","منو","تایمر","شروع","توقف","ساعت","ماشین حساب"
    ));
    // Only harmless navigation can be replayed via this new API.
    private static final Set<String> REPLAY=new HashSet<>(Arrays.asList(
      "customize and control google chrome","new tab","open the home page","back","close","menu","more options",
      "alarm","timer","stopwatch","world clock","calculator","converter","finance","navigation menu","open navigation drawer","close navigation drawer"
    ));
    private static final Set<String> CHROME_IDS=new HashSet<>(Arrays.asList(
      "toolbar","toolbar_container","toolbar_phone","toolbar_buttons","location_bar","url_bar","home_button","menu_button","tab_switcher_button",
      "menu","app_menu","app_menu_list","list_menu","menu_item","menu_item_text","title","icon","text","row","new_tab","new_incognito_tab",
      "history_menu_id","downloads_menu_id","bookmarks_menu_id","recent_tabs_menu_id","find_in_page_id","settings_id","reload_menu_id","forward_menu_id",
      "new_tab_menu_id","new_incognito_tab_menu_id","request_desktop_site_id","share_menu_id","divider","content","button"));
    private String previousPkg="",previousState="",pendingKey="",pendingFrom="";
    private long previousAt,pendingAt,lastWrite;
    private boolean dirty;
    private AppMap(Context c){
        context=c.getApplicationContext();prefs=context.getSharedPreferences("structural_app_map_v1",Context.MODE_PRIVATE);
        approved=new HashSet<>(prefs.getStringSet("approved",Collections.emptySet()));
        JSONObject loaded;try{loaded=new JSONObject(prefs.getString("maps","{}"));}catch(Exception e){loaded=new JSONObject();}apps=loaded;
        prune();
    }
    static String norm(CharSequence t){
        if(t==null)return "";
        String s=t.toString().trim().toLowerCase(Locale.ROOT).replace('ي','ی').replace('ك','ک').replace('\u200c',' ').replaceAll("\\s+"," ");
        return NAV.contains(s)?s:"";
    }
    static boolean allowedPackage(String p){
        if(p==null||!p.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")||p.length()>255)return false;
        String s=p.toLowerCase(Locale.ROOT);
        // High-risk categories are denied, even if selected locally.
        return !(s.contains("systemui")||s.contains("settings")||s.contains("permission")||s.contains("packageinstaller")||s.contains("credential")||s.contains("password")||s.contains("authenticator")||s.contains("bank")||s.contains("wallet")||s.contains("payment")||s.contains("inputmethod")||s.contains("keyboard")||s.contains("launcher")||s.contains("securitycenter")||s.contains("desktopagent")||s.startsWith("io.persamplex.agent"));
    }
    synchronized boolean enabled(){return prefs.getBoolean("enabled",false);}
    synchronized void setEnabled(boolean on){prefs.edit().putBoolean("enabled",on).apply();resetContext();}
    synchronized boolean sharing(){return prefs.getBoolean("sharing",false);}
    synchronized void setSharing(boolean on){prefs.edit().putBoolean("sharing",on).apply();}
    synchronized Set<String> approved(){return new HashSet<>(approved);}
    synchronized boolean eligible(String pkg){return enabled()&&approved.contains(pkg)&&allowedPackage(pkg);}
    synchronized void setApproved(Set<String> next){
        Set<String> clean=new HashSet<>();
        for(String p:next)if(allowedPackage(p)&&clean.size()<MAX_APPS)clean.add(p);
        for(String p:new ArrayList<>(keys(apps)))if(!clean.contains(p))apps.remove(p);
        approved.clear();approved.addAll(clean);prefs.edit().putStringSet("approved",new HashSet<>(approved)).apply();
        resetContext();dirty=true;flush(true);
    }
    synchronized void resetContext(){previousPkg="";previousState="";pendingKey="";pendingFrom="";previousAt=0;pendingAt=0;}
    synchronized void clear(){for(String k:keys(apps))apps.remove(k);resetContext();dirty=true;flush(true);}
    static List<String> keys(JSONObject o){List<String> a=new ArrayList<>();if(o!=null)for(Iterator<String> it=o.keys();it.hasNext();)a.add(it.next());return a;}
    static JSONObject obj(JSONObject o,String k){JSONObject x=o.optJSONObject(k);return x==null?new JSONObject():x;}
    static void put(JSONObject o,String k,Object v){try{o.put(k,v);}catch(JSONException e){throw new IllegalStateException(e);}}
    static int inc(int x){return Math.min(10000,x+1);}
    private static long now(){return System.currentTimeMillis();}
    private long version(String pkg){try{return context.getPackageManager().getPackageInfo(pkg,0).getLongVersionCode();}catch(Exception e){return -1;}}
    private void prune(){
        long n=now();for(String p:keys(apps)){
            JSONObject a=apps.optJSONObject(p);
            if(a==null||!approved.contains(p)||!allowedPackage(p)||n-a.optLong("stamp")>TTL||a.optLong("stamp")>n+60000||a.optLong("version",-1)!=version(p)){
                apps.remove(p);dirty=true;continue;
            }
            JSONObject states=obj(a,"states"),edges=obj(a,"edges");
            for(String s:keys(states))if(n-obj(states,s).optLong("stamp")>TTL){states.remove(s);dirty=true;}
            for(String e:keys(edges)){JSONObject r=obj(edges,e);if(!states.has(r.optString("from"))||!states.has(r.optString("to"))||n-r.optLong("stamp")>TTL){edges.remove(e);dirty=true;}}
            if(states.length()==0){apps.remove(p);dirty=true;}
        }
        trim(apps,MAX_APPS);
    }
    private static void trim(JSONObject o,int cap){while(o.length()>cap){String oldest=null;long stamp=Long.MAX_VALUE;for(String k:keys(o)){long t=obj(o,k).optLong("stamp");if(oldest==null||t<stamp){oldest=k;stamp=t;}}if(oldest==null)break;o.remove(oldest);}}
    synchronized void flush(boolean force){if(!dirty||(!force&&SystemClock.elapsedRealtime()-lastWrite<4000))return;lastWrite=SystemClock.elapsedRealtime();prefs.edit().putString("maps",apps.toString()).apply();dirty=false;}

    static final class Node {
        final String key,label,role,parent,resource;final boolean click,selected;
        Node(String k,String l,String r,String p,String id,boolean c,boolean s){key=k;label=l;role=r;parent=p;resource=id;click=c;selected=s;}
        JSONObject json(){return HubService.object("id",key,"label",label,"role",role,"parent",parent,"resource_key",resource,"clickable",click,"selected",selected);}
    }
    static final class Frame implements AutoCloseable {
        final String pkg;final int window;final Map<String,Node> nodes=new TreeMap<>();
        final Map<String,AccessibilityNodeInfo> targets=new HashMap<>();
        final Set<String> ambiguous=new HashSet<>();
        int visited;boolean incomplete,unsafe;String id="";
        Frame(String p,int w){pkg=p;window=w;}
        void add(Node n,AccessibilityNodeInfo raw){
            if(ambiguous.contains(n.key))return;
            if(nodes.containsKey(n.key)){nodes.remove(n.key);AccessibilityNodeInfo old=targets.remove(n.key);if(old!=null)old.recycle();ambiguous.add(n.key);return;}
            if(nodes.size()>=MAX_NODES){incomplete=true;return;}
            nodes.put(n.key,n);if(n.click)targets.put(n.key,AccessibilityNodeInfo.obtain(raw));
        }
        void finish(){
            if(incomplete||unsafe||nodes.isEmpty())return;
            StringBuilder s=new StringBuilder(pkg);
            for(Node n:nodes.values())s.append('|').append(n.key).append(':').append(n.selected);
            id=UiAtlas.digest(s.toString());
        }
        public void close(){for(AccessibilityNodeInfo n:targets.values())n.recycle();targets.clear();}
    }
    private static boolean sensitive(AccessibilityNodeInfo n){return n.isPassword()||(Build.VERSION.SDK_INT>=34&&n.isAccessibilityDataSensitive());}
    private static String role(AccessibilityNodeInfo n){String r=String.valueOf(n.getClassName());return r.matches("(android|androidx)\\.[A-Za-z0-9_.$]{1,90}")?r:"custom";}
    private static String resource(AccessibilityNodeInfo n,String pkg){
        String id=n.getViewIdResourceName();if(id==null||!id.startsWith(pkg+":id/"))return "";
        String suffix=id.substring(pkg.length()+4);
        // IDs may encode private data. Do not retain unknown IDs (even hashed).
        return CHROME_IDS.contains(suffix)||suffix.matches("(?i)(menu|toolbar|navigation|nav|tab|action|button|btn|icon|search|back|close|home|alarm|timer|stopwatch|world_clock|calculator|converter)(_[a-z]{1,14}){0,2}")&&suffix.length()<=40?UiAtlas.digest(id):"";
    }
    private static boolean chrome(String pkg){return pkg.equals("com.android.chrome")||pkg.startsWith("com.chrome.");}
    private static boolean excludedBranch(AccessibilityNodeInfo n,String pkg,String role){
        String raw=String.valueOf(n.getClassName()).toLowerCase(Locale.ROOT);
        String id=String.valueOf(n.getViewIdResourceName()).toLowerCase(Locale.ROOT);
        if(n.isEditable()||sensitive(n)||raw.contains("webview")||raw.contains("webkit")||raw.contains("recyclerview")||raw.contains("viewpager")||raw.contains("scrollview")||raw.contains("gridview")||raw.contains("listview")||n.isScrollable()){
            // Chrome's native menu can be a ListView; only exact built-in menu container IDs qualify.
            if(chrome(pkg)&&(id.equals(pkg+":id/app_menu_list")||id.equals(pkg+":id/list_menu")||id.equals(pkg+":id/app_menu"))&&!n.isEditable()&&!sensitive(n)&&!raw.contains("web"))return false;
            return true;
        }
        if(id.matches(".*(conversation|message|chat_list|feed|timeline|web_content|webview|compositor|account|credential|password|suggestion|autocomplete|history_list|bookmark_list|download_list|profile|contact|notification|payment|address_list).*"))return true;
        return chrome(pkg)&&role.equals("custom")&&n.getChildCount()>0;
    }
    private static String safeLabel(AccessibilityNodeInfo n){
        // Fixed vocabulary only; never read editable values or arbitrary child content.
        String d=norm(n.getContentDescription());return d.isEmpty()?norm(n.getText()):d;
    }
    static Frame capture(AccessibilityNodeInfo root,String pkg,long deadline){
        Frame f=new Frame(pkg,root.getWindowId());
        try{walk(root,f,"","",0,deadline);f.finish();return f;}
        catch(RuntimeException e){f.incomplete=true;f.id="";return f;}
    }
    private static void walk(AccessibilityNodeInfo n,Frame f,String parent,String ancestry,int depth,long deadline){
        if(f.incomplete)return;
        if(++f.visited>360||depth>20||SystemClock.elapsedRealtime()>=deadline){f.incomplete=true;return;}
        if(n.getWindowId()!=f.window||!f.pkg.equals(String.valueOf(n.getPackageName()))||sensitive(n)||!n.isVisibleToUser())return;
        String r=role(n);
        if(excludedBranch(n,f.pkg,r))return;
        String id=resource(n,f.pkg),label=safeLabel(n);
        boolean click=n.isEnabled()&&n.isClickable()&&!n.isEditable();
        // Keep only semantic controls and recognized structural containers.
        boolean container=!id.isEmpty()&&n.getChildCount()>0&&!click;
        boolean control=click&&!label.isEmpty()&&!r.equals("custom");
        // Chrome controls in native app chrome only: known resource or known native menu role.
        if(chrome(f.pkg)&&control&&id.isEmpty()&&!r.equals("android.widget.LinearLayout")&&!r.equals("android.widget.TextView"))control=false;
        String next=parent,chain=ancestry;
        if(container||control){
            String key=UiAtlas.digest(f.pkg+"|"+parent+"|"+ancestry+"|"+r+"|"+id+"|"+(control?label:""));
            f.add(new Node(key,control?label:"",r,parent,id,control,control&&n.isSelected()),n);
            next=key;chain="";
        }else if(!r.equals("custom")){chain=ancestry+"/"+r;if(chain.length()>200)chain=chain.substring(chain.length()-200);}
        for(int i=0;i<n.getChildCount();i++){
            if(f.incomplete)return;
            AccessibilityNodeInfo child=n.getChild(i);if(child==null)continue;
            try{walk(child,f,next,chain,depth+1,deadline);}finally{child.recycle();}
        }
    }
    synchronized String observe(Frame f){
        if(!eligible(f.pkg)||f.id.isEmpty()){resetContext();return "";}
        long clock=SystemClock.elapsedRealtime(),stamp=now();long v=version(f.pkg);if(v<0)return "";
        JSONObject a=apps.optJSONObject(f.pkg);
        if(a==null||a.optLong("version",-1)!=v){a=HubService.object("version",v,"states",new JSONObject(),"edges",new JSONObject());put(apps,f.pkg,a);}
        JSONObject states=obj(a,"states"),edges=obj(a,"edges");
        JSONObject state=states.optJSONObject(f.id);
        boolean visit=!f.pkg.equals(previousPkg)||!f.id.equals(previousState);
        // A state visit, not every content-change event, is evidence. Periodic
        // samples count at most once per 15 seconds while the state remains.
        boolean sample=visit||state==null||clock-previousAt>=15000;
        if(state==null){state=HubService.object("seen",0,"nodes",new JSONObject());put(states,f.id,state);}
        if(sample){
            put(state,"seen",inc(state.optInt("seen")));put(state,"stamp",stamp);
            JSONObject ns=obj(state,"nodes");
            for(Node node:f.nodes.values()){
                JSONObject old=ns.optJSONObject(node.key);JSONObject row=node.json();
                put(row,"seen",inc(old==null?0:old.optInt("seen")));put(ns,node.key,row);
            }
            put(state,"nodes",ns);previousAt=clock;dirty=true;
        }
        if(visit&&previousPkg.equals(f.pkg)&&pendingFrom.equals(previousState)&&!pendingKey.isEmpty()&&clock-pendingAt<=4000&&states.has(pendingFrom)){
            JSONObject src=obj(states,pendingFrom);
            if(obj(src,"nodes").has(pendingKey)){
                String ek=UiAtlas.digest(pendingFrom+"|"+pendingKey+"|"+f.id);
                JSONObject e=edges.optJSONObject(ek);if(e==null)e=HubService.object("from",pendingFrom,"action",pendingKey,"to",f.id,"seen",0,"verified",0,"failed",0);
                put(e,"seen",inc(e.optInt("seen")));put(e,"stamp",stamp);put(edges,ek,e);dirty=true;
            }
        }
        if(visit||clock-pendingAt>4000){pendingKey="";pendingFrom="";}
        put(a,"stamp",stamp);put(a,"states",states);put(a,"edges",edges);
        previousPkg=f.pkg;previousState=f.id;
        trim(states,MAX_STATES);trim(edges,MAX_EDGES);trim(apps,MAX_APPS);
        // Remove dangling edges immediately, and expire old/incompatible maps.
        for(String e:keys(edges)){JSONObject r=obj(edges,e);if(!states.has(r.optString("from"))||!states.has(r.optString("to")))edges.remove(e);}
        flush(false);return f.id;
    }
    synchronized void action(Frame f,AccessibilityNodeInfo source){
        if(!eligible(f.pkg)||f.id.isEmpty()||!f.pkg.equals(previousPkg)||!f.id.equals(previousState))return;
        String match="";
        for(Map.Entry<String,AccessibilityNodeInfo> e:f.targets.entrySet()){
            if(e.getValue().equals(source)){if(!match.isEmpty())return;match=e.getKey();}
        }
        if(!match.isEmpty()){pendingFrom=f.id;pendingKey=match;pendingAt=SystemClock.elapsedRealtime();}
    }
    private static double confidence(int n,int d){return (n+1.0)/(d+2.0);}
    synchronized JSONObject catalog(boolean remote){
        if(remote&&(!enabled()||!sharing()))return HubService.object("ok",false,"error_code","MAP_SHARING_DISABLED","error","Enable structural map sharing locally");
        prune();JSONArray out=new JSONArray();
        for(String pkg:keys(apps)){JSONObject a=obj(apps,pkg);out.put(HubService.object("package_id",pkg,"states",obj(a,"states").length(),"transitions",obj(a,"edges").length()));}
        flush(false);return HubService.object("ok",true,"apps",out,"historical_only",true);
    }
    synchronized JSONObject read(String pkg,boolean remote){
        if(remote&&(!eligible(pkg)||!sharing()))return HubService.object("ok",false,"error_code","MAP_SHARING_DISABLED","error","App map is not locally approved for sharing");
        prune();JSONObject a=apps.optJSONObject(pkg);if(a==null)return HubService.object("ok",false,"error_code","MAP_NOT_LEARNED","error","No structural observations yet");
        JSONObject states=obj(a,"states"),edges=obj(a,"edges");JSONArray ss=new JSONArray(),ee=new JSONArray();
        // Global presence is reported separately from state-local support:
        // menu controls may be permanent in their own state, not globally visible.
        Map<String,Integer> occurrences=new HashMap<>();int total=0;
        for(String s:keys(states)){JSONObject st=obj(states,s);int n=st.optInt("seen");total+=n;for(String k:keys(obj(st,"nodes")))occurrences.put(k,occurrences.getOrDefault(k,0)+obj(obj(st,"nodes"),k).optInt("seen"));}
        for(String s:keys(states)){
            JSONObject st=obj(states,s),ns=obj(st,"nodes");JSONArray nn=new JSONArray();int visits=st.optInt("seen");
            for(String k:keys(ns)){JSONObject n=obj(ns,k);try{JSONObject copy=new JSONObject(n.toString());put(copy,"state_support",confidence(n.optInt("seen"),visits));put(copy,"global_support",confidence(occurrences.getOrDefault(k,0),total));put(copy,"stable",visits>=2&&n.optInt("seen")>=2);nn.put(copy);}catch(JSONException ignored){}}
            ss.put(HubService.object("id",s,"visits",visits,"nodes",nn,"stable",visits>=2));
        }
        for(String k:keys(edges)){JSONObject e=obj(edges,k);int competing=0;for(String other:keys(edges)){JSONObject o=obj(edges,other);if(o.optString("from").equals(e.optString("from"))&&o.optString("action").equals(e.optString("action")))competing+=o.optInt("seen")+o.optInt("verified");}
            int evidence=e.optInt("seen")+e.optInt("verified"),bad=e.optInt("failed");
            ee.put(HubService.object("id",k,"from",e.optString("from"),"action",e.optString("action"),"to",e.optString("to"),"observations",e.optInt("seen"),"verified",e.optInt("verified"),"failed",bad,"confidence",confidence(evidence,competing+bad),"candidate",evidence<2));
        }
        flush(false);return HubService.object("ok",true,"package_id",pkg,"states",ss,"edges",ee,"historical_only",true,"confidence_is_heuristic",true);
    }
    synchronized boolean canStep(String pkg,String from,String action,String to){
        if(!eligible(pkg)||!sharing())return false;
        prune();JSONObject a=obj(apps,pkg),ss=obj(a,"states"),es=obj(a,"edges"),s=obj(ss,from),n=obj(obj(s,"nodes"),action);
        if(!ss.has(to)||s.optInt("seen")<2||n.optInt("seen")<2||!n.optBoolean("clickable")||!REPLAY.contains(n.optString("label")))return false;
        // Limit automatic replay to well understood benign app navigation.
        if(!(chrome(pkg)||pkg.equals("com.android.deskclock")||pkg.equals("com.google.android.deskclock")||pkg.equals("com.miui.calculator")))return false;
        JSONObject e=obj(es,UiAtlas.digest(from+"|"+action+"|"+to));
        if(e.optInt("seen")+e.optInt("verified")<2||e.optInt("failed")>e.optInt("verified"))return false;
        for(String k:keys(es)){JSONObject other=obj(es,k);if(other.optString("from").equals(from)&&other.optString("action").equals(action)&&!other.optString("to").equals(to)&&other.optInt("seen")>0)return false;}
        return true;
    }
    synchronized void feedback(String pkg,String from,String action,String to,boolean ok){
        if(!eligible(pkg))return;
        JSONObject a=obj(apps,pkg),e=obj(obj(a,"edges"),UiAtlas.digest(from+"|"+action+"|"+to));
        if(e.length()==0)return;String k=ok?"verified":"failed";put(e,k,inc(e.optInt(k)));put(e,"stamp",now());dirty=true;flush(true);
    }
}
