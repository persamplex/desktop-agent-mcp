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
    private final Map<String,Long> versionCache=new HashMap<>();
    private long versionCacheAt;
    static final int MAX_APPS=48,MAX_STATES=20,MAX_NODES=48,MAX_EDGES=64;
    static final long TTL=30L*86400000L;
    // Static UI vocabulary; content is not retained even if it recurs.
    private static final Set<String> NAV=new HashSet<>(Arrays.asList(
      "back","close","cancel","search","search or type web address","search for country or city","settings","menu","more options",
      "customize and control google chrome","new tab","open the home page","history","downloads","bookmarks","recent tabs",
      "find in page","new incognito tab","desktop site","reload","refresh","home","tabs","tab switcher","close tab",
      "alarm","timer","stopwatch","world clock","add clock","calculator","converter","finance",
      "clear","equals","plus","minus","multiply","divide","percent","reset","start","pause","resume","stop",
      "navigation menu","open navigation drawer","close navigation drawer","filter","sort","view","list","grid","next","previous",
      "open navigation menu","open menu","navigate up","search and explore","explore","reels","profile","notifications","activity","inbox","direct messages","new message","new chat","compose","chats","calls","contacts","saved messages","archived chats","خانه","تماس ها","گفتگوها",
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
    private static final Set<String> STATIC_IDS=new HashSet<>(Arrays.asList(
      "toolbar","toolbar_container","toolbar_phone","toolbar_buttons","top_app_bar","bottom_navigation","bottom_nav","navigation_bar","navigation_view","nav_view","navigation_drawer","drawer_layout","action_bar","action_bar_container","action_menu","menu","app_menu","app_menu_list","list_menu","menu_list","menu_button","menu_item","menu_item_text","overflow","overflow_button","home_button","back_button","close_button","search_button","search_icon","tab_switcher_button","tab_layout","tabs","tab_bar","tab_strip","alarm","timer","stopwatch","world_clock","alarm_tab","timer_tab","stopwatch_tab","world_clock_tab","tab_alarm","tab_timer","tab_stopwatch","tab_world_clock","calculator","converter","finance","button_clear","button_equals","clear","equals","location_bar"
    ));
    private static final Set<String> ANCHORS=new HashSet<>(Arrays.asList("toolbar","toolbar_container","toolbar_phone","toolbar_buttons","top_app_bar","bottom_navigation","bottom_nav","navigation_bar","navigation_view","nav_view","navigation_drawer","drawer_layout","action_bar","action_bar_container","action_menu","menu","app_menu","app_menu_list","list_menu","menu_list","tab_layout","tabs","tab_bar","tab_strip","location_bar"));
    private static final Set<String> EXTRA_ANCHORS=new HashSet<>(Arrays.asList("action_bar_root","action_bar_view","action_bar_buttons","action_bar_container","tab_bar","tab_bar_container","bottom_tab_bar","bottom_navigation_bar","bottom_navigation_container","bottom_nav_bar","nav_bar","navigation_container","navigation_panel","drawer_menu","top_bar","top_toolbar","toolbar_root"));
    private String previousPkg="",previousState="",pendingKey="",pendingFrom="";
    private long previousAt,pendingAt,lastWrite;
    private int previousWindow=-1;
    private final Handler writer=new Handler(Looper.getMainLooper());
    private final Runnable writeLater=()->flush(true);
    private boolean dirty;
    private AppMap(Context c){
        context=c.getApplicationContext();prefs=context.getSharedPreferences("structural_app_map_v1",Context.MODE_PRIVATE);
        context.getSharedPreferences("clock_teaching_v1",Context.MODE_PRIVATE).edit().clear().apply();
        // One-time settings migration to automatic structural learning. No
        // raw screen content, account data, or sensitive branches are added.
        if(!prefs.getBoolean("automatic_v2",false)){
            prefs.edit().remove("approved").putBoolean("automatic_v2",true)
                .putBoolean("enabled",true).putBoolean("sharing",true).apply();
        }
        JSONObject loaded;try{loaded=new JSONObject(prefs.getString("maps","{}"));}catch(Exception e){loaded=new JSONObject();}apps=loaded;
        prune();
    }
    static String norm(CharSequence t){
        if(t==null||t.length()>100)return "";
        String s=t.toString().trim().toLowerCase(Locale.ROOT).replace('ي','ی').replace('ك','ک').replace('\u200c',' ').replaceAll("\\s+"," ");
        return NAV.contains(s)?s:StructuralPolicy.description(s);
    }
    static boolean allowedPackage(String p){
        if(p==null||!p.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")||p.length()>255)return false;
        String s=p.toLowerCase(Locale.ROOT);
        // High-risk categories are denied, even if selected locally.
        return !(s.contains("systemui")||s.contains("settings")||s.contains("permission")||s.contains("packageinstaller")||s.contains("credential")||s.contains("password")||s.contains("authenticator")||s.contains("bank")||s.contains("wallet")||s.contains("payment")||s.contains("finance")||s.contains("crypto")||s.contains("health")||s.contains("medical")||s.contains("vpn")||s.contains("auth")||s.contains("inputmethod")||s.contains("keyboard")||s.contains("launcher")||s.contains("securitycenter")||s.contains("desktopagent")||s.startsWith("io.persamplex.agent"));
    }
    synchronized boolean enabled(){return prefs.getBoolean("enabled",true);}
    synchronized void setEnabled(boolean on){prefs.edit().putBoolean("enabled",on).apply();resetContext();}
    synchronized boolean sharing(){return prefs.getBoolean("sharing",true);}
    synchronized void setSharing(boolean on){prefs.edit().putBoolean("sharing",on).apply();}
    synchronized boolean eligible(String pkg){return enabled()&&allowedPackage(pkg)&&version(pkg)>=0;}
    synchronized void resetContext(){previousPkg="";previousState="";pendingKey="";pendingFrom="";previousAt=0;pendingAt=0;previousWindow=-1;}
    synchronized void clear(){for(String k:keys(apps))apps.remove(k);resetContext();dirty=true;flush(true);}
    static List<String> keys(JSONObject o){List<String> a=new ArrayList<>();if(o!=null)for(Iterator<String> it=o.keys();it.hasNext();)a.add(it.next());return a;}
    static JSONObject obj(JSONObject o,String k){JSONObject x=o.optJSONObject(k);return x==null?new JSONObject():x;}
    static void put(JSONObject o,String k,Object v){try{o.put(k,v);}catch(JSONException e){throw new IllegalStateException(e);}}
    static int inc(int x){return Math.min(10000,x+1);}
    private static long now(){return System.currentTimeMillis();}
    private long version(String pkg){
        long t=SystemClock.elapsedRealtime();
        if(t-versionCacheAt>30000||versionCache.size()>128){versionCache.clear();versionCacheAt=t;}
        Long cached=versionCache.get(pkg);if(cached!=null)return cached;
        long v=-1;
        try{
            PackageManager pm=context.getPackageManager();
            // Only launchable installed apps; system/service overlays do not qualify.
            if(pm.getLaunchIntentForPackage(pkg)!=null)v=pm.getPackageInfo(pkg,0).getLongVersionCode();
        }catch(Exception ignored){}
        versionCache.put(pkg,v);return v;
    }
    private void prune(){
        long n=now();for(String p:keys(apps)){
            JSONObject a=apps.optJSONObject(p);
            if(a==null||!allowedPackage(p)||version(p)<0||n-a.optLong("stamp")>TTL||a.optLong("stamp")>n+60000||a.optLong("version",-1)!=version(p)){
                apps.remove(p);dirty=true;continue;
            }
            JSONObject states=obj(a,"states"),edges=obj(a,"edges");
            for(String s:keys(states))if(n-obj(states,s).optLong("stamp")>TTL){states.remove(s);dirty=true;}
            for(String e:keys(edges)){JSONObject r=obj(edges,e);if(!states.has(r.optString("from"))||!states.has(r.optString("to"))||n-r.optLong("stamp")>TTL){edges.remove(e);dirty=true;}}
            if(states.length()==0&&!a.has("coverage")){apps.remove(p);dirty=true;}
        }
        trim(apps,MAX_APPS);
    }
    private static void trim(JSONObject o,int cap){while(o.length()>cap){String oldest=null;long stamp=Long.MAX_VALUE;for(String k:keys(o)){long t=obj(o,k).optLong("stamp");if(oldest==null||t<stamp){oldest=k;stamp=t;}}if(oldest==null)break;o.remove(oldest);}}
    synchronized void flush(boolean force){if(!dirty)return;if(!force&&SystemClock.elapsedRealtime()-lastWrite<8000){if(!writer.hasCallbacks(writeLater))writer.postDelayed(writeLater,8000);return;}writer.removeCallbacks(writeLater);lastWrite=SystemClock.elapsedRealtime();prefs.edit().putString("maps",apps.toString()).apply();dirty=false;}

    static final class Node {
        final String key,label,role,parent,resource;final boolean click,selected;final String kind;
        Node(String k,String l,String r,String p,String id,boolean c,boolean s){this(k,l,r,p,id,c,s,"native");}
        Node(String k,String l,String r,String p,String id,boolean c,boolean s,String kind){key=k;label=l;role=r;parent=p;resource=id;click=c;selected=s;this.kind=kind;}
        JSONObject json(){return HubService.object("id",key,"label",label,"role",role,"parent",parent,"resource_key",resource,"clickable",click,"selected",selected,"kind",kind);}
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
            if(unsafe||nodes.isEmpty())return;
            boolean removed;
            do{removed=false;for(String k:new ArrayList<>(nodes.keySet())){
                Node n=nodes.get(k);if(!n.parent.isEmpty()&&!nodes.containsKey(n.parent)){nodes.remove(k);AccessibilityNodeInfo old=targets.remove(k);if(old!=null)old.recycle();incomplete=true;removed=true;}
            }}while(removed);
            if(nodes.isEmpty())return;
            StringBuilder s=new StringBuilder(pkg);if(incomplete)s.append("|partial");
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
        return STATIC_IDS.contains(suffix)||EXTRA_ANCHORS.contains(suffix)||StructuralPolicy.safeResource(suffix)||(chrome(pkg)&&CHROME_IDS.contains(suffix)&&!Arrays.asList("content","row","text","title","icon","button").contains(suffix))?UiAtlas.digest(id):"";
    }
    private static boolean chrome(String pkg){return pkg.equals("com.android.chrome")||pkg.startsWith("com.chrome.");}
    private static boolean excludedBranch(AccessibilityNodeInfo n,String pkg,String role){
        String raw=String.valueOf(n.getClassName()).toLowerCase(Locale.ROOT);
        String id=String.valueOf(n.getViewIdResourceName()).toLowerCase(Locale.ROOT);
        if(n.isEditable()||sensitive(n)||raw.contains("webview")||raw.contains("webkit")||raw.contains("recyclerview")||raw.contains("viewpager")||raw.contains("scrollview")||raw.contains("gridview")||raw.contains("listview")||n.isScrollable()){
            // Chrome's native menu can be a ListView; only exact built-in menu container IDs qualify.
            if(chrome(pkg)&&(id.equals(pkg+":id/app_menu_list")||id.equals(pkg+":id/list_menu")||id.equals(pkg+":id/app_menu")||id.equals(pkg+":id/menu_list"))&&!n.isEditable()&&!sensitive(n)&&!raw.contains("web"))return false;
            return true;
        }
        // A fixed native navigation ID (e.g. feed_tab or profile_tab)
        // is not the feed/profile content. Never exempt a scrollable branch.
        String suffix=id.startsWith(pkg.toLowerCase(Locale.ROOT)+":id/")?id.substring(pkg.length()+4):"";
        if(!StructuralPolicy.safeResource(suffix)&&suffix.matches(".*(conversation|message|chat_list|feed|timeline|web_content|webview|compositor|account|credential|password|suggestion|autocomplete|history_list|bookmark_list|download_list|profile|contact|notification|payment|address_list).*"))return true;
        return chrome(pkg)&&role.equals("custom")&&n.getChildCount()>0;
    }
    private static String safeLabel(AccessibilityNodeInfo n){
        if(n.isEditable()||sensitive(n))return "";
        String d=norm(n.getContentDescription());if(!d.isEmpty())return d;
        d=norm(n.getText());if(!d.isEmpty())return d;
        // A native clickable menu row often exposes its label on a single
        // TextView child. Only fixed vocabulary, not arbitrary event text.
        if(!n.isClickable()||n.getChildCount()>6)return "";
        String found="";
        for(int i=0;i<n.getChildCount();i++){
            AccessibilityNodeInfo child=n.getChild(i);if(child==null)continue;
            try{
                if(child.isEditable()||sensitive(child)||!"android.widget.TextView".equals(String.valueOf(child.getClassName())))continue;
                String candidate=norm(child.getText());if(candidate.isEmpty())continue;
                if(!found.isEmpty()&&!found.equals(candidate))return "";
                found=candidate;
            }finally{child.recycle();}
        }
        return found;
    }
    private static boolean anchor(AccessibilityNodeInfo n,String pkg){
        String id=n.getViewIdResourceName();return id!=null&&id.startsWith(pkg+":id/")&&(ANCHORS.contains(id.substring(pkg.length()+4))||EXTRA_ANCHORS.contains(id.substring(pkg.length()+4)));
    }
    private static boolean contentBranch(AccessibilityNodeInfo n,String pkg){
        String raw=String.valueOf(n.getClassName()).toLowerCase(Locale.ROOT);
        String id=n.getViewIdResourceName(),suffix=id!=null&&id.startsWith(pkg+":id/")?id.substring(pkg.length()+4).toLowerCase(Locale.ROOT):"";
        return n.isEditable()||sensitive(n)||raw.contains("webview")||raw.contains("webkit")||
            (!StructuralPolicy.safeResource(suffix)&&suffix.matches(".*(conversation|message|chat_list|feed|timeline|web_content|webview|compositor|account|credential|password|suggestion|autocomplete|history_list|bookmark_list|download_list|profile|contact|notification|payment|address_list).*"));
    }
    private static final class RowEvidence {
        String label="";boolean bad;int visited;
        void label(CharSequence text){
            if(text==null||text.length()==0)return;
            String value=StructuralPolicy.description(text);
            if(value.isEmpty()||(!label.isEmpty()&&!label.equals(value)))bad=true;
            else label=value;
        }
    }
    private static void rowEvidence(AccessibilityNodeInfo n,String pkg,int window,int depth,long deadline,RowEvidence result){
        if(result.bad)return;
        if(++result.visited>12||depth>3||SystemClock.elapsedRealtime()>=deadline||n.getWindowId()!=window||
            !pkg.equals(String.valueOf(n.getPackageName()))||!n.isVisibleToUser()||contentBranch(n,pkg)||n.isScrollable()){
            result.bad=true;return;
        }
        String raw=String.valueOf(n.getClassName()).toLowerCase(Locale.ROOT);
        if(raw.contains("recyclerview")||raw.contains("listview")||raw.contains("scrollview")||raw.contains("viewpager")||raw.contains("gridview")||
            (depth>0&&n.isClickable())){result.bad=true;return;}
        result.label(n.getContentDescription());result.label(n.getText());
        int count=n.getChildCount();
        if(count>6){result.bad=true;return;}
        for(int i=0;i<count&&!result.bad;i++){
            AccessibilityNodeInfo child=n.getChild(i);if(child==null){result.bad=true;break;}
            try{rowEvidence(child,pkg,window,depth+1,deadline,result);}finally{child.recycle();}
        }
    }
    private static String rowLabel(AccessibilityNodeInfo row,String pkg,int window,long deadline){
        if(!row.isEnabled()||!row.isClickable()||!StructuralPolicy.rowRole(role(row)))return "";
        RowEvidence result=new RowEvidence();rowEvidence(row,pkg,window,0,deadline,result);
        return result.bad?"":result.label;
    }
    // A group of fixed navigation siblings is an advisory structural anchor.
    // Unknown/ambiguous rows never enter the graph; no positional IDs.
    private static boolean collectGroup(AccessibilityNodeInfo n,Frame f,String parent,String ancestry,long deadline,boolean scroll){
        if(contentBranch(n,f.pkg)||n.isClickable()||n.getChildCount()<3||n.getChildCount()>12)return false;
        String r=role(n);
        if(scroll&&!r.equals("android.widget.ScrollView"))return false;
        if(!scroll&&!(r.equals("android.widget.FrameLayout")||r.equals("android.widget.LinearLayout")||r.equals("android.widget.RelativeLayout")||r.equals("android.view.View")||r.equals("custom")))return false;
        List<AccessibilityNodeInfo> rows=new ArrayList<>();List<String> labels=new ArrayList<>();List<Integer> retained=new ArrayList<>();
        try{
            for(int i=0;i<n.getChildCount();i++){
                if(SystemClock.elapsedRealtime()>=deadline)return false;
                AccessibilityNodeInfo child=n.getChild(i);if(child==null)return false;
                rows.add(child);String label=rowLabel(child,f.pkg,f.window,deadline);
                // Unknown labels are never copied. Only a simple fixed-label
                // subset with strong menu evidence may survive.
                if(!label.isEmpty()){retained.add(i);labels.add(label);}
            }
            boolean menu=StructuralPolicy.menuSubset(labels,rows.size(),scroll);
            boolean tabs=!scroll&&labels.size()==rows.size()&&StructuralPolicy.tabGroup(labels);
            if(!menu&&!tabs)return false;
            String kind=menu?"menu_group":"tab_group";
            List<String> sorted=new ArrayList<>(labels);Collections.sort(sorted);
            String key=UiAtlas.digest(f.pkg+"|"+parent+"|"+ancestry+"|"+r+"|"+kind+"|"+String.join("|",sorted));
            f.add(new Node(key,"",r,parent,"",false,false,kind),n);
            for(int i=0;i<retained.size();i++){
                AccessibilityNodeInfo child=rows.get(retained.get(i));String label=labels.get(i),role=role(child),resource=resource(child,f.pkg);
                String childKey=UiAtlas.digest(f.pkg+"|"+key+"|"+role+"|"+resource+"|"+label);
                f.add(new Node(childKey,label,role,key,resource,true,child.isSelected(),"inferred_row"),child);
            }
            return true;
        }finally{for(AccessibilityNodeInfo row:rows)row.recycle();}
    }
    private static boolean clock(String pkg){return pkg.equals("com.android.deskclock")||pkg.equals("com.google.android.deskclock");}
    private static boolean clockTab(String label){return Arrays.asList("alarm","timer","stopwatch","world clock").contains(label);}
    private static final class ScanItem {
        final AccessibilityNodeInfo node;final String parent,ancestry;final boolean trusted;final int depth;
        ScanItem(AccessibilityNodeInfo n,String p,String a,boolean t,int d){node=n;parent=p;ancestry=a;trusted=t;depth=d;}
    }
    static Frame capture(AccessibilityNodeInfo root,String pkg,long deadline){
        Frame f=new Frame(pkg,root.getWindowId());
        ArrayDeque<ScanItem> queue=new ArrayDeque<>();
        queue.add(new ScanItem(AccessibilityNodeInfo.obtain(root),"","",false,0));
        try{
            while(!queue.isEmpty()){
                if(f.visited>=500||SystemClock.elapsedRealtime()>=deadline){f.incomplete=true;break;}
                ScanItem item=queue.removeFirst();f.visited++;
                try{walkOne(item,f,queue,deadline);}finally{item.node.recycle();}
            }
            f.finish();return f;
        }catch(RuntimeException e){f.incomplete=true;f.id="";return f;}
        finally{while(!queue.isEmpty())queue.removeFirst().node.recycle();}
    }
    private static void walkOne(ScanItem item,Frame f,ArrayDeque<ScanItem> queue,long deadline){
        AccessibilityNodeInfo n=item.node;
        String parent=item.parent,ancestry=item.ancestry;boolean trusted=item.trusted;int depth=item.depth;
        if(depth>26){f.incomplete=true;return;}
        if(n.getWindowId()!=f.window||!f.pkg.equals(String.valueOf(n.getPackageName()))||sensitive(n)||!n.isVisibleToUser())return;
        String r=role(n);
        boolean excluded=excludedBranch(n,f.pkg,r);
        // Keep the existing native Chrome menu exception. For unknown
        // ScrollViews require all rows to meet the strict menu signature.
        if(excluded){
            if(r.equals("android.widget.ScrollView")&&!chrome(f.pkg))collectGroup(n,f,parent,ancestry,Math.min(deadline,SystemClock.elapsedRealtime()+45),true);
            return;
        }
        if(!chrome(f.pkg)&&collectGroup(n,f,parent,ancestry,Math.min(deadline,SystemClock.elapsedRealtime()+35),false))return;
        String id=resource(n,f.pkg),label=safeLabel(n);
        String rawId=n.getViewIdResourceName(),suffix=rawId!=null&&rawId.startsWith(f.pkg+":id/")?rawId.substring(f.pkg.length()+4):"";
        String fixed=StructuralPolicy.resourceLabel(suffix),description=StructuralPolicy.description(n.getContentDescription());
        if(label.isEmpty())label=description.isEmpty()?fixed:description;
        boolean click=n.isEnabled()&&n.isClickable()&&!n.isEditable();
        // Keep only semantic controls and recognized structural containers.
        boolean structural=anchor(n,f.pkg);
        boolean container=structural&&!id.isEmpty()&&n.getChildCount()>0&&!click;
        boolean nativeControl=!r.equals("custom")&&(r.endsWith("Button")||r.endsWith("TextView")||r.endsWith("LinearLayout")||r.endsWith("FrameLayout")||r.endsWith("Switch")||r.endsWith("CheckBox"));
        // Unidentified content is not learned. Permit only explicit static
        // resource controls, native navigation container descendants, or the
        // four known clock tabs. Web/list branches were already excluded.
        boolean generic=!chrome(f.pkg)&&StructuralPolicy.genericNavigation(r,description,n.getChildCount()==0);
        if(!chrome(f.pkg)&&n.getChildCount()==0&&r.endsWith("Button")&&!StructuralPolicy.description(label).isEmpty())generic=true;
        // Generic semantic controls are candidates for the app graph, not
        // new replay permissions. Known static IDs cover unlabeled icon tabs.
        boolean control=click&&!label.isEmpty()&&((nativeControl||r.equals("android.view.View")||r.equals("android.widget.ImageView"))&&
            (!id.isEmpty()||trusted||clock(f.pkg)&&clockTab(label))||generic||(!fixed.isEmpty()&&n.getChildCount()==0));
        boolean inferred=false;
        if(!control&&click&&!chrome(f.pkg)&&StructuralPolicy.rowRole(r)&&n.getChildCount()>0&&n.getChildCount()<=6){
            String candidate=rowLabel(n,f.pkg,f.window,Math.min(deadline,SystemClock.elapsedRealtime()+25));
            if(!candidate.isEmpty()&&(StructuralPolicy.menuLabel(candidate)||StructuralPolicy.tabLabel(candidate)||candidate.equals("new message")||candidate.equals("new chat"))){label=candidate;control=true;inferred=true;}
        }
        String next=parent,chain=ancestry;
        if(container||control){
            String key=UiAtlas.digest(f.pkg+"|"+parent+"|"+ancestry+"|"+r+"|"+id+"|"+(control?label:"")+(inferred?"|inferred_row":""));
            f.add(new Node(key,control?label:"",r,parent,id,control,control&&n.isSelected(),inferred?"inferred_row":"native"),n);
            next=key;chain="";
            if(inferred)return;
        }else if(!r.equals("custom")){chain=ancestry+"/"+r;if(chain.length()>200)chain=chain.substring(chain.length()-200);}
        // Breadth-first traversal finds toolbar and bottom tabs before
        // expensive nested content. On an oversized container, sample both
        // ends without interpreting or persisting child positions.
        int count=n.getChildCount(),limit=Math.min(count,48);
        if(count>limit)f.incomplete=true;
        for(int i=0;i<limit;i++){
            if(f.visited+queue.size()>=500||SystemClock.elapsedRealtime()>=deadline){f.incomplete=true;break;}
            int index=count<=limit||i<limit/2?i:count-(limit-i);
            AccessibilityNodeInfo child=n.getChild(index);if(child==null)continue;
            queue.addLast(new ScanItem(child,next,chain,trusted||structural,depth+1));
        }
    }
    synchronized String observe(Frame f){
        if(!eligible(f.pkg)){resetContext();return "";}
        long clock=SystemClock.elapsedRealtime(),stamp=now();long v=version(f.pkg);if(v<0)return "";
        JSONObject a=apps.optJSONObject(f.pkg);
        if(a==null||a.optLong("version",-1)!=v){a=HubService.object("version",v,"states",new JSONObject(),"edges",new JSONObject());put(apps,f.pkg,a);}
        JSONObject states=obj(a,"states"),edges=obj(a,"edges");
        if(f.id.isEmpty()){
            // Local aggregate coverage only. No raw content or event history.
            if(states.length()==0){
                String coverage=f.incomplete?"scan_limited":"no_safe_controls";
                if(!coverage.equals(a.optString("coverage"))||stamp-a.optLong("stamp")>15000){
                    put(a,"coverage",coverage);put(a,"stamp",stamp);dirty=true;
                    trim(apps,MAX_APPS);flush(false);
                }
            }
            resetContext();return "";
        }
        put(a,"coverage","mapped");
        JSONObject state=states.optJSONObject(f.id);
        boolean visit=!f.pkg.equals(previousPkg)||!f.id.equals(previousState);
        // A state visit, not every content-change event, is evidence. Periodic
        // samples count at most once per 15 seconds while the state remains.
        boolean sample=state==null||(!f.incomplete&&visit&&!previousPkg.isEmpty())||stamp-state.optLong("stamp")>=15000;
        if(state==null){state=HubService.object("seen",0,"nodes",new JSONObject(),"partial",f.incomplete);put(states,f.id,state);}
        if(sample){
            put(state,"seen",inc(state.optInt("seen")));put(state,"stamp",stamp);
            JSONObject ns=obj(state,"nodes");
            for(Node node:f.nodes.values()){
                JSONObject old=ns.optJSONObject(node.key);JSONObject row=node.json();
                put(row,"seen",inc(old==null?0:old.optInt("seen")));put(ns,node.key,row);
            }
            put(state,"nodes",ns);previousAt=clock;dirty=true;
        }
        if(!f.incomplete&&visit&&previousPkg.equals(f.pkg)&&pendingFrom.equals(previousState)&&!pendingKey.isEmpty()&&clock-pendingAt<=4000&&states.has(pendingFrom)){
            JSONObject src=obj(states,pendingFrom);
            if(obj(src,"nodes").has(pendingKey)){
                String ek=UiAtlas.digest(pendingFrom+"|"+pendingKey+"|"+f.id);
                JSONObject e=edges.optJSONObject(ek);if(e==null)e=HubService.object("from",pendingFrom,"action",pendingKey,"to",f.id,"seen",0,"verified",0,"failed",0);
                put(e,"seen",inc(e.optInt("seen")));put(e,"stamp",stamp);put(edges,ek,e);dirty=true;
            }
        }
        if(visit||clock-pendingAt>4000){pendingKey="";pendingFrom="";}
        put(a,"stamp",stamp);put(a,"states",states);put(a,"edges",edges);
        previousPkg=f.pkg;previousState=f.id;previousWindow=f.window;previousAt=clock;
        trim(states,MAX_STATES);trim(edges,MAX_EDGES);trim(apps,MAX_APPS);
        // Remove dangling edges immediately, and expire old/incompatible maps.
        for(String e:keys(edges)){JSONObject r=obj(edges,e);if(!states.has(r.optString("from"))||!states.has(r.optString("to")))edges.remove(e);}
        flush(false);if(f.incomplete){resetContext();return "";}return f.id;
    }
    synchronized void action(Frame f,AccessibilityNodeInfo source){
        if(!eligible(f.pkg)||f.incomplete||f.id.isEmpty()||!f.pkg.equals(previousPkg)||!f.id.equals(previousState))return;
        String match="";
        for(Map.Entry<String,AccessibilityNodeInfo> e:f.targets.entrySet()){
            if(e.getValue().equals(source)){if(!match.isEmpty())return;match=e.getKey();}
        }
        if(!match.isEmpty()){pendingFrom=f.id;pendingKey=match;pendingAt=SystemClock.elapsedRealtime();}
    }
    // Click events can arrive after Android has already changed the UI.
    // Attribute only to a unique control in the last observed same-window
    // state, matching safe label, role and static resource identity.
    synchronized void manualClick(String pkg,AccessibilityNodeInfo source){
        pendingKey="";pendingFrom="";
        if(!eligible(pkg)||!pkg.equals(previousPkg)||SystemClock.elapsedRealtime()-previousAt>30000||source==null||source.getWindowId()!=previousWindow||sensitive(source)||source.isEditable()||!pkg.equals(String.valueOf(source.getPackageName())))return;
        String label=safeLabel(source),r=role(source),resource=resource(source,pkg);
        String rawId=source.getViewIdResourceName(),suffix=rawId!=null&&rawId.startsWith(pkg+":id/")?rawId.substring(pkg.length()+4):"";
        String fixed=StructuralPolicy.resourceLabel(suffix);if(label.isEmpty()){String description=StructuralPolicy.description(source.getContentDescription());label=description.isEmpty()?fixed:description;}
        if(label.isEmpty()&&StructuralPolicy.rowRole(r))label=rowLabel(source,pkg,source.getWindowId(),SystemClock.elapsedRealtime()+30);
        if(label.isEmpty())return;
        JSONObject nodes=obj(obj(obj(obj(apps,pkg),"states"),previousState),"nodes");
        String match="";
        for(String k:keys(nodes)){
            JSONObject n=obj(nodes,k);
            if(n.optBoolean("clickable")&&label.equals(n.optString("label"))&&r.equals(n.optString("role"))&&resource.equals(n.optString("resource_key"))){
                if(n.optString("kind").equals("inferred_row"))continue;
                if(!match.isEmpty())return;match=k;
            }
        }
        if(!match.isEmpty()){pendingFrom=previousState;pendingKey=match;pendingAt=SystemClock.elapsedRealtime();}
    }
    private static String family(JSONObject nodes){
        // Context families distinguish a menu from the toolbar, a selected
        // tab from another, etc. Exact state fingerprints are still required
        // for replay. This coarser grouping only estimates volatility.
        List<String> anchors=new ArrayList<>();
        for(String k:keys(nodes)){
            JSONObject n=obj(nodes,k);String label=n.optString("label");
            if(!n.optBoolean("clickable")&&(!n.optString("resource_key").isEmpty()||n.optString("kind").endsWith("_group"))||n.optBoolean("selected")||
                Arrays.asList("customize and control google chrome","new tab","history","downloads","bookmarks","open the home page","navigation menu","menu").contains(label))
                anchors.add(k+":"+n.optBoolean("selected"));
        }
        Collections.sort(anchors);return UiAtlas.digest(String.join("|",anchors));
    }
    private static double confidence(int n,int d){return (n+1.0)/(d+2.0);}
    synchronized JSONObject catalog(boolean remote){
        if(remote&&(!enabled()||!sharing()))return HubService.object("ok",false,"error_code","MAP_SHARING_DISABLED","error","Enable structural map sharing locally");
        prune();JSONArray out=new JSONArray();
        for(String pkg:keys(apps)){JSONObject a=obj(apps,pkg);JSONObject states=obj(a,"states");int partial=0,controls=0;for(String k:keys(states)){JSONObject st=obj(states,k);if(st.optBoolean("partial"))partial++;for(String node:keys(obj(st,"nodes")))if(obj(obj(st,"nodes"),node).optBoolean("clickable"))controls++;}
            out.put(HubService.object("package_id",pkg,"states",states.length(),"partial_states",partial,"controls",controls,"coverage",states.length()>0?"mapped":a.optString("coverage","no_safe_controls"),"transitions",obj(a,"edges").length()));}
        flush(false);return HubService.object("ok",true,"apps",out,"historical_only",true);
    }
    synchronized JSONObject read(String pkg,boolean remote){
        if(remote&&(!eligible(pkg)||!sharing()))return HubService.object("ok",false,"error_code","MAP_SHARING_DISABLED","error","Structural learning or sharing is disabled, or this app is excluded");
        prune();JSONObject a=apps.optJSONObject(pkg);if(a==null)return HubService.object("ok",false,"error_code","MAP_NOT_LEARNED","error","No structural observations yet");
        JSONObject states=obj(a,"states"),edges=obj(a,"edges");if(states.length()==0)return HubService.object("ok",false,"error_code","MAP_NO_SAFE_CONTROLS","error","App scanned, but no eligible navigation controls were retained","coverage",a.optString("coverage","no_safe_controls"));JSONArray ss=new JSONArray(),ee=new JSONArray();
        // Global presence is reported separately from state-local support:
        // menu controls may be permanent in their own state, not globally visible.
        Map<String,Integer> occurrences=new HashMap<>(),familyTotals=new HashMap<>();Map<String,Map<String,Integer>> familyNodes=new HashMap<>();int total=0;
        for(String s:keys(states)){JSONObject st=obj(states,s),ns=obj(st,"nodes");int n=st.optInt("seen");total+=n;String family=(st.optBoolean("partial")?"partial:":"")+family(ns);familyTotals.put(family,familyTotals.getOrDefault(family,0)+n);Map<String,Integer> counts=familyNodes.computeIfAbsent(family,k->new HashMap<>());for(String k:keys(ns)){int seen=obj(ns,k).optInt("seen");occurrences.put(k,occurrences.getOrDefault(k,0)+seen);counts.put(k,counts.getOrDefault(k,0)+seen);}}
        for(String s:keys(states)){
            JSONObject st=obj(states,s),ns=obj(st,"nodes");JSONArray nn=new JSONArray();int visits=st.optInt("seen");String family=(st.optBoolean("partial")?"partial:":"")+family(ns);int familyTotal=familyTotals.getOrDefault(family,visits);Map<String,Integer> counts=familyNodes.get(family);
            for(String k:keys(ns)){JSONObject n=obj(ns,k);try{JSONObject copy=new JSONObject(n.toString());put(copy,"state_support",confidence(n.optInt("seen"),visits));put(copy,"global_support",confidence(occurrences.getOrDefault(k,0),total));double support=confidence(counts.getOrDefault(k,0),familyTotal);put(copy,"context_support",support);put(copy,"stable",!st.optBoolean("partial")&&visits>=2&&n.optInt("seen")>=2&&support>=.60);put(copy,"advisory_only",n.optString("kind").equals("inferred_row"));nn.put(copy);}catch(JSONException ignored){}}
            ss.put(HubService.object("id",s,"context_family",family,"visits",visits,"nodes",nn,"partial",st.optBoolean("partial"),"stable",!st.optBoolean("partial")&&visits>=2));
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
        if(s.optBoolean("partial")||obj(ss,to).optBoolean("partial")||!ss.has(to)||obj(ss,to).optInt("seen")<2||s.optInt("seen")<2||n.optInt("seen")<2||!n.optBoolean("clickable")||n.optString("kind").equals("inferred_row")||!REPLAY.contains(n.optString("label")))return false;
        String family=family(obj(s,"nodes"));int total=0,seen=0;for(String state:keys(ss)){JSONObject x=obj(ss,state),ns=obj(x,"nodes");if(!x.optBoolean("partial")&&family.equals(family(ns))){total+=x.optInt("seen");seen+=obj(ns,action).optInt("seen");}}
        if(confidence(seen,total)<.60)return false;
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
