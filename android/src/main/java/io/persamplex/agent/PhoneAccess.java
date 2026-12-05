package io.persamplex.agent;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.*;
import android.hardware.HardwareBuffer;
import android.os.*;
import android.view.Display;
import android.view.accessibility.*;
import org.json.*;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.concurrent.*;

public final class PhoneAccess extends AccessibilityService {
    static volatile PhoneAccess current;
    final Handler main = new Handler(Looper.getMainLooper());
    final Map<String,Target> refs = new HashMap<>();
    private HubService snapshotSession;
    private static final class Target {
        final String window, signature, identity;
        final List<Integer> path;
        Target(String window,String signature,String identity,List<Integer> path) {
            this.window=window; this.signature=signature; this.identity=identity; this.path=new ArrayList<>(path);
        }
    }
    private android.content.BroadcastReceiver mapScreenReceiver;
    @Override protected void onServiceConnected() {
        current=this;
        if(mapScreenReceiver==null){
            mapScreenReceiver=new android.content.BroadcastReceiver(){
                @Override public void onReceive(android.content.Context c,Intent intent){
                    main.removeCallbacks(mapProbe);AppMap.get(PhoneAccess.this).resetContext();AppMap.get(PhoneAccess.this).flush(true);
                }
            };
            android.content.IntentFilter filter=new android.content.IntentFilter(Intent.ACTION_SCREEN_OFF);
            if(Build.VERSION.SDK_INT>=33)registerReceiver(mapScreenReceiver,filter,android.content.Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(mapScreenReceiver,filter);
        }
    }
    private long lastUiChange;
    private boolean strictReflex;
    private int activeReflexStep, activeReflexAttempts, activeReflexRecoveries;
    private long activeReflexStart;
    private boolean activeReflexDispatched;
    private String activeReflexOp="";
    private void beginReflexStep(int index,String op,long started) {
        activeReflexStep=index; activeReflexOp=op; activeReflexStart=started;
        activeReflexAttempts=0; activeReflexRecoveries=0; activeReflexDispatched=false;
        activeLearnKey="";activeLearnBefore="unknown";activeTransitionBefore="unknown";
        clearTypeTarget();
    }
    private JSONObject reflexTiming(long search,long attempts,long verify) {
        return response("search_and_action_ms",search,"attempts",attempts,
            "verify_ms",verify,"ref_resolutions",activeReflexRecoveries);
    }
    private Runnable pendingUiCheck;
    private CompletableFuture<JSONObject> pendingUiResult;
    private String pendingUiPackage="";
    private long earliestUiCheck;
    private volatile int uiWakeCount;
    private void clearUiCheck() {
        if (pendingUiCheck!=null) main.removeCallbacks(pendingUiCheck);
        pendingUiCheck=null; pendingUiResult=null; pendingUiPackage="";
    }
    // A single outstanding action owns this waiter. Accessibility events
    // accelerate it; a bounded timer covers sites that omit change events.
    private void awaitUi(String pkg,CompletableFuture<JSONObject> result,Runnable next,long minDelay,long fallback) {
        clearUiCheck();
        if (result.isDone()) return;
        pendingUiPackage=pkg; pendingUiResult=result;
        earliestUiCheck=SystemClock.elapsedRealtime()+minDelay;
        pendingUiCheck=() -> {
            clearUiCheck();
            if (!result.isDone()) next.run();
        };
        main.postDelayed(pendingUiCheck,Math.max(minDelay,fallback));
    }
    private long uiRevision, scrollRevision;
    private long cachedUiRevision=-1, cachedAt;
    private boolean cacheValid;
    private JSONObject cachedData;
    private HubService cachedSession;
    private Map<String,String> cachedRefKeys=new HashMap<>();
    private Map<String,String> reusableRefs=Collections.emptyMap();
    private void invalidateRefs() { refs.clear(); cacheValid=false; }
    private String refKey(List<Integer> path,String signature) { return path.toString()+"|"+signature; }
    private String reference(String window,AccessibilityNodeInfo node,List<Integer> path) {
        String sig=signature(node);
        String ref=reusableRefs.get(refKey(path,sig));
        if (ref==null) ref="a"+UUID.randomUUID().toString().replace("-","");
        refs.put(ref,new Target(window,sig,stableIdentity(node),path));
        return ref;
    }
    // Live observations own a separate map; normal snapshot refs are untouched.
    private volatile JSONObject liveFrame;
    private String liveId="",livePackage="";
    private HubService liveSession;
    private long liveUntil,liveLastCapture,liveSequence,liveScheduledAt;
    private boolean liveBusy,liveLearn;
    private String activeLearnKey="",activeLearnBefore="unknown",activeTransitionBefore="unknown";
    private AccessibilityNodeInfo activeTypeTarget;
    private int liveDeepPass;
    private final Map<String,String> liveScoreKeys=new HashMap<>();
    private final UiAtlas atlas=new UiAtlas();
    private final Map<String,Target> liveTargets=new HashMap<>();
    private final Runnable liveCapture=() -> {liveScheduledAt=0;captureLive();};
    JSONObject liveFrame() { return liveFrame; }
    void configureLive(HubService session,JSONObject config,long ping) {
        main.post(() -> {
            String id=config==null?"":config.optString("id");
            String pkg=config==null?"":config.optString("package_id");
            long remaining=config==null?0:Math.max(0,config.optLong("remaining_ms")-ping);
            if (session!=HubService.current || !session.authorized() || remaining==0 ||
                !id.matches("[a-f0-9]{24}") || !validPackage(pkg) || protectedPackage(pkg)) {
                stopLive();return;
            }
            boolean changed=!id.equals(liveId) || !pkg.equals(livePackage) || liveSession!=session;
            liveId=id;livePackage=pkg;liveSession=session;liveUntil=SystemClock.elapsedRealtime()+remaining;
            liveLearn=config.optBoolean("learn",false);
            if (changed) {
                liveFrame=null;liveTargets.clear();liveSequence=0;liveLastCapture=0;liveDeepPass=0;liveScoreKeys.clear();atlas.resetSession();
                main.removeCallbacks(liveCapture);liveScheduledAt=0;scheduleLive(0);
            } else if (!main.hasCallbacks(liveCapture)) scheduleLive(0);
        });
    }
    void disconnectLive(HubService session) {
        main.post(() -> { if (liveSession==session) stopLive();atlas.clear(); });
    }
    private void stopLive() {
        main.removeCallbacks(liveCapture);liveScheduledAt=0;
        liveId="";livePackage="";liveSession=null;liveUntil=0;liveFrame=null;liveTargets.clear();liveScoreKeys.clear();liveDeepPass=0;liveLearn=false;atlas.resetSession();
    }
    private boolean liveAllowed() {
        return !liveId.isEmpty() && liveSession!=null && current==this &&
            liveSession==HubService.current && liveSession.authorized() &&
            SystemClock.elapsedRealtime()<liveUntil;
    }
    private void scheduleLive(long delay) {
        if (liveId.isEmpty()) return;
        long now=SystemClock.elapsedRealtime();
        long due=Math.max(now+delay,liveLastCapture+350);
        if (liveScheduledAt!=0 && liveScheduledAt<=due && main.hasCallbacks(liveCapture)) return;
        main.removeCallbacks(liveCapture);liveScheduledAt=due;
        main.postDelayed(liveCapture,Math.max(0,due-now));
    }
    private void liveState(String state) {
        JSONObject old=liveFrame;
        liveTargets.clear();liveScoreKeys.clear();liveDeepPass=0;
        long revision=old!=null && state.equals(old.optString("state")) && liveId.equals(old.optString("stream_id"))
            ?old.optLong("revision"):++liveSequence;
        liveFrame=response("stream_id",liveId,"revision",revision,"state",state,
            "package_id",livePackage,"window_id","","elements",new JSONArray(),
            "scan_truncated",false,"captured_ms",SystemClock.elapsedRealtime());
    }
    private static final class LiveNode {
        final AccessibilityNodeInfo node;
        final List<Integer> path;
        final boolean web;
        final int nextChild;
        LiveNode(AccessibilityNodeInfo node,List<Integer> path) {this(node,path,false,-1);}
        LiveNode(AccessibilityNodeInfo node,List<Integer> path,boolean web) {this(node,path,web,-1);}
        LiveNode(AccessibilityNodeInfo node,List<Integer> path,boolean web,int nextChild) {
            this.node=node;this.path=path;this.web=web;this.nextChild=nextChild;
        }
    }
    private String streamLabel(AccessibilityNodeInfo n) {
        if (n.isEditable()) return "Editable field";
        String name=cap(n.getContentDescription(),160);
        if (name.isEmpty()) name=cap(n.getText(),160);
        if (!name.isEmpty() || (!clickable(n) && !n.isSelected() && !n.isCheckable()) || n.getChildCount()>6) return name;
        String single="";
        for (int i=0;i<n.getChildCount();i++) {
            AccessibilityNodeInfo child=n.getChild(i);
            if (child==null) continue;
            try {
                if (sensitive(child) || child.isEditable()) return "";
                String candidate=child.isVisibleToUser()?cap(child.getText(),160):"";
                if (!candidate.isEmpty()) {
                    if (!single.isEmpty()) return "";
                    single=candidate;
                }
            } finally { child.recycle(); }
        }
        return single;
    }
    private void captureLive() {
        if (!liveAllowed()) { if (liveSession!=null && !liveSession.authorized()) atlas.clear();stopLive();return; }
        if (liveBusy) { scheduleLive(350);return; }
        long started=SystemClock.elapsedRealtime();
        liveLastCapture=started;
        AccessibilityNodeInfo root=observationRoot();
        if (root==null) {liveState("unavailable");scheduleLive(700);return;}
        ArrayDeque<LiveNode> queue=new ArrayDeque<>();
        try {
            if (protectedWindow(root) || hasSensitiveFocus(root) || !livePackage.equals(foreground(root))) {
                liveState("out_of_scope");return;
            }
            String windowId=window(root);
            Rect frame=new Rect();root.getBoundsInScreen(frame);
            JSONArray elements=new JSONArray(),structure=new JSONArray();
            Map<String,Target> targets=new HashMap<>();
            Map<String,String> scoreKeys=new HashMap<>();
            queue.add(new LiveNode(AccessibilityNodeInfo.obtain(root),new ArrayList<>()));
            int scanned=0;
            boolean truncated=false;
            boolean chrome=livePackage.equals("com.android.chrome");
            boolean deep=chrome && liveDeepPass>0;
            // Keep the first view cheap; subsequent partial Chrome scans
            // prioritize the actual web subtree instead of all siblings.
            long deadline=started+(deep?Math.min(700,360+liveDeepPass*110):180);
            int nodeLimit=deep?1000:320;
            while (!queue.isEmpty() && scanned<nodeLimit && elements.length()<64 && SystemClock.elapsedRealtime()<deadline) {
                LiveNode entry=queue.removeFirst();AccessibilityNodeInfo n=entry.node;
                if(entry.nextChild>=0) {
                    try {
                        int i=entry.nextChild,count=n.getChildCount();
                        if(i<count && i<128) {
                            if(i+1<count && i+1<128)queue.addFirst(new LiveNode(AccessibilityNodeInfo.obtain(n),entry.path,true,i+1));
                            else if(i+1<count)truncated=true;
                            AccessibilityNodeInfo child=n.getChild(i);
                            if(child!=null){
                                List<Integer> path=new ArrayList<>(entry.path);path.add(i);
                                queue.addFirst(new LiveNode(child,path,true));
                            }
                        }
                    }finally{n.recycle();}
                    continue;
                }
                scanned++;
                try {
                    if (sensitive(n) || n.getWindowId()!=root.getWindowId()) continue;
                    Rect bounds=new Rect();n.getBoundsInScreen(bounds);
                    boolean visible=n.isVisibleToUser() && !bounds.isEmpty() && Rect.intersects(frame,bounds);
                    boolean control=visible && (clickable(n) || n.isEditable() || n.isScrollable() || n.isSelected() || n.isCheckable());
                    String name=control?streamLabel(n):"";
                    if (liveLearn && visible && structure.length()<96) {
                        structure.put(UiAtlas.node(entry.path,cap(n.getClassName(),100),
                            cap(n.getViewIdResourceName(),140),livePackage,n.isEditable()?"":name,states(n)));
                    }
                    if (control) {
                        String role=cap(n.getClassName(),100);
                        String resource=cap(n.getViewIdResourceName(),140);
                        String key=UUID.nameUUIDFromBytes((windowId+"|"+entry.path+"|"+role+"|"+resource+"|"+name)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString().replace("-","");
                        String identity=stableIdentity(n);
                        boolean selectable=n.isEnabled() && clickable(n) && !n.isEditable() && !name.isEmpty() && !identity.isEmpty();
                        String scoreKey=liveLearn&&selectable?UiAtlas.scoreKey(livePackage,role,resource,name):"";
                        elements.put(response("id",key,"name",name,"role",role,"states",states(n),
                            "bounds",response("x",bounds.left,"y",bounds.top,"width",bounds.width(),"height",bounds.height()),
                            "selectable",selectable,"score_key",scoreKey));
                        if (selectable) {
                            targets.put(key,new Target(windowId,signature(n),identity,entry.path));
                            if(!scoreKey.isEmpty())scoreKeys.put(key,scoreKey);
                        }
                    }
                    if (n.isEditable() || entry.path.size()>=36 || (!visible && entry.path.size()>2 &&
                        (bounds.isEmpty() || !Rect.intersects(frame,bounds)))) continue;
                    int count=n.getChildCount();
                    boolean inWeb=deep && (entry.web || "android.webkit.WebView".equals(String.valueOf(n.getClassName())));
                    if (inWeb) {
                        // Lazy depth-first traversal: fetch just one child at
                        // a time. Avoid eagerly materializing wide web rows.
                        if(count>0)queue.addFirst(new LiveNode(AccessibilityNodeInfo.obtain(n),entry.path,true,0));
                    } else {
                        for (int i=0;i<count;i++) {
                            if (queue.size()>=nodeLimit || SystemClock.elapsedRealtime()>=deadline) {truncated=true;break;}
                            AccessibilityNodeInfo child=n.getChild(i);
                            if (child==null) continue;
                            List<Integer> path=new ArrayList<>(entry.path);path.add(i);
                            LiveNode next=new LiveNode(child,path,false);
                            if(deep && "android.webkit.WebView".equals(String.valueOf(child.getClassName())))queue.addFirst(next);
                            else queue.addLast(next);
                        }
                    }
                } finally {n.recycle();}
            }
            truncated|=!queue.isEmpty();
            if(chrome)liveDeepPass=truncated?Math.min(3,liveDeepPass+1):0;
            if (!liveAllowed() || !sameForeground(root)) {liveState("changing");return;}
            JSONObject old=liveFrame;
            boolean unchanged=old!=null && "ready".equals(old.optString("state")) &&
                windowId.equals(old.optString("window_id")) && truncated==old.optBoolean("scan_truncated") &&
                elements.toString().equals(String.valueOf(old.optJSONArray("elements")));
            liveTargets.clear();liveTargets.putAll(targets);liveScoreKeys.clear();liveScoreKeys.putAll(scoreKeys);
            long revision=unchanged?old.optLong("revision"):++liveSequence;
            JSONObject learned=liveLearn?atlas.observe(livePackage,structure,truncated || structure.length()>=96):null;
            liveFrame=response("stream_id",liveId,"revision",revision,"state","ready",
                "package_id",livePackage,"window_id",windowId,"elements",elements,
                "scan_truncated",truncated,"nodes_scanned",scanned,
                "scan_ms",SystemClock.elapsedRealtime()-started,"captured_ms",SystemClock.elapsedRealtime(),"atlas",learned==null?JSONObject.NULL:learned);
        } catch (RuntimeException failure) {liveState("unavailable");}
        finally {
            while (!queue.isEmpty()) queue.removeFirst().node.recycle();
            root.recycle();scheduleLive(750);
        }
    }
    private void clickLive(HubService session,AccessibilityNodeInfo root,JSONObject args,
                           CompletableFuture<JSONObject> result,long expires) {
        JSONObject frame=liveFrame;
        Target target=liveTargets.get(args.optString("element_id"));
        if (!liveAllowed() || liveSession!=session || frame==null || target==null ||
            !liveId.equals(args.optString("stream_id")) || !"ready".equals(frame.optString("state")) ||
            frame.optLong("revision")<args.optLong("revision",-1) || args.optLong("revision",-1)<1 ||
            SystemClock.elapsedRealtime()-frame.optLong("captured_ms")>2500 ||
            !livePackage.equals(foreground(root)) || !target.window.equals(window(root)) || hasSensitiveFocus(root)) {
            result.complete(failure("LIVE_STALE","Live element is no longer current; read the stream again"));return;
        }
        AccessibilityNodeInfo node=resolvePath(root,target);
        boolean recovered=false;
        try {
            if (node==null || !node.refresh() || !validClickNode(node,root.getWindowId()) ||
                node.isEditable() || !target.signature.equals(signature(node)) ||
                target.identity.isEmpty() || !target.identity.equals(stableIdentity(node))) {
                if (node!=null) node.recycle();
                node=uniqueIdentity(root,target.identity,Math.min(expires-500,SystemClock.elapsedRealtime()+500));
                recovered=true;
            }
            if (node==null || !node.refresh() || !validClickNode(node,root.getWindowId()) ||
                node.isEditable() || target.identity.isEmpty() || !target.identity.equals(stableIdentity(node)) ||
                !sameForeground(root) || !liveAllowed() || result.isDone() || SystemClock.elapsedRealtime()>=expires-300) {
                result.complete(failure("LIVE_TARGET_CHANGED","Live target changed; no click was dispatched"));return;
            }
            String key=liveScoreKeys.getOrDefault(args.optString("element_id"),"");
            String expect=args.optString("expect");
            boolean selected=args.optBoolean("expect_selected",false);
            String before=expect.isEmpty()?"unknown":learnProbe(root,expect,selected,Math.min(expires-1200,SystemClock.elapsedRealtime()+220));
            if(!liveAllowed() || !sameForeground(root) || !node.refresh() || !validClickNode(node,root.getWindowId()) ||
                !target.identity.equals(stableIdentity(node)) || result.isDone() || SystemClock.elapsedRealtime()>=expires-300) {
                result.complete(failure("LIVE_STALE","Foreground or permission changed before click"));return;
            }
            mapBeforeClick(root,node,expires-500);
            boolean accepted=node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            if(!accepted)AppMap.get(this).resetContext();
            if (accepted && liveLearn) atlas.action(UiAtlas.safeLabel(streamLabel(node)),target.path);
            invalidateRefs();liveState("changing");
            JSONObject out=accepted?response("ok",true,"method","live_accessibility","action_accepted",true,"recovered_ref",recovered)
                :failure("LIVE_CLICK_REJECTED","Native click was rejected; not retried");
            if(!accepted) {
                attachLearn(out,key,"rejected");result.complete(out);return;
            }
            if(expect.isEmpty()) {
                attachLearn(out,key,"accepted");result.complete(out);return;
            }
            long until=Math.min(expires-350,SystemClock.elapsedRealtime()+args.optInt("wait_ms",1800));
            awaitUi(livePackage,result,() -> verifyLiveClick(session,out,key,expect,selected,before,until,result),40,110);
        } finally {if (node!=null) node.recycle();}
    }
    private String learnProbe(AccessibilityNodeInfo root,String expect,boolean selected,long deadline) {
        if(expect.isEmpty() || SystemClock.elapsedRealtime()>=deadline)return "unknown";
        ExactSearch probe=exactNodes(root,expect,selected?"selected":"wait",deadline);
        try {
            if(!probe.nodes.isEmpty())return "present";
            return probe.incomplete?"unknown":"absent";
        } finally {recycleNodes(probe.nodes);}
    }
    private void attachLearn(JSONObject out,String key,String outcome) {
        if(!liveLearn || key.isEmpty())return;
        atlas.feedback(key,outcome);
        try {out.put("learning",response("key",key,"outcome",outcome));}catch(JSONException ignored){}
    }
    private void verifyLiveClick(HubService session,JSONObject out,String key,String expect,boolean selected,
                                 String before,long until,CompletableFuture<JSONObject> result) {
        if(result.isDone())return;
        String observed="unknown";
        AccessibilityNodeInfo root=observationRoot();
        try {
            if(root!=null && liveAllowed() && session.authorized() && livePackage.equals(foreground(root)) &&
                !protectedWindow(root) && !hasSensitiveFocus(root))
                observed=learnProbe(root,expect,selected,Math.min(until,SystemClock.elapsedRealtime()+350));
        } catch(RuntimeException ignored){} finally {if(root!=null)root.recycle();}
        if(!"present".equals(observed) && liveAllowed() && SystemClock.elapsedRealtime()<until-50) {
            awaitUi(livePackage,result,() -> verifyLiveClick(session,out,key,expect,selected,before,until,result),40,100);return;
        }
        String outcome="present".equals(observed)?("absent".equals(before)?"verified":"postcondition_seen"):
            ("absent".equals(observed)&&"absent".equals(before)?"not_verified":"unknown");
        attachLearn(out,key,outcome);
        try {
            out.put("verified","present".equals(observed));out.put("expect_before",before);
            out.put("expect_after",observed);out.put("verification_outcome",outcome);
            if(!"present".equals(observed)) {out.put("ok",false);out.put("error_code","LIVE_POSTCONDITION_UNVERIFIED");out.put("error","Click accepted; requested state not verified, not retried");}
        }catch(JSONException ignored){}
        result.complete(out);
    }
    private long mapLastScan;
    private String mapLastPackage="";
    private int mapSparseRetries;
    private String mapScheduledPackage="";
    private final Runnable mapProbe=()->{
        mapScheduledPackage="";
        if(current!=this||liveBusy||!mapScreenSafe())return;
        scanAppMap(false);
    };
    private boolean mapScreenSafe(){
        return getSystemService(PowerManager.class).isInteractive() &&
            !getSystemService(android.app.KeyguardManager.class).isKeyguardLocked();
    }
    private void scanAppMap(boolean force){
        AppMap map=AppMap.get(this);
        if(!map.enabled()||!mapScreenSafe()){map.resetContext();return;}
        long now=SystemClock.elapsedRealtime();
        AccessibilityNodeInfo root=getRootInActiveWindow();
        if(root==null){map.resetContext();return;}
        try{
            String pkg=String.valueOf(root.getPackageName());
            if(!force&&pkg.equals(mapLastPackage)&&now-mapLastScan<650)return;
            if(!pkg.equals(mapLastPackage))mapSparseRetries=0;
            mapLastScan=now;mapLastPackage=pkg;
            if(!map.eligible(pkg)||protectedWindow(root)||hasSensitiveFocus(root)){map.resetContext();return;}
            try(AppMap.Frame frame=AppMap.capture(root,pkg,SystemClock.elapsedRealtime()+260)){
                map.observe(frame);
                if((frame.incomplete||frame.nodes.isEmpty())&&mapSparseRetries<1&&!liveBusy){
                    mapSparseRetries++;main.removeCallbacks(mapProbe);mapScheduledPackage=pkg;main.postDelayed(mapProbe,900);
                }
            }
        }finally{root.recycle();}
    }
    private void mapEvent(AccessibilityEvent event){
        AppMap map=AppMap.get(this);
        if(!map.enabled())return;
        int type=event.getEventType();
        if(type!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED&&type!=AccessibilityEvent.TYPE_WINDOWS_CHANGED&&
            type!=AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED&&type!=AccessibilityEvent.TYPE_VIEW_CLICKED&&type!=AccessibilityEvent.TYPE_VIEW_SELECTED)return;
        if(!mapScreenSafe()){main.removeCallbacks(mapProbe);map.resetContext();return;}
        String pkg=String.valueOf(event.getPackageName());
        if(type==AccessibilityEvent.TYPE_VIEW_CLICKED&&map.eligible(pkg)&&!liveBusy){
            AccessibilityNodeInfo root=getRootInActiveWindow(),source=event.getSource();
            try{
                if(root!=null&&source!=null&&pkg.equals(String.valueOf(root.getPackageName()))&&!protectedWindow(root)&&!hasSensitiveFocus(root)){
                    map.manualClick(pkg,source);
                }
            }finally{if(root!=null)root.recycle();if(source!=null)source.recycle();}
        }
        // Foreground switches matter; background content events never schedule scanning.
        if(!map.eligible(pkg)&&type!=AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED&&type!=AccessibilityEvent.TYPE_WINDOWS_CHANGED)return;
        if(liveBusy)return;
        if(main.hasCallbacks(mapProbe)&&pkg.equals(mapScheduledPackage)&&type!=AccessibilityEvent.TYPE_VIEW_CLICKED)return;
        main.removeCallbacks(mapProbe);mapScheduledPackage=pkg;
        main.postDelayed(mapProbe,pkg.equals(mapLastPackage)?Math.max(220,mapLastScan+650-SystemClock.elapsedRealtime()):220);
    }
    private void mapBeforeClick(AccessibilityNodeInfo root,AccessibilityNodeInfo node,long deadline){
        AppMap map=AppMap.get(this);String pkg=String.valueOf(root.getPackageName());
        if(!map.eligible(pkg)||!mapScreenSafe()||protectedWindow(root)||hasSensitiveFocus(root)||SystemClock.elapsedRealtime()>=deadline)return;
        // Use the last structural sample; do not insert an extra tree scan
        // between the existing safety checks and the actual click.
        try{map.manualClick(pkg,node);}catch(RuntimeException ignored){map.resetContext();}
    }
    private void runMapStep(HubService session,JSONObject args,CompletableFuture<JSONObject> result,long expires){
        String pkg=args.optString("package_id"),from=args.optString("from"),action=args.optString("action"),to=args.optString("to");
        AppMap map=AppMap.get(this);
        if(!map.canStep(pkg,from,action,to)){result.complete(failure("MAP_UNVERIFIED","Route is not sufficiently observed or locally allowed"));return;}
        AccessibilityNodeInfo root=getRootInActiveWindow();
        if(root==null){result.complete(failure("MAP_STATE_CHANGED","No active app"));return;}
        try{
            if(!session.authorized()||!pkg.equals(String.valueOf(root.getPackageName()))||protectedWindow(root)||hasSensitiveFocus(root)){
                result.complete(failure("MAP_STATE_CHANGED","Foreground or permission changed"));return;
            }
            try(AppMap.Frame frame=AppMap.capture(root,pkg,Math.min(expires-500,SystemClock.elapsedRealtime()+300))){
                if(frame.incomplete||!from.equals(frame.id)){result.complete(failure("MAP_STATE_CHANGED","Fresh structural state does not match; inspect again"));return;}
                AccessibilityNodeInfo node=frame.targets.get(action);
                if(node==null||!node.refresh()||!validClickNode(node,root.getWindowId())||node.isEditable()||!sameForeground(root)||!session.authorized()||!map.canStep(pkg,from,action,to)||result.isDone()||SystemClock.elapsedRealtime()>=expires-300){
                    result.complete(failure("MAP_TARGET_CHANGED","Fresh unique target not verified"));return;
                }
                // Re-check the entire state and target immediately before dispatch.
                try(AppMap.Frame fresh=AppMap.capture(root,pkg,Math.min(expires-300,SystemClock.elapsedRealtime()+250))){
                    AccessibilityNodeInfo target=fresh.targets.get(action);
                    if(fresh.incomplete||!from.equals(fresh.id)||target==null||!target.equals(node)||!target.refresh()||!validClickNode(target,root.getWindowId())||!sameForeground(root)||!session.authorized()||!map.canStep(pkg,from,action,to)||result.isDone()||SystemClock.elapsedRealtime()>=expires-300){
                        result.complete(failure("MAP_TARGET_CHANGED","Structural identity changed before dispatch"));return;
                    }
                    boolean accepted=target.performAction(AccessibilityNodeInfo.ACTION_CLICK);invalidateRefs();
                    if(!accepted){map.feedback(pkg,from,action,to,false);result.complete(response("ok",false,"error_code","MAP_CLICK_REJECTED","action_dispatched",true,"verified",false));return;}
                }
            }
        }finally{root.recycle();}
        long until=Math.min(expires-300,SystemClock.elapsedRealtime()+2500);
        awaitUi(pkg,result,()->verifyMapStep(session,pkg,from,action,to,result,until),80,180);
    }
    private void verifyMapStep(HubService session,String pkg,String from,String action,String to,CompletableFuture<JSONObject> result,long until){
        if(result.isDone())return;
        AppMap map=AppMap.get(this);AccessibilityNodeInfo root=getRootInActiveWindow();
        String observed="";
        try{
            if(root==null||!session.authorized()||!map.eligible(pkg)||!map.sharing()||!pkg.equals(String.valueOf(root.getPackageName()))||protectedWindow(root)||hasSensitiveFocus(root)){
                result.complete(response("ok",false,"error_code","MAP_CONTEXT_LOST","action_dispatched",true,"verified",false));return;
            }
            try(AppMap.Frame frame=AppMap.capture(root,pkg,SystemClock.elapsedRealtime()+250)){observed=map.observe(frame);}
        }finally{if(root!=null)root.recycle();}
        if(to.equals(observed)){map.feedback(pkg,from,action,to,true);result.complete(response("ok",true,"action_dispatched",true,"verified",true,"state_id",to));return;}
        if(SystemClock.elapsedRealtime()>=until){
            if(!observed.isEmpty())map.feedback(pkg,from,action,to,false);
            result.complete(response("ok",false,"error_code","MAP_POSTCONDITION_UNVERIFIED","action_dispatched",true,"verified",false,"observed_state",observed));return;
        }
        awaitUi(pkg,result,()->verifyMapStep(session,pkg,from,action,to,result,until),80,180);
    }
    private String lastUiPackage="";
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event==null || event.getPackageName()==null) return;
        lastUiPackage=event.getPackageName().toString();
        mapEvent(event);
        lastUiChange=SystemClock.elapsedRealtime();
        if (!lastUiPackage.equals(getPackageName()) ||
            event.getEventType()==AccessibilityEvent.TYPE_WINDOWS_CHANGED) uiRevision++;
        if (event.getEventType()==AccessibilityEvent.TYPE_VIEW_SCROLLED) scrollRevision++;
        if (liveLearn && liveAllowed() && lastUiPackage.equals(livePackage)) atlas.event(event.getEventType());
        if (!liveId.isEmpty() && (lastUiPackage.equals(livePackage) ||
            event.getEventType()==AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            event.getEventType()==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)) {
            if (!liveBusy) {
                if (!lastUiPackage.equals(livePackage)) liveState("changing");
                scheduleLive(70);
            }
        }
        if (pendingUiCheck!=null && pendingUiResult!=null && !pendingUiResult.isDone()
            && lastUiPackage.equals(pendingUiPackage)) {
            uiWakeCount++;
            main.removeCallbacks(pendingUiCheck);
            main.postDelayed(pendingUiCheck,Math.max(0,earliestUiCheck-SystemClock.elapsedRealtime()));
        }
    }
    @Override public void onInterrupt() { AppMap.get(this).resetContext();AppMap.get(this).flush(true);main.removeCallbacks(mapProbe); }
    @Override public boolean onUnbind(Intent intent) {
        clearService();
        return super.onUnbind(intent);
    }
    @Override public void onDestroy() { clearService(); super.onDestroy(); }
    private void clearService() {
        if (current==this) {
            AppMap.get(this).resetContext();AppMap.get(this).flush(true);main.removeCallbacks(mapProbe);
            if(mapScreenReceiver!=null){try{unregisterReceiver(mapScreenReceiver);}catch(RuntimeException ignored){}mapScreenReceiver=null;}
            stopLive();atlas.clear();current=null;
            HubService hub=HubService.current;
            if (hub!=null) hub.suspendControl();
            else KeyStorePrefs.prefs(this).edit().remove("remote_control_scope").apply();
        }
    }
    static JSONObject response(Object... fields) { return HubService.object(fields); }
    static JSONObject error(String message) { return response("ok",false,"error",message); }
    JSONObject perform(HubService session,String operation,JSONObject args,long budget) throws InterruptedException {
        CompletableFuture<JSONObject> result = new CompletableFuture<>();
        long started=SystemClock.elapsedRealtime(),expires=started+budget;
        final long[] uiStarted={0};
        final int[] wakes={0};
        main.post(() -> {
            main.removeCallbacks(mapProbe);
            clearUiCheck();
            liveBusy=true;
            main.removeCallbacks(liveCapture);liveScheduledAt=0;
            if (!liveId.isEmpty() && !operation.equals("android_live_click")) liveState("changing");
            strictReflex=false;
            activeReflexStep=0;
            uiStarted[0]=SystemClock.elapsedRealtime();
            wakes[0]=uiWakeCount;
            if (current!=this || !session.authorized() || SystemClock.elapsedRealtime()>=expires || result.isDone()) {
                result.complete(error("Permission revoked or action expired"));
                return;
            }
            try { execute(session,operation,args,result,expires); }
            catch (Exception failure) { result.complete(error("Android could not complete this action")); }
        });
        JSONObject out;
        try { out=result.get(budget,TimeUnit.MILLISECONDS); }
        catch (TimeoutException failure) {
            out=error("Action deadline reached");
            result.complete(out);
        } catch (ExecutionException failure) { out=error("Android could not complete this action"); }
        liveFrame=null;
        main.post(() -> {clearTypeTarget();liveBusy=false;if (!liveId.isEmpty()) {liveState("changing");scheduleLive(0);} if(AppMap.get(this).enabled()&&!operation.startsWith("android_map_")){main.removeCallbacks(mapProbe);main.postDelayed(mapProbe,Math.max(300,mapLastScan+1200-SystemClock.elapsedRealtime()));}});
        long finished=SystemClock.elapsedRealtime()-started;
        try {
            AdaptiveStats stats=AdaptiveStats.get(this);
            String pkg=operation.equals("android_browse")?CHROME_PACKAGE:args.optString("package_id");
            if(session.authorized() && !protectedPackage(pkg) && validPackage(pkg)){
                int units=operation.equals("android_browse")?out.optInt("completed_pages"):out.optInt("completed_steps");
                stats.mission(pkg,operation,out.optBoolean("ok"),finished,units);
                if(operation.equals("android_batch")){
                    JSONArray rows=out.optJSONArray("results");
                    if(rows!=null)for(int i=0;i<rows.length();i++){
                        JSONObject row=rows.optJSONObject(i);if(row==null||!row.optBoolean("action_accepted")||row.optBoolean("skipped"))continue;
                        String op=row.optString("op");if(!op.equals("click")&&!op.equals("type"))continue;
                        JSONArray steps=args.optJSONArray("steps");JSONObject step=steps==null?null:steps.optJSONObject(row.optInt("step",1)-1);
                        JSONObject timing=row.optJSONObject("timing");
                        boolean unknown=step==null||step.optString("expect").isEmpty()||(!row.optBoolean("verified")&&!out.optString("error").contains("expected label did not appear"));
                        long ms=timing==null?finished:timing.optLong("search_and_action_ms")+timing.optLong("verify_ms");
                        stats.action(pkg,op,row.optString("resolver"),row.optBoolean("verified"),unknown,ms);
                    }
                }
            }
            stats.flush();
        }catch(RuntimeException ignored){}
        try { out.put("device_timing",response("total_ms",finished,
            "ui_queue_ms",uiStarted[0]==0?-1:uiStarted[0]-started,
            "event_wakes",Math.max(0,uiWakeCount-wakes[0]))); } catch (JSONException ignored) {}
        return out;
    }
    private boolean protectedPackage(String pkg) {
        return pkg.equals(getPackageName()) || pkg.equals("com.android.systemui")
            || pkg.equals("com.android.settings") || pkg.contains("permissioncontroller")
            || pkg.contains("packageinstaller") || pkg.contains("credentialmanager");
    }
    private boolean protectedWindow(AccessibilityNodeInfo root) {
        return protectedPackage(String.valueOf(root.getPackageName()));
    }
    private JSONObject failure(String code,String message) {
        return response("ok",false,"error_code",code,"error",message);
    }
    private String window(AccessibilityNodeInfo root) { return "android:"+root.getWindowId()+":"+root.getPackageName(); }
    private String foreground(AccessibilityNodeInfo root) { return root.getPackageName().toString(); }
    private String cap(CharSequence chars,int max) {
        if (chars==null) return "";
        return chars.subSequence(0,Math.min(max,chars.length())).toString();
    }
    private boolean sensitive(AccessibilityNodeInfo node) {
        return node.isPassword() || (Build.VERSION.SDK_INT>=34 && node.isAccessibilityDataSensitive());
    }
    private String signature(AccessibilityNodeInfo node) {
        Rect b=new Rect(); node.getBoundsInScreen(b);
        return node.getClassName()+"|"+node.getViewIdResourceName()+"|"+cap(node.getText(),240)+"|"+cap(node.getContentDescription(),240)+"|"+b.toShortString()+"|"+node.isEnabled();
    }
    private String label(AccessibilityNodeInfo node) {
        String name=cap(node.getText(),node.isEditable()?1000:240);
        if (name.isEmpty()) name=cap(node.getContentDescription(),240);
        if (name.isEmpty() && node.isEditable()) name=cap(node.getHintText(),240);
        return name;
    }
    // Semantic identity deliberately excludes geometry. Anonymous wrappers
    // are recoverable only when one direct visible child supplies their name.
    private String semanticName(AccessibilityNodeInfo node) {
        if (sensitive(node)) return "";
        String name=label(node);
        if (!name.isEmpty() || (!clickable(node) && !node.isSelected() && !node.isCheckable()) || node.getChildCount()>8) return name;
        String childName="";
        for (int i=0;i<node.getChildCount();i++) {
            AccessibilityNodeInfo child=node.getChild(i);
            if (child==null) continue;
            try {
                if (sensitive(child) || child.isEditable()) return "";
                String candidate=child.isVisibleToUser()?label(child):"";
                if (!candidate.isEmpty()) {
                    if (!childName.isEmpty()) return "";
                    childName=candidate;
                }
            } finally { child.recycle(); }
        }
        return childName;
    }
    private String stableIdentity(AccessibilityNodeInfo node) {
        if (sensitive(node) || node.isEditable()) return "";
        String name=normalized(semanticName(node));
        if (name.isEmpty()) return "";
        return String.valueOf(node.getClassName())+"|"+String.valueOf(node.getViewIdResourceName())+"|"+name;
    }
    private String normalized(String value) {
        return value.replace('ي','ی').replace('ك','ک').replace('\u200c',' ')
            .replaceAll("[\\u061c\\u200e\\u200f\\u202a-\\u202e\\u2066-\\u2069]","")
            .replace('\u00a0',' ').replace('\u202f',' ')
            .trim().toLowerCase(Locale.ROOT).replaceAll("\\s+"," ");
    }
    private boolean clickable(AccessibilityNodeInfo node) {
        return node.isClickable() || (node.getActions() & AccessibilityNodeInfo.ACTION_CLICK)!=0;
    }
    private boolean actionable(AccessibilityNodeInfo node,String name) {
        return node.isEnabled() && (clickable(node) || node.isEditable() ||
            (node.isFocusable() && !name.isEmpty()) || (node.getActions() & AccessibilityNodeInfo.ACTION_SELECT)!=0);
    }
    private JSONArray states(AccessibilityNodeInfo node) {
        JSONArray states=new JSONArray();
        if (node.isFocused()) states.put("focused");
        if (node.isSelected()) states.put("selected");
        if (node.isEditable()) states.put("editable");
        if (clickable(node)) states.put("clickable");
        if (node.isScrollable()) states.put("scrollable");
        if (node.isCheckable()) states.put(node.isChecked()?"checked":"unchecked");
        if (!node.isEnabled()) states.put("disabled");
        return states;
    }
    private static final class ScanBudget {
        final long until;
        final int maxNodes;
        int visited;
        boolean truncated;
        ScanBudget(long until,int maxNodes) { this.until=until; this.maxNodes=maxNodes; }
        boolean exhausted() {
            if (visited>=maxNodes || SystemClock.elapsedRealtime()>=until) {
                truncated=true; return true;
            }
            return false;
        }
    }
    private JSONObject tree(AccessibilityNodeInfo node,String window,List<Integer> path,ScanBudget budget) {
        if (budget.exhausted()) return null;
        budget.visited++;
        if (sensitive(node)) return response("role","protected","name","Protected field");
        Rect bounds=new Rect(); node.getBoundsInScreen(bounds);
        String name=semanticName(node);
        boolean visible=node.isVisibleToUser() && !bounds.isEmpty();
        boolean action=visible && actionable(node,name);
        JSONArray children=new JSONArray();
        int childCount=node.getChildCount();
        for (int i=0;i<childCount;i++) {
            if (path.size()>=44 || budget.exhausted()) { budget.truncated=true; break; }
            AccessibilityNodeInfo child=node.getChild(i);
            if (child==null) continue;
            path.add(i);
            try {
                JSONObject value=tree(child,window,path,budget);
                if (value!=null) children.put(value);
            } finally { path.remove(path.size()-1); child.recycle(); }
        }
        // Eliminate offscreen leaves and anonymous wrapper chains without losing
        // their original accessibility paths, which still back each action ref.
        if (!path.isEmpty() && !action && !node.isScrollable() && (name.isEmpty() || !visible)) {
            if (children.length()==0) return null;
            if (children.length()==1) return children.optJSONObject(0);
        }
        JSONObject data=response("role",cap(node.getClassName(),120),"name",visible?name:"",
            "states",states(node),"visible",visible,
            "bounds",response("x",bounds.left,"y",bounds.top,"width",bounds.width(),"height",bounds.height()));
        try {
            if (action) {
                data.put("ref_id",reference(window,node,path));
            }
            if (children.length()>0) data.put("children",children);
        } catch (JSONException failure) { throw new IllegalStateException(failure); }
        return data;
    }
    private JSONObject snapshot(HubService session,AccessibilityNodeInfo root) {
        return snapshot(session,root,"");
    }
    private JSONObject snapshot(HubService session,AccessibilityNodeInfo root,String since) {
        long now=SystemClock.elapsedRealtime();
        String id=window(root);
        boolean same=cachedData!=null && cachedSession==session && id.equals(cachedData.optString("window_id"));
        JSONObject previous=same?cachedData:null;
        String oldRevision=previous==null?"":previous.optString("revision");
        boolean safe=!hasSensitiveFocus(root);
        if (same && safe && cacheValid && cachedUiRevision==uiRevision && now-cachedAt<=1500) {
            if (oldRevision.equals(since)) return response("ok",true,"data",response(
                "window_id",id,"app",foreground(root),"revision",oldRevision,"unchanged",true,"cache_hit",true,"page_report",cachedData.optJSONObject("page_report")));
            JSONObject data;
            try { data=new JSONObject(cachedData.toString()); data.put("cache_hit",true); }
            catch (JSONException failure) { throw new IllegalStateException(failure); }
            return response("ok",true,"data",data);
        }
        invalidateRefs();
        snapshotSession=session;
        reusableRefs=same && safe?cachedRefKeys:Collections.emptyMap();
        boolean chrome=foreground(root).startsWith("com.android.chrome");
        ScanBudget budget=new ScanBudget(now+(chrome?1000:700),chrome?850:450);
        JSONObject rootData;
        try { rootData=tree(root,id,new ArrayList<>(),budget); }
        finally { reusableRefs=Collections.emptyMap(); }
        String revision=UUID.randomUUID().toString();
        JSONObject data=response("window_id",id,"app",foreground(root),"revision",revision,
            "tree",rootData==null?new JSONObject():rootData,"truncated",budget.truncated,"nodes_scanned",budget.visited,"cache_hit",false);
        try { data.put("page_report",PageReport.build(data,previous)); } catch (JSONException ignored) {}
        cachedData=data; cachedSession=session; cachedUiRevision=uiRevision;
        cachedAt=SystemClock.elapsedRealtime(); cacheValid=safe && !budget.truncated;
        cachedRefKeys=new HashMap<>();
        if (safe) for (Map.Entry<String,Target> entry:refs.entrySet()) {
            Target target=entry.getValue();
            cachedRefKeys.put(refKey(target.path,target.signature),entry.getKey());
        }
        if (safe && previous!=null && !since.isEmpty() && since.equals(oldRevision)
            && !previous.optBoolean("truncated") && !budget.truncated) {
            JSONArray patches=new JSONArray();
            diffTree(previous.optJSONObject("tree"),data.optJSONObject("tree"),new ArrayList<>(),patches);
            if (patches.length()<=80 && patches.toString().length()<data.toString().length()*0.8) {
                return response("ok",true,"data",response("window_id",id,"app",foreground(root),
                    "revision",revision,"base_revision",oldRevision,"patches",patches,
                    "unchanged",patches.length()==0,"truncated",false,"nodes_scanned",budget.visited,"cache_hit",false,"page_report",data.optJSONObject("page_report")));
            }
        }
        return response("ok",true,"data",data);
    }
    private void diffTree(JSONObject before,JSONObject after,List<Integer> path,JSONArray patches) {
        if (patches.length()>80 || before==null || after==null) return;
        JSONArray a=before.optJSONArray("children"),b=after.optJSONArray("children");
        int na=a==null?0:a.length(),nb=b==null?0:b.length();
        boolean same=na==nb;
        for (String key:new String[]{"role","name","states","visible","bounds","ref_id"}) {
            if (!Objects.equals(String.valueOf(before.opt(key)),String.valueOf(after.opt(key)))) { same=false; break; }
        }
        if (!same) {
            patches.put(response("path",new JSONArray(path),"replace",after));
            return;
        }
        for (int i=0;i<na && patches.length()<=80;i++) {
            path.add(i);
            diffTree(a.optJSONObject(i),b.optJSONObject(i),path,patches);
            path.remove(path.size()-1);
        }
    }
    private JSONObject findElements(HubService session,AccessibilityNodeInfo root,String query,int limit) {
        String term=normalized(query);
        if (term.isEmpty() || term.length()>100 || limit<1 || limit>30)
            return failure("INVALID_ARGUMENT","Use a label containing 1–100 characters and a limit of 1–30.");
        invalidateRefs();
        snapshotSession=session;
        JSONArray elements=new JSONArray();
        int[] visited={0};
        long deadline=SystemClock.elapsedRealtime()+1100;
        deepScan(root,window(root),term,limit,elements,new ArrayList<>(),visited,deadline);
        return response("ok",true,"window_id",window(root),"foreground",foreground(root),
            "elements",elements,"scan_truncated",visited[0]>=1400 || SystemClock.elapsedRealtime()>=deadline,
            "limit_reached",elements.length()==limit);
    }
    private void collectMatches(JSONObject node,String term,int limit,JSONArray out) {
        if (node==null || out.length()>=limit) return;
        String name=node.optString("name");
        if (node.optBoolean("visible") && !node.optString("role").equals("protected")
            && normalized(name).contains(term)) {
            JSONObject match=response("name",name,"role",node.optString("role"),"bounds",node.optJSONObject("bounds"),
                "states",node.optJSONArray("states"));
            try {
                if (node.has("ref_id")) match.put("ref_id",node.getString("ref_id"));
            } catch (JSONException failure) { throw new IllegalStateException(failure); }
            out.put(match);
        }
        JSONArray children=node.optJSONArray("children");
        if (children==null) return;
        for (int i=0;i<children.length() && out.length()<limit;i++) {
            collectMatches(children.optJSONObject(i),term,limit,out);
        }
    }

    private AccessibilityNodeInfo observationRoot() {
        AccessibilityNodeInfo root=getRootInActiveWindow();
        if (root!=null) return root;
        List<AccessibilityWindowInfo> windows=getWindows();
        if (windows==null) return null;
        try {
            for (AccessibilityWindowInfo candidate:windows) {
                if (candidate.getType()!=AccessibilityWindowInfo.TYPE_APPLICATION
                    || !candidate.isActive() || !candidate.isFocused()) continue;
                root=candidate.getRoot();
                if (root!=null) return root;
            }
            return null;
        } finally {
            for (AccessibilityWindowInfo candidate:windows) candidate.recycle();
        }
    }

    private void observe(HubService session,JSONObject args,CompletableFuture<JSONObject> result,long expires) {
        String query=normalized(args.optString("query"));
        int limit=args.optInt("limit",12);
        if (query.length()>100 || limit<1 || limit>30) {
            result.complete(failure("INVALID_ARGUMENT","Use up to 100 query characters and a limit of 1–30."));
            return;
        }
        AccessibilityNodeInfo root=observationRoot();
        if (root==null) {
            main.postDelayed(() -> retryObservation(session,args,query,limit,args.optString("window_id"),result,expires),150);
            return;
        }
        String expected;
        try {
            if (protectedWindow(root)) {
                result.complete(failure("PROTECTED_WINDOW","The Android foreground window is protected."));
                return;
            }
            expected=window(root);
            if (!args.optString("window_id").isEmpty() && !expected.equals(args.optString("window_id"))) {
                result.complete(failure("FOREGROUND_CHANGED","Foreground app changed. Inspect the screen again."));
                return;
            }
            if (query.isEmpty()) {
                JSONObject data=snapshot(session,root).optJSONObject("data");
                if (hasObservableChild(data.optJSONObject("tree"))) {
                    result.complete(response("ok",true,"source","accessibility","data",data));
                    return;
                }
            } else {
                JSONObject found=findElements(session,root,query,limit);
                JSONArray matches=found.optJSONArray("elements");
                if (matches!=null && matches.length()>0) {
                    result.complete(response("ok",true,"source","accessibility","window_id",expected,
                        "foreground",foreground(root),"elements",matches,
                        "scan_truncated",found.optBoolean("scan_truncated")));
                    return;
                }
            }
        } finally { root.recycle(); }
        main.postDelayed(() -> retryObservation(session,args,query,limit,expected,result,expires),150);
    }

    private boolean hasObservableChild(JSONObject tree) {
        if (tree==null) return false;
        JSONArray children=tree.optJSONArray("children");
        if (children==null) return false;
        for (int i=0;i<children.length();i++) {
            JSONObject child=children.optJSONObject(i);
            if (child.optString("role").equals("protected")) continue;
            if (child.optBoolean("visible") && (child.has("ref_id") || !child.optString("name").isEmpty())) return true;
            if (hasObservableChild(child)) return true;
        }
        return false;
    }

    private void retryObservation(HubService session,JSONObject args,String query,int limit,String expected,
                                  CompletableFuture<JSONObject> result,long expires) {
        if (result.isDone()) return;
        if (!session.authorized() || SystemClock.elapsedRealtime()>=expires) {
            result.complete(failure("CONTROL_UNAVAILABLE","Permission changed or the observation deadline expired."));
            return;
        }
        try {
            AccessibilityNodeInfo root=observationRoot();
            if (root==null) {
                result.complete(failure("NO_FOREGROUND","Android did not identify a safe foreground window for capture."));
                return;
            }
            try {
                String actual=window(root);
                if (protectedWindow(root)) {
                    result.complete(failure("PROTECTED_WINDOW","The Android foreground window is protected."));
                    return;
                }
                if (!expected.isEmpty() && !expected.equals(actual)) {
                    result.complete(failure("FOREGROUND_CHANGED","Foreground app changed before observation could finish."));
                    return;
                }
                invalidateRefs();
                snapshotSession=session;
                JSONArray matches=new JSONArray();
                long searchUntil=Math.min(expires-700,SystemClock.elapsedRealtime()+1100);
                deepScan(root,actual,query,limit,matches,new ArrayList<>(),new int[]{0},searchUntil);
                if (matches.length()>0) {
                    result.complete(response("ok",true,"source","deep_accessibility","window_id",actual,
                        "foreground",foreground(root),"elements",matches));
                    return;
                }
                // A missing label is not evidence that accessibility is broken.
                // Return the no-match result, instead of automatically capturing
                // the entire screen for every unsuccessful text search.
                if (!query.isEmpty() || !args.optBoolean("screenshot_fallback",true)) {
                    result.complete(response("ok",true,"source","deep_accessibility","window_id",actual,
                        "foreground",foreground(root),"elements",matches));
                    return;
                }
                if (hasSensitiveFocus(root) || SystemClock.elapsedRealtime()>=expires-500) {
                    result.complete(failure("CAPTURE_UNAVAILABLE","Protected input is focused or capture time is exhausted."));
                    return;
                }
                capture(session,actual,result,true);
            } finally { root.recycle(); }
        } catch (RuntimeException failure) {
            result.complete(error("Android could not complete the second observation pass"));
        }
    }

    // Search locally, matching labels and resource IDs without constructing a
    // complete JSON tree. Keep the actual path and reject stale element refs.
    private void deepScan(AccessibilityNodeInfo node,String windowId,String query,int limit,JSONArray out,
                          List<Integer> path,int[] visited,long deadline) {
        if (visited[0]++>=1400 || out.length()>=limit || SystemClock.elapsedRealtime()>=deadline || sensitive(node)) return;
        String name=semanticName(node);
        String resourceId=cap(node.getViewIdResourceName(),160);
        String searchable=normalized(name+" "+resourceId);
        boolean actionable=actionable(node,name);
        Rect bounds=new Rect(); node.getBoundsInScreen(bounds);
        if (!path.isEmpty() && node.isVisibleToUser() && !bounds.isEmpty() &&
            (query.isEmpty() ? actionable || !name.isEmpty() : searchable.contains(query))) {
            JSONObject match=response("name",name,"role",cap(node.getClassName(),120),"resource_id",resourceId,
                "states",states(node),"bounds",response("x",bounds.left,"y",bounds.top,"width",bounds.width(),"height",bounds.height()));
            if (actionable) {
                String ref="a"+UUID.randomUUID().toString().replace("-","");
                refs.put(ref,new Target(windowId,signature(node),stableIdentity(node),path));
                try { match.put("ref_id",ref); }
                catch (JSONException failure) { throw new IllegalStateException(failure); }
            }
            out.put(match);
        }
        if (path.size()>=44) return;
        int childCount=node.getChildCount();
        for (int i=0;i<childCount && visited[0]<1400 && out.length()<limit
            && SystemClock.elapsedRealtime()<deadline;i++) {
            AccessibilityNodeInfo child=node.getChild(i);
            if (child==null) continue;
            path.add(i);
            try { deepScan(child,windowId,query,limit,out,path,visited,deadline); }
            finally { path.remove(path.size()-1); child.recycle(); }
        }
    }

    private boolean hasSensitiveFocus(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo focus=root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        try { return focus!=null && sensitive(focus); }
        finally { if (focus!=null) focus.recycle(); }
    }

    private AccessibilityNodeInfo resolvePath(AccessibilityNodeInfo root,Target target) {
        AccessibilityNodeInfo node=AccessibilityNodeInfo.obtain(root);
        for (int index:target.path) {
            if (node==null) break;
            AccessibilityNodeInfo child=node.getChild(index);
            node.recycle(); node=child;
        }
        return node;
    }
    private boolean validClickNode(AccessibilityNodeInfo node,int windowId) {
        return node!=null && node.getWindowId()==windowId && !sensitive(node) &&
            node.isEnabled() && node.isVisibleToUser() && clickable(node);
    }
    private void scanIdentity(AccessibilityNodeInfo node,int windowId,String identity,
                              Rect frame,ScanBudget budget,List<AccessibilityNodeInfo> matches,int depth) {
        if (matches.size()>1 || budget.exhausted()) return;
        budget.visited++;
        if (sensitive(node) || node.getWindowId()!=windowId) return;
        Rect bounds=new Rect(); node.getBoundsInScreen(bounds);
        if (depth>2 && !node.isVisibleToUser() && (bounds.isEmpty() || !Rect.intersects(frame,bounds))) return;
        if (validClickNode(node,windowId) && identity.equals(stableIdentity(node)) && distinctExact(matches,node))
            matches.add(AccessibilityNodeInfo.obtain(node));
        if (depth>=48 && node.getChildCount()>0) { budget.truncated=true; return; }
        for (int i=0;i<node.getChildCount() && matches.size()<2;i++) {
            if (budget.exhausted()) return;
            AccessibilityNodeInfo child=node.getChild(i);
            if (child==null) continue;
            try { scanIdentity(child,windowId,identity,frame,budget,matches,depth+1); }
            finally { child.recycle(); }
        }
    }
    private AccessibilityNodeInfo uniqueIdentity(AccessibilityNodeInfo root,String identity,long deadline) {
        if (identity.isEmpty()) return null;
        List<AccessibilityNodeInfo> matches=new ArrayList<>();
        Rect frame=new Rect(); root.getBoundsInScreen(frame);
        ScanBudget budget=new ScanBudget(deadline,1800);
        try {
            scanIdentity(root,root.getWindowId(),identity,frame,budget,matches,0);
            if (!budget.truncated && matches.size()==1) return AccessibilityNodeInfo.obtain(matches.get(0));
            return null;
        } finally { recycleNodes(matches); }
    }
    // Coordinates come only from the refreshed, uniquely identified control.
    // Reject covered points (including IME, overlays and system dialogs).
    private boolean safeTapPoint(AccessibilityNodeInfo root,AccessibilityNodeInfo node,Rect bounds) {
        if (!validClickNode(node,root.getWindowId()) || !node.refresh() ||
            !validClickNode(node,root.getWindowId()) || !sameForeground(root)) return false;
        Rect frame=new Rect(); root.getBoundsInScreen(frame); node.getBoundsInScreen(bounds);
        Rect screen=getSystemService(android.view.WindowManager.class).getCurrentWindowMetrics().getBounds();
        if (bounds.isEmpty() || !frame.contains(bounds) || !screen.contains(bounds)) return false;
        int x=bounds.centerX(),y=bounds.centerY(),layer=Integer.MIN_VALUE;
        List<AccessibilityWindowInfo> windows=getWindows();
        if (windows==null) return false;
        try {
            for (AccessibilityWindowInfo w:windows) if (w.getId()==root.getWindowId()) layer=w.getLayer();
            if (layer==Integer.MIN_VALUE) return false;
            for (AccessibilityWindowInfo w:windows) {
                if (w.getId()==root.getWindowId() || w.getLayer()<layer) continue;
                Rect other=new Rect(); w.getBoundsInScreen(other);
                if (other.contains(x,y)) return false;
            }
            return true;
        } finally { for (AccessibilityWindowInfo w:windows) w.recycle(); }
    }
    private boolean dispatchSafeTap(HubService session,AccessibilityNodeInfo root,AccessibilityNodeInfo node,
                                    CompletableFuture<JSONObject> result,long deadline,Runnable completed,Runnable cancelled) {
        Rect bounds=new Rect();
        String identity=stableIdentity(node),sig=signature(node);
        if (identity.isEmpty() || !safeTapPoint(root,node,bounds) ||
            !identity.equals(stableIdentity(node)) || !sig.equals(signature(node)) ||
            !session.authorized() || result.isDone() || SystemClock.elapsedRealtime()>=deadline-100) return false;
        Path path=new Path(); path.moveTo(bounds.centerX(),bounds.centerY());
        invalidateRefs();
        return dispatchGesture(new GestureDescription.Builder()
            .addStroke(new GestureDescription.StrokeDescription(path,0,45)).build(),new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription gesture) { if (!result.isDone()) completed.run(); }
                @Override public void onCancelled(GestureDescription gesture) { if (!result.isDone()) cancelled.run(); }
            },main);
    }
    private void clickRef(HubService session,AccessibilityNodeInfo root,JSONObject args,
                          CompletableFuture<JSONObject> result,long expires) {
        String pkg=foreground(root);
        Target target=refs.get(args.optString("ref_id"));
        if (snapshotSession!=session || target==null || !target.window.equals(window(root)) || hasSensitiveFocus(root)) {
            finishAction(session,args,failure("STALE_REF","Refresh the foreground page; reference is unavailable"),pkg,result,expires); return;
        }
        long deadline=Math.min(expires-1200,SystemClock.elapsedRealtime()+1500);
        AccessibilityNodeInfo node=resolvePath(root,target);
        boolean recovered=false;
        try {
            if (node==null || !node.refresh() || !validClickNode(node,root.getWindowId()) ||
                !target.signature.equals(signature(node)) || (!target.identity.isEmpty() && !target.identity.equals(stableIdentity(node)))) {
                if (node!=null) node.recycle();
                node=null;
                node=uniqueIdentity(root,target.identity,deadline);
                recovered=true;
            }
            if (!validClickNode(node,root.getWindowId()) || !node.refresh() || !validClickNode(node,root.getWindowId()) ||
                (!target.identity.isEmpty() && !target.identity.equals(stableIdentity(node))) ||
                !sameForeground(root) || !session.authorized() || result.isDone() || SystemClock.elapsedRealtime()>=deadline) {
                finishAction(session,args,failure("TARGET_NOT_VERIFIED","Target changed, is ambiguous, or cannot be verified"),pkg,result,expires); return;
            }
            final boolean wasRecovered=recovered;
            String sig=signature(node),windowId=window(root);
            long before=uiRevision;
            boolean nativeSupported=(node.getActions() & AccessibilityNodeInfo.ACTION_CLICK)!=0;
            if(nativeSupported)mapBeforeClick(root,node,deadline-100);
            if (nativeSupported && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                invalidateRefs();
                finishAction(session,args,response("ok",true,"action",response("ok",true),"method","accessibility","recovered_ref",wasRecovered),pkg,result,expires);
                return;
            }
            AppMap.get(this).resetContext();
            // Wait briefly after explicit native rejection for possible UI
            // changes. Never repeat an accepted or uncertain gesture.
            invalidateRefs();
            awaitUi(pkg,result,() -> recoverCoordinate(session,args,result,expires,deadline,pkg,windowId,
                target.identity,sig,before,wasRecovered,nativeSupported),120,150);
        } finally { if (node!=null) node.recycle(); }
    }
    private void recoverCoordinate(HubService session,JSONObject args,CompletableFuture<JSONObject> result,
                                   long expires,long deadline,String pkg,String windowId,String identity,
                                   String signature,long before,boolean recovered,boolean nativeRejected) {
        if (result.isDone()) return;
        AccessibilityNodeInfo root=observationRoot();
        try {
            if (root!=null && session.authorized() && current==this && before==uiRevision &&
                windowId.equals(window(root)) && !protectedWindow(root) && !hasSensitiveFocus(root)) {
                AccessibilityNodeInfo candidate=uniqueIdentity(root,identity,deadline);
                try {
                    if (candidate!=null && before==uiRevision && signature.equals(signature(candidate)) &&
                        dispatchSafeTap(session,root,candidate,result,deadline,
                            () -> finishAction(session,args,response("ok",true,"action",response("ok",true),
                                "method","verified_coordinate","recovered_ref",recovered,
                                "native_rejected",nativeRejected),pkg,result,expires),
                            () -> finishAction(session,args,failure("GESTURE_CANCELLED","Coordinate gesture cancelled; not retried"),pkg,result,expires))) return;
                } finally { if (candidate!=null) candidate.recycle(); }
            }
            finishAction(session,args,failure("CLICK_NOT_VERIFIED","Native click unavailable/rejected; safe coordinate fallback could not be verified"),pkg,result,expires);
        } catch (RuntimeException failure) {
            finishAction(session,args,failure("CLICK_RECOVERY_FAILED","Coordinate recovery could not be verified"),pkg,result,expires);
        } finally { if (root!=null) root.recycle(); }
    }
    private JSONObject mutate(HubService session,AccessibilityNodeInfo root,JSONObject args,String op,long expires) {
        Target target=refs.get(args.optString("ref_id"));
        String expected=args.optString("window_id");
        if (snapshotSession!=session || target==null || !target.window.equals(window(root)) || (!expected.isEmpty() && !expected.equals(window(root))))
            return error("Take a fresh snapshot of the foreground app");
        AccessibilityNodeInfo node=AccessibilityNodeInfo.obtain(root);
        try {
            for (int index:target.path) {
                if (node==null) break;
                AccessibilityNodeInfo child=node.getChild(index);
                node.recycle();
                node=child;
            }
            if (node==null || sensitive(node) || !node.isEnabled() || !node.isVisibleToUser() || !signature(node).equals(target.signature))
                return error("Element changed. Take a new snapshot");
            if (!session.authorized() || SystemClock.elapsedRealtime()>=expires) return error("Action expired or permission revoked");
            boolean success;
            switch (op) {
                case "native_focus":
                    success=node.isFocused() || (node.isFocusable() && node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)); break;
                case "native_select":
                    success=node.isSelected() || node.performAction(AccessibilityNodeInfo.ACTION_SELECT); break;
                case "native_select_all":
                    CharSequence value=node.getText();
                    Bundle selection=new Bundle();
                    selection.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT,0);
                    selection.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT,value==null?0:value.length());
                    success=node.isEditable() && node.isFocused() && node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION,selection); break;
                case "native_type":
                    success=setText(node,args.optString("text")); break;
                default:
                    success=node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            invalidateRefs();
            if (!success) return error("Android rejected the element action");
            return response("ok",true,"action",response("ok",true));
        } finally { if (node!=null) node.recycle(); }
    }
    // Accessibility ACTION_CLICK being accepted does not mean Chrome has
    // rendered the next page yet. Return a fresh inspection after a short
    // bounded quiet period, and never issue a second click automatically.
    private void finishAction(HubService session,JSONObject args,JSONObject action,
                              String packageId,CompletableFuture<JSONObject> result,long expires) {
        if (!args.optBoolean("inspect_after",true) && action.optBoolean("ok")) {
            result.complete(action); return;
        }
        long now=SystemClock.elapsedRealtime();
        long latest=Math.min(expires-1100,now+650);
        long delay=packageId.startsWith("com.android.chrome")?200:90;
        awaitUi(packageId,result,() -> inspectAfterAction(session,action,packageId,result,latest),
            Math.max(0,Math.min(45,latest-now)),Math.max(0,Math.min(delay,latest-now)));
    }
    private void inspectAfterAction(HubService session,JSONObject action,String packageId,
                                    CompletableFuture<JSONObject> result,long latest) {
        if (result.isDone()) return;
        if (!session.authorized() || current!=this) {
            result.complete(failure("CONTROL_UNAVAILABLE","Control changed after action dispatch.")); return;
        }
        long now=SystemClock.elapsedRealtime();
        if (now<latest && packageId.equals(lastUiPackage) && now-lastUiChange<90) {
            awaitUi(packageId,result,() -> inspectAfterAction(session,action,packageId,result,latest),
                Math.min(45,latest-now),Math.min(90,latest-now));
            return;
        }
        AccessibilityNodeInfo fresh=observationRoot();
        try {
            action.put("inspection",fresh==null ? error("No current window") :
                (protectedWindow(fresh) || hasSensitiveFocus(fresh) || !packageId.equals(foreground(fresh))) ? error("Foreground changed or protected") : snapshot(session,fresh));
            action.put("inspection_state",now>=latest?"deadline":"settled");
            result.complete(action);
        } catch (Exception failure) {
            result.complete(response("ok",true,"action",action,"inspection",error("Post-action inspection unavailable")));
        } finally { if (fresh!=null) fresh.recycle(); }
    }
    private boolean setText(AccessibilityNodeInfo node,String value) {
        if (!node.isEditable() || sensitive(node) || value.length()>8000) return false;
        Bundle bundle=new Bundle();
        bundle.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,value);
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,bundle);
    }
    private void execute(HubService session,String op,JSONObject args,CompletableFuture<JSONObject> result,long expires) {
        if (op.equals("native_status")) { result.complete(response("ok",true,"data",response("engine","Android Accessibility"))); return; }
        switch (op) {
            case "launch":
                result.complete(launch(args.optString("app")));
                return;
            case "android_list_apps":
                result.complete(listApps(args.optString("query"),args.optInt("offset"),args.optInt("limit",40)));
                return;
            case "android_open_app":
                openApp(session,args.optString("package_id"),result,expires);
                return;
            case "android_observe":
                observe(session,args,result,expires);
                return;
            case "android_batch":
                startBatch(session,args,result,expires);
                return;
            case "android_atlas_clear":
                atlas.clear();AdaptiveStats.get(this).clear();AppMap.get(this).clear();WebMap.get(this).clear();result.complete(response("ok",true,"local_memory_cleared",true));return;
            case "android_demo_export":
                result.complete(failure("TEACHING_REPLACED","Use structural app maps"));return;
            case "android_map_list":
                result.complete(AppMap.get(this).catalog(true));return;
            case "android_map_read":
                result.complete(AppMap.get(this).read(args.optString("package_id"),true));return;
            case "android_web_map_read":
                result.complete(WebMap.get(this).read(webUri(args.optString("url"),false)));return;
            case "android_map_current":
                AppMap map=AppMap.get(this);
                String pkg=args.optString("package_id");
                AccessibilityNodeInfo active=getRootInActiveWindow();
                if(active==null){result.complete(failure("MAP_STATE_CHANGED","No foreground"));return;}
                try{
                    if(!map.eligible(pkg)||!map.sharing()||!pkg.equals(String.valueOf(active.getPackageName()))||protectedWindow(active)||hasSensitiveFocus(active)){
                        result.complete(failure("MAP_STATE_CHANGED","Foreground or map sharing not allowed"));return;
                    }
                    try(AppMap.Frame frame=AppMap.capture(active,pkg,SystemClock.elapsedRealtime()+300)){
                        String observed=map.observe(frame);
                        if(observed.isEmpty()){result.complete(response("ok",false,"error_code","MAP_INCOMPLETE","error","No complete structural state; safe partial controls may have been learned","retained_controls",frame.nodes.size(),"scan_incomplete",frame.incomplete));return;}
                        result.complete(response("ok",true,"package_id",pkg,"state_id",observed));
                    }
                }finally{active.recycle();}
                return;
            case "android_map_step":
                runMapStep(session,args,result,expires);return;
            case "android_browse":
                new BrowserMission(session,args,result,expires).start();
                return;
            default:
                break;
        }
        AccessibilityNodeInfo root=getRootInActiveWindow();
        if (root==null) { result.complete(failure("NO_FOREGROUND","No foreground app is available")); return; }
        try {
            if (protectedWindow(root)) { result.complete(failure("PROTECTED_WINDOW","Android Settings, system dialogs and Desktop Agent Hub are protected. Open another app or use android_open_app.")); return; }
            String expected=args.optString("window_id");
            String title=args.optString("window_title");
            if ((!expected.isEmpty() && !expected.equals(window(root))) || (!title.isEmpty() && !title.equals(foreground(root)))) {
                result.complete(failure("FOREGROUND_CHANGED","Foreground app changed. Inspect the screen again.")); return;
            }
            switch (op) {
                case "native_windows":
                    result.complete(response("ok",true,"data",new JSONArray().put(response("id",window(root),
                        "title",foreground(root),"app",foreground(root),"is_focused",true)))); break;
                case "android_find_elements":
                    result.complete(findElements(session,root,args.optString("query"),args.optInt("limit",12)));
                    break;
                case "native_snapshot":
                    String app=args.optString("app");
                    result.complete(app.isEmpty() || foreground(root).equalsIgnoreCase(app)
                        ? snapshot(session,root,args.optString("since_revision")) : error("Requested app is not in the foreground")); break;
                case "android_live_click":
                    clickLive(session,root,args,result,expires);break;
                case "native_click":
                    clickRef(session,root,args,result,expires); break;
                case "native_type":
                case "native_focus":
                case "native_select":
                case "native_select_all":
                    finishAction(session,args,mutate(session,root,args,op,expires),foreground(root),result,expires); break;
                case "screen_info":
                    Rect frame=new Rect(); root.getBoundsInScreen(frame);
                    Rect display=getSystemService(android.view.WindowManager.class).getCurrentWindowMetrics().getBounds();
                    result.complete(response("ok",true,"foreground",foreground(root),"window_id",window(root),
                        "width",display.width(),"height",display.height(),
                        "foreground_bounds",response("x",frame.left,"y",frame.top,"width",frame.width(),"height",frame.height()))); break;
                case "keyboard":
                    AccessibilityNodeInfo focus=root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                    try {
                        result.complete(focus!=null && setText(focus,args.optString("text"))
                            ? response("ok",true,"foreground",foreground(root)) : error("Focus an editable field first"));
                    } finally { if (focus!=null) focus.recycle(); }
                    invalidateRefs();
                    break;
                case "mouse":
                    tap(session,root,args,result,expires); break;
                case "screenshot":
                    if (args.optInt("screen",0)!=0) { result.complete(error("Only screen 0 is available")); break; }
                    if (hasSensitiveFocus(root)) { result.complete(error("Protected input is focused")); break; }
                    capture(session,window(root),result,false); break;
                default:
                    result.complete(error("Action unavailable on Android"));
            }
        } finally { root.recycle(); }
    }
    private void tap(HubService session,AccessibilityNodeInfo root,JSONObject args,CompletableFuture<JSONObject> result,long expires) {
        if (!args.optString("action").equals("click")) { result.complete(error("Android supports taps. Set action to click.")); return; }
        Rect bounds=new Rect(); root.getBoundsInScreen(bounds);
        int x=args.optInt("x",-1),y=args.optInt("y",-1);
        if (!bounds.contains(x,y)) { result.complete(error("Tap is outside the foreground app")); return; }
        String packageId=foreground(root);
        Path path=new Path(); path.moveTo(x,y);
        invalidateRefs();
        boolean accepted=dispatchGesture(new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(path,0,45)).build(),
            new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription gesture) {
                    finishAction(session,args,response("ok",true,"action","click","x",x,"y",y),packageId,result,expires);
                }
                @Override public void onCancelled(GestureDescription gesture) { result.complete(error("Tap was cancelled")); }
            },main);
        if (!accepted) result.complete(error("Android refused the tap"));
    }
    // Execute a short, explicit sequence entirely on the Android UI thread.
    // Every mutation resolves its exact label again against the current safe app.
    private void startBatch(HubService session,JSONObject args,CompletableFuture<JSONObject> result,long expires) {
        JSONArray steps=args.optJSONArray("steps");
        String pkg=args.optString("package_id");
        strictReflex=args.optBoolean("strict_chain",false);
        if (steps==null || steps.length()<1 || steps.length()>8 || !validPackage(pkg) || protectedPackage(pkg)) {
            result.complete(failure("INVALID_ARGUMENT","Use 1–8 steps and an observed, non-protected package."));
            return;
        }
        for (int i=0;i<steps.length();i++) {
            JSONObject step=steps.optJSONObject(i);
            if (step==null) { result.complete(error("Invalid batch step")); return; }
            String op=step.optString("op"),label=step.optString("label"),value=step.optString("text"),expect=step.optString("expect");
            boolean scrolling=op.equals("scroll") || op.equals("seek");
            String direction=step.optString("direction","down");
            if (!(op.equals("click") || op.equals("type") || op.equals("wait") || scrolling) ||
                (!op.equals("scroll") && label.trim().isEmpty()) || label.length()>150 || expect.length()>150 ||
                (scrolling && (!(direction.equals("down") || direction.equals("up") || direction.equals("left") || direction.equals("right")) ||
                    step.optInt("max_scrolls",3)<1 || step.optInt("max_scrolls",3)>6)) ||
                (scrolling && !expect.isEmpty()) ||
                step.optString("require_visible").length()>150 || step.optString("skip_if_visible").length()>150 ||
                step.optString("abort_if_visible").length()>150 ||
                ("@focused_editor".equals(label) && (!"type".equals(op) || !strictReflex || !value.equals(expect) || step.optBoolean("expect_selected",false))) ||
                (strictReflex && (op.equals("click") || op.equals("type")) && expect.trim().isEmpty()) ||
                (!strictReflex && (!step.optString("require_visible").isEmpty() || !step.optString("skip_if_visible").isEmpty() || !step.optString("abort_if_visible").isEmpty())) ||
                step.optInt("wait_ms",1800)<100 || step.optInt("wait_ms",1800)>4000 ||
                (op.equals("type") && (value.isEmpty() || value.length()>500))) {
                result.complete(failure("INVALID_ARGUMENT","Invalid batch step "+(i+1))); return;
            }
        }
        runBatchStep(session,pkg,steps,0,new JSONArray(),args.optBoolean("inspect_after",true),result,expires);
    }
    private boolean exactLabel(AccessibilityNodeInfo node,String term) {
        // Chromium virtual nodes may expose the accessible name only as a
        // content description or hint, not as searchable Android text.
        return normalized(label(node)).equals(term) ||
            normalized(cap(node.getContentDescription(),240)).equals(term) ||
            normalized(cap(node.getText(),1000)).equals(term) ||
            (node.isEditable() && normalized(cap(node.getHintText(),240)).equals(term));
    }
    private void clearTypeTarget() {
        if(activeTypeTarget!=null){activeTypeTarget.recycle();activeTypeTarget=null;}
    }
    private boolean isFocusedField(AccessibilityNodeInfo node,int windowId) {
        if(node==null || node.getWindowId()!=windowId || sensitive(node) ||
            !node.isVisibleToUser() || !node.isEnabled() || !node.isEditable() || !node.isFocused())return false;
        Rect b=new Rect();node.getBoundsInScreen(b);return !b.isEmpty();
    }
    private boolean eligibleExact(AccessibilityNodeInfo node,int windowId,String term,String op) {
        if("@focused_editor".equals(term))
            return ("type".equals(op)||"wait".equals(op)) && isFocusedField(node,windowId);
        if (node.getWindowId()!=windowId || sensitive(node) ||
            !node.isVisibleToUser() || !node.isEnabled()) return false;
        Rect b=new Rect(); node.getBoundsInScreen(b);
        return !b.isEmpty() && (exactLabel(node,term) || ((op.equals("click") || op.equals("selected")) && normalized(semanticName(node)).equals(term))) &&
            (!op.equals("click") || clickable(node)) &&
            (!op.equals("selected") || node.isSelected() || node.isChecked()) &&
            (!op.equals("type") || node.isEditable());
    }
    private boolean distinctExact(List<AccessibilityNodeInfo> found,AccessibilityNodeInfo node) {
        for (AccessibilityNodeInfo prior:found) if (prior.equals(node)) return false;
        return true;
    }
    private static final class ExactSearch {
        final List<AccessibilityNodeInfo> nodes=new ArrayList<>();
        boolean incomplete;
        String source="native";
    }
    private boolean enoughExact(ExactSearch search,String op) {
        return search.nodes.size()>=(op.equals("wait")||op.equals("selected")?1:2);
    }
    private String matchEvidence(AccessibilityNodeInfo n,String term) {
        if("@focused_editor".equals(term))return "focus";
        if(normalized(cap(n.getText(),1000)).equals(term))return "text";
        if(normalized(cap(n.getContentDescription(),240)).equals(term))return "description";
        if(n.isEditable() && normalized(cap(n.getHintText(),240)).equals(term))return "hint";
        return "semantic";
    }
    private void recordProbe(AccessibilityNodeInfo root,String term,String op,ExactSearch search,long start) {
        HubService hub=HubService.current;
        if(hub==null || !hub.authorized() || protectedWindow(root) || hasSensitiveFocus(root))return;
        try {AdaptiveStats.get(this).probe(foreground(root),op,search.source,SystemClock.elapsedRealtime()-start,
            search.nodes.size(),search.incomplete,search.nodes.size()==1?matchEvidence(search.nodes.get(0),term):null);}
        catch(RuntimeException ignored){}
    }
    private ExactSearch nativeExact(AccessibilityNodeInfo root,String wanted,String term,String op) {
        ExactSearch search=new ExactSearch();
        List<AccessibilityNodeInfo> candidates=root.findAccessibilityNodeInfosByText(wanted);
        if(candidates!=null)for(AccessibilityNodeInfo node:candidates){
            if(node==null)continue;boolean keep=false;
            try{
                keep=!enoughExact(search,op)&&eligibleExact(node,root.getWindowId(),term,op)&&distinctExact(search.nodes,node);
                if(keep)search.nodes.add(node);
            }finally{if(!keep)node.recycle();}
        }
        return search;
    }
    private ExactSearch exactNodes(AccessibilityNodeInfo root,String wanted,String op,long deadline) {
        String term=normalized(wanted);
        ExactSearch search=new ExactSearch();
        boolean chrome=foreground(root).startsWith("com.android.chrome");
        long started=SystemClock.elapsedRealtime();
        if("@focused_editor".equals(term)) {
            search.source="focused_editor";
            AccessibilityNodeInfo node=root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if(node!=null) {
                if(eligibleExact(node,root.getWindowId(),term,op))search.nodes.add(node);
                else node.recycle();
            }
            recordProbe(root,term,op,search,started);return search;
        }
        boolean read=op.equals("wait")||op.equals("selected");
        String preference=AdaptiveStats.get(this).choose(foreground(root),op,chrome,read);
        boolean nativeFirst="native".equals(preference);
        // Learning only chooses a resolver order. It never authorizes a
        // mutation from a score or changes any eligibility requirement.
        if(nativeFirst){
            search=nativeExact(root,wanted,term,op);
            recordProbe(root,term,op,search,started);
            if(!search.nodes.isEmpty())return search;
        }
        started=SystemClock.elapsedRealtime();
        search.source="tree";
        Rect frame=new Rect(); root.getBoundsInScreen(frame);
        ScanBudget budget=new ScanBudget(deadline,1800);
        try {
            scanExact(root,root.getWindowId(),frame,term,op,search,budget,0,chrome);
            search.incomplete=budget.truncated;
            recordProbe(root,term,op,search,started);
            // Alternate read strategy only before a dispatch, within the
            // same deadline. A truncated mutation search remains unknown.
            if(!nativeFirst && read && search.nodes.isEmpty() && SystemClock.elapsedRealtime()+80<deadline){
                long nstart=SystemClock.elapsedRealtime();
                ExactSearch alt=nativeExact(root,wanted,term,op);
                recordProbe(root,term,op,alt,nstart);
                if(!alt.nodes.isEmpty())return alt;
            }
            return search;
        } catch (RuntimeException failure) {
            recycleNodes(search.nodes);
            throw failure;
        }
    }
    private void scanExact(AccessibilityNodeInfo node,int windowId,Rect frame,String term,String op,
                           ExactSearch search,ScanBudget budget,int depth,boolean chrome) {
        if (enoughExact(search,op) || budget.exhausted()) return;
        budget.visited++;
        if (sensitive(node) || node.getWindowId()!=windowId) return;
        if (eligibleExact(node,windowId,term,op) && distinctExact(search.nodes,node)) {
            search.nodes.add(AccessibilityNodeInfo.obtain(node));
            if (enoughExact(search,op)) return;
        }
        int count=node.getChildCount();
        if (count==0) return;
        if (depth>=48) { budget.truncated=true; return; }
        // Chromium exposes offscreen web items with empty or out-of-viewport
        // bounds. Skip those subtrees only when the node is also invisible,
        // never merely because its label is blank.
        if (chrome && depth>2 && !node.isVisibleToUser()) {
            Rect bounds=new Rect(); node.getBoundsInScreen(bounds);
            if (bounds.isEmpty() || !Rect.intersects(frame,bounds)) return;
        }
        for (int i=0;i<count && !enoughExact(search,op);i++) {
            if (budget.exhausted()) return;
            AccessibilityNodeInfo child=node.getChild(i);
            if (child==null) continue;
            try { scanExact(child,windowId,frame,term,op,search,budget,depth+1,chrome); }
            finally { child.recycle(); }
        }
    }
    private boolean sameForeground(AccessibilityNodeInfo original) {
        AccessibilityNodeInfo active=observationRoot();
        try { return active!=null && !protectedWindow(active) && !hasSensitiveFocus(active)
            && window(active).equals(window(original)); }
        finally { if (active!=null) active.recycle(); }
    }
    private void recycleNodes(List<AccessibilityNodeInfo> nodes) {
        for (AccessibilityNodeInfo node:nodes) node.recycle();
    }
    private void finishBatch(HubService session,String pkg,JSONArray results,boolean inspect,
                             CompletableFuture<JSONObject> result,boolean ok,String reason) {
        clearTypeTarget();
        if (result.isDone()) return;
        int completed=results.length();
        if (strictReflex && !ok && activeReflexStep>0) completed=Math.min(completed,activeReflexStep-1);
        JSONObject out=response("ok",ok,"completed_steps",completed,"results",results);
        try {
            if (strictReflex) out.put("reflex_version",5);
            if (!ok) {
                out.put("error",reason);
                if (strictReflex && activeReflexStep>0) out.put("failed_step",response(
                    "step",activeReflexStep,"op",activeReflexOp,"action_dispatched",activeReflexDispatched,
                    "timing",response("elapsed_ms",Math.max(0,SystemClock.elapsedRealtime()-activeReflexStart),
                        "attempts",activeReflexAttempts,"ref_resolutions",activeReflexRecoveries)));
            }
            if ((inspect || !ok) && session.authorized() && current==this) {
                AccessibilityNodeInfo root=observationRoot();
                try {
                    if (root!=null && !protectedWindow(root) && !hasSensitiveFocus(root) && pkg.equals(foreground(root)))
                        out.put("inspection",snapshot(session,root));
                } finally { if (root!=null) root.recycle(); }
            }
        } catch (Exception ignored) {}
        result.complete(out);
    }
    private void runBatchStep(HubService session,String pkg,JSONArray steps,int i,JSONArray results,
                              boolean inspect,CompletableFuture<JSONObject> result,long expires) {
        if (result.isDone()) return;
        if (i>=steps.length()) { finishBatch(session,pkg,results,inspect,result,true,""); return; }
        long stepStarted=SystemClock.elapsedRealtime();
        JSONObject step=steps.optJSONObject(i);
        beginReflexStep(i+1,step.optString("op"),stepStarted);
        if (!session.authorized() || current!=this || SystemClock.elapsedRealtime()>=expires-1100) {
            finishBatch(session,pkg,results,false,result,false,"Permission changed or batch deadline reached"); return;
        }
        long until=Math.min(expires-1200,stepStarted+step.optInt("wait_ms",1800));
        if (step.optString("op").equals("scroll") || step.optString("op").equals("seek")) {
            runScrollStep(session,pkg,steps,i,results,inspect,result,expires,until,stepStarted,0,false);
            return;
        }
        attemptBatchStep(session,pkg,steps,i,results,inspect,result,expires,until,stepStarted,0);
    }
    // Three-valued read: 1 = visible, 0 = complete scan without match,
    // -1 = unknown. A truncated read never authorizes a conditional mutation.
    private int reflexVisible(AccessibilityNodeInfo root,String label,long deadline) {
        if (SystemClock.elapsedRealtime()>=deadline) return -1;
        ExactSearch probe=exactNodes(root,label,"wait",deadline);
        try { return !probe.nodes.isEmpty()?1:probe.incomplete?-1:0; }
        finally { recycleNodes(probe.nodes); }
    }
    private String reflexGuards(AccessibilityNodeInfo root,JSONObject step,long until,boolean verifying) {
        if (!strictReflex) return "ok";
        String abort=step.optString("abort_if_visible");
        if (!abort.isEmpty()) {
            int state=reflexVisible(root,abort,until);
            if (state!=0) return state==1?"Unexpected visible state":"Unexpected-state guard could not be verified";
        }
        if (verifying) return "ok";
        String skip=step.optString("skip_if_visible");
        if (!skip.isEmpty()) {
            int state=reflexVisible(root,skip,until);
            if (state==1) return "skip";
            if (state<0) return "Skip condition could not be verified";
        }
        String require=step.optString("require_visible");
        if (!require.isEmpty()) {
            boolean selected=step.optBoolean("require_selected",false);
            if(selected?!"present".equals(learnProbe(root,require,true,until)):reflexVisible(root,require,until)!=1)
                return "Required screen state not verified";
        }
        return "ok";
    }
    private void skipReflexStep(HubService session,String pkg,JSONArray steps,int i,JSONArray results,
                                boolean inspect,CompletableFuture<JSONObject> result,long expires,long started) {
        results.put(response("step",i+1,"op",steps.optJSONObject(i).optString("op"),
            "action_accepted",false,"verified",true,"skipped",true,"decision","already_satisfied",
            "timing",reflexTiming(SystemClock.elapsedRealtime()-started,activeReflexAttempts,0)));
        main.post(() -> runBatchStep(session,pkg,steps,i+1,results,inspect,result,expires));
    }
    // Local reflex: scan the foreground, scroll if the exact target is not
    // visible, and rescan after the accessibility event. No remote AI call.
    private void runScrollStep(HubService session,String pkg,JSONArray steps,int i,JSONArray results,
                               boolean inspect,CompletableFuture<JSONObject> result,long expires,long until,
                               long started,int scrolled,boolean observedScroll) {
        if (result.isDone()) return;
        if (!session.authorized() || current!=this || SystemClock.elapsedRealtime()>=expires-1100) {
            finishBatch(session,pkg,results,false,result,false,"Permission changed or workflow deadline reached"); return;
        }
        JSONObject step=steps.optJSONObject(i);
        boolean seek=step.optString("op").equals("seek");
        String direction=step.optString("direction","down"), wanted=step.optString("label");
        int max=seek?step.optInt("max_scrolls",3):1;
        activeReflexAttempts=scrolled+1;
        AccessibilityNodeInfo root=observationRoot();
        if (root==null) { finishBatch(session,pkg,results,false,result,false,"No foreground window"); return; }
        try {
            if (protectedWindow(root) || hasSensitiveFocus(root) || !pkg.equals(foreground(root))) {
                finishBatch(session,pkg,results,false,result,false,"Foreground changed or protected input is focused"); return;
            }
            String guard=reflexGuards(root,step,Math.min(until,expires-1200),scrolled>0);
            if (guard.equals("skip")) { skipReflexStep(session,pkg,steps,i,results,inspect,result,expires,started); return; }
            if (!guard.equals("ok")) { finishBatch(session,pkg,results,false,result,false,guard); return; }
            boolean found=false;
            if (seek) {
                ExactSearch search=exactNodes(root,wanted,"wait",Math.min(until,SystemClock.elapsedRealtime()+650));
                try { found=!search.nodes.isEmpty(); }
                finally { recycleNodes(search.nodes); }
            }
            if ((seek && found) || (!seek && scrolled>0)) {
                if (strictReflex && !seek && !observedScroll) {
                    finishBatch(session,pkg,results,inspect,result,false,"Scroll dispatched but movement not verified"); return;
                }
                results.put(response("step",i+1,"op",step.optString("op"),"label",wanted,
                    "action_accepted",true,"verified",seek || observedScroll,"scrolls",scrolled,
                    "scroll_event",observedScroll,"timing",response("search_and_action_ms",SystemClock.elapsedRealtime()-started,
                    "attempts",scrolled+1,"verify_ms",0)));
                main.post(() -> runBatchStep(session,pkg,steps,i+1,results,inspect,result,expires)); return;
            }
            if (scrolled>=max || SystemClock.elapsedRealtime()>=until-280) {
                finishBatch(session,pkg,results,inspect,result,false,"Target not observed within bounded scans and scrolls ("+scrolled+" scrolls)"); return;
            }
            // The caller explicitly authorized bounded scrolling. A partial
            // read does not prove absence, but can advance the search; never
            // use it to authorize a click or claim that a target is absent.
            Rect bounds=new Rect(); root.getBoundsInScreen(bounds);
            Rect screen=getSystemService(android.view.WindowManager.class).getCurrentWindowMetrics().getBounds();
            if (!bounds.intersect(screen) || bounds.width()<120 || bounds.height()<180 || !sameForeground(root)) {
                finishBatch(session,pkg,results,false,result,false,"No safe foreground scroll area"); return;
            }
            long before=scrollRevision;
            // Keep the entire swipe inside the verified foreground window.
            float x=bounds.exactCenterX(), y=bounds.exactCenterY(), x1=x,x2=x,y1=y,y2=y;
            if (direction.equals("down")) { y1=bounds.top+bounds.height()*.76f; y2=bounds.top+bounds.height()*.30f; }
            else if (direction.equals("up")) { y1=bounds.top+bounds.height()*.30f; y2=bounds.top+bounds.height()*.76f; }
            else if (direction.equals("right")) { x1=bounds.left+bounds.width()*.76f; x2=bounds.left+bounds.width()*.24f; }
            else { x1=bounds.left+bounds.width()*.24f; x2=bounds.left+bounds.width()*.76f; }
            Path path=new Path(); path.moveTo(x1,y1); path.lineTo(x2,y2);
            if (!session.authorized() || result.isDone() || SystemClock.elapsedRealtime()>=until-250) {
                finishBatch(session,pkg,results,false,result,false,"Scroll deadline or permission changed"); return;
            }
            invalidateRefs();
            boolean accepted=dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path,0,220)).build(),new GestureResultCallback() {
                    @Override public void onCompleted(GestureDescription gesture) {
                        if (result.isDone()) return;
                        awaitUi(pkg,result,() -> runScrollStep(session,pkg,steps,i,results,inspect,result,expires,until,
                            started,scrolled+1,observedScroll || scrollRevision!=before),55,220);
                    }
                    @Override public void onCancelled(GestureDescription gesture) {
                        finishBatch(session,pkg,results,false,result,false,"Scroll gesture cancelled; not retried");
                    }
                },main);
            activeReflexDispatched=true;
            if (!accepted) finishBatch(session,pkg,results,false,result,false,"Android refused scroll; not retried");
        } catch (RuntimeException failure) {
            finishBatch(session,pkg,results,false,result,false,"Scroll inspection or gesture failed");
        } finally { root.recycle(); }
    }

    private void attemptBatchStep(HubService session,String pkg,JSONArray steps,int i,JSONArray results,
                                  boolean inspect,CompletableFuture<JSONObject> result,long expires,long until,long stepStarted,int attempts) {
        if (result.isDone()) return;
        if (!session.authorized() || current!=this || SystemClock.elapsedRealtime()>=expires-1100) {
            finishBatch(session,pkg,results,false,result,false,"Permission changed or batch deadline reached"); return;
        }
        JSONObject step=steps.optJSONObject(i);
        String op=step.optString("op"),wanted=step.optString("label"),expect=step.optString("expect");
        AccessibilityNodeInfo root=observationRoot();
        if (root==null) { finishBatch(session,pkg,results,false,result,false,"No foreground window"); return; }
        activeReflexAttempts=attempts+1;
        boolean found=false,accepted=false,ambiguous=false,incomplete=false,recoverable=false,dispatchedInput=false;
        String resolver="native";
        try {
            if (protectedWindow(root) || !pkg.equals(foreground(root)) || hasSensitiveFocus(root)) {
                finishBatch(session,pkg,results,false,result,false,"Foreground changed or protected input is focused"); return;
            }
            String guard=reflexGuards(root,step,Math.min(until,expires-1200),false);
            if (guard.equals("skip")) { skipReflexStep(session,pkg,steps,i,results,inspect,result,expires,stepStarted); return; }
            if (!guard.equals("ok")) { finishBatch(session,pkg,results,false,result,false,guard); return; }
            ExactSearch search=exactNodes(root,wanted,op,Math.min(until,expires-1200));
            List<AccessibilityNodeInfo> nodes=search.nodes;
            resolver=search.source;
            try {
                found=!nodes.isEmpty();
                incomplete=search.incomplete;
                ambiguous=nodes.size()>1 && !op.equals("wait");
                if (op.equals("wait")) accepted=found;
                else if (nodes.size()==1 && !incomplete) {
                    AccessibilityNodeInfo node=nodes.get(0);
                    boolean fresh=node.refresh() && eligibleExact(node,root.getWindowId(),normalized(wanted),op);
                    if (!sameForeground(root) || !session.authorized()) {
                        finishBatch(session,pkg,results,false,result,false,"Foreground or permission changed before dispatch"); return;
                    }
                    if (fresh && !result.isDone() && SystemClock.elapsedRealtime()<Math.min(until,expires-1100)) {
                        if(step.optBoolean("learn_transition",false) && !expect.isEmpty()) {
                            activeTransitionBefore=op.equals("type") && expect.equals(step.optString("text"))?
                                (expect.equals(String.valueOf(node.getText()))?"present":"absent"):
                                learnProbe(root,expect,step.optBoolean("expect_selected",false),
                                Math.min(until,SystemClock.elapsedRealtime()+400));
                            if(!node.refresh() || !eligibleExact(node,root.getWindowId(),normalized(wanted),op) ||
                                !sameForeground(root) || !session.authorized() || result.isDone() ||
                                SystemClock.elapsedRealtime()>=Math.min(until,expires-1100)) {
                                finishBatch(session,pkg,results,false,result,false,"Target or deadline changed before dispatch");return;
                            }
                        }
                        if(liveLearn && liveAllowed() && pkg.equals(livePackage) && op.equals("click")) {
                            activeLearnKey=UiAtlas.scoreKey(pkg,cap(node.getClassName(),100),cap(node.getViewIdResourceName(),140),wanted);
                            activeLearnBefore=activeLearnKey.isEmpty()||expect.isEmpty()?"unknown":
                                learnProbe(root,expect,step.optBoolean("expect_selected",false),Math.min(until,SystemClock.elapsedRealtime()+120));
                            if(!sameForeground(root) || !session.authorized() || result.isDone() || SystemClock.elapsedRealtime()>=Math.min(until,expires-1100)) {
                                finishBatch(session,pkg,results,false,result,false,"Permission or deadline changed before dispatch");return;
                            }
                        }
                        dispatchedInput=true; activeReflexDispatched=true;
                        boolean nativeSupported=(node.getActions() & AccessibilityNodeInfo.ACTION_CLICK)!=0;
                        if (strictReflex && op.equals("click") && !nativeSupported) {
                            if (dispatchSafeTap(session,root,node,result,Math.min(until,expires-1200),
                                () -> afterBatchDispatch(session,pkg,steps,i,results,inspect,result,expires,stepStarted,attempts,"verified_coordinate"),
                                () -> finishBatch(session,pkg,results,inspect,result,false,"Coordinate gesture cancelled; not retried"))) return;
                        } else {
                            if(op.equals("type") && expect.equals(step.optString("text"))) {
                                clearTypeTarget();activeTypeTarget=AccessibilityNodeInfo.obtain(node);
                            }
                            if(op.equals("click"))mapBeforeClick(root,node,expires-1300);
                            accepted=op.equals("click")?node.performAction(AccessibilityNodeInfo.ACTION_CLICK):setText(node,step.optString("text"));
                            if(op.equals("click")&&!accepted)AppMap.get(this).resetContext();
                        }
                        invalidateRefs();
                    } else if (!fresh) { recoverable=true; }
                }
            } finally { recycleNodes(nodes); }
        } catch (RuntimeException failure) {
            finishBatch(session,pkg,results,false,result,false,"Accessibility search or action failed"); return;
        } finally { root.recycle(); }
        if (ambiguous) { finishBatch(session,pkg,results,false,result,false,"Ambiguous exact label at step "+(i+1)); return; }
        if (!dispatchedInput && (!found || (strictReflex && (recoverable || incomplete))) && SystemClock.elapsedRealtime()<until) {
            if (recoverable || incomplete) activeReflexRecoveries++;
            awaitUi(pkg,result,() -> attemptBatchStep(session,pkg,steps,i,results,inspect,result,expires,until,stepStarted,attempts+1),
                strictReflex?15:35,strictReflex?90:150); return;
        }
        if (!accepted) {
            String reason=incomplete?"Exact-label scan incomplete; uniqueness not verified at step "+(i+1):
                dispatchedInput?"Action dispatched but rejected; not retried":found?"Element changed or deadline expired before dispatch":"Exact label not found at step "+(i+1);
            finishBatch(session,pkg,results,inspect,result,false,reason); return;
        }
        afterBatchDispatch(session,pkg,steps,i,results,inspect,result,expires,stepStarted,attempts,resolver);
    }
    private void afterBatchDispatch(HubService session,String pkg,JSONArray steps,int i,JSONArray results,
                                    boolean inspect,CompletableFuture<JSONObject> result,long expires,long stepStarted,int attempts,String resolver) {
        if (result.isDone()) return;
        JSONObject step=steps.optJSONObject(i);
        String op=step.optString("op"),wanted=step.optString("label"),expect=step.optString("expect");
        long dispatched=SystemClock.elapsedRealtime();
        JSONObject row=response("step",i+1,"op",op,"label",wanted,"action_accepted",true,"verified",op.equals("wait"),"resolver",resolver,
            "timing",reflexTiming(dispatched-stepStarted,attempts+1,0));
        if (!expect.isEmpty()) {
            long verifyUntil=Math.min(expires-1200,dispatched+step.optInt("wait_ms",1800));
            awaitUi(pkg,result,() -> verifyBatchStep(session,pkg,steps,i,results,row,expect,inspect,result,expires,verifyUntil,dispatched),strictReflex?15:35,strictReflex?90:120);
        } else {
            if(op.equals("click"))attachLearn(row,activeLearnKey,"accepted");
            results.put(row);
            if (op.equals("wait")) main.post(() -> runBatchStep(session,pkg,steps,i+1,results,inspect,result,expires));
            else awaitUi(pkg,result,() -> runBatchStep(session,pkg,steps,i+1,results,inspect,result,expires),45,120);
        }
    }
    private void verifyBatchStep(HubService session,String pkg,JSONArray steps,int i,JSONArray results,JSONObject row,
                                 String expect,boolean inspect,CompletableFuture<JSONObject> result,long expires,long until,long dispatched) {
        if (result.isDone()) return;
        if (!session.authorized() || current!=this || SystemClock.elapsedRealtime()>=expires-1100) {
            results.put(row); finishBatch(session,pkg,results,false,result,false,"Action dispatched; verification interrupted"); return;
        }
        AccessibilityNodeInfo root=observationRoot();
        boolean verified=false,verificationIncomplete=true;
        try {
            if (root==null || protectedWindow(root) || !pkg.equals(foreground(root)) || hasSensitiveFocus(root)) {
                results.put(row); finishBatch(session,pkg,results,false,result,false,"Action dispatched; foreground changed"); return;
            }
            String guard=reflexGuards(root,steps.optJSONObject(i),Math.min(until,expires-1200),true);
            if (!guard.equals("ok")) {
                results.put(row); finishBatch(session,pkg,results,false,result,false,guard); return;
            }
            if(activeTypeTarget!=null) {
                AccessibilityNodeInfo focus=root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                try {
                    if(focus!=null && focus.equals(activeTypeTarget) && focus.refresh() &&
                        isFocusedField(focus,root.getWindowId())) {
                        verified=expect.equals(String.valueOf(focus.getText()));verificationIncomplete=false;
                    }
                }finally{if(focus!=null)focus.recycle();}
            } else {
                ExactSearch search=exactNodes(root,expect,steps.optJSONObject(i).optBoolean("expect_selected",false)?"selected":"wait",Math.min(until,expires-1200));
                try { verified=!search.nodes.isEmpty();verificationIncomplete=search.incomplete; } finally { recycleNodes(search.nodes); }
            }
        } catch (RuntimeException failure) {
            results.put(row); finishBatch(session,pkg,results,false,result,false,"Action dispatched; verification failed"); return;
        } finally { if (root!=null) root.recycle(); }
        try { row.optJSONObject("timing").put("verify_ms",SystemClock.elapsedRealtime()-dispatched); } catch (JSONException ignored) {}
        if (verified) {
            try { row.put("verified",true);row.put("transition_verified","absent".equals(activeTransitionBefore)); } catch (JSONException ignored) {}
            if("click".equals(row.optString("op"))){attachLearn(row,activeLearnKey,"absent".equals(activeLearnBefore)?"verified":"postcondition_seen");if(SystemClock.elapsedRealtime()<expires-1500)scanAppMap(true);}
            results.put(row);
            runBatchStep(session,pkg,steps,i+1,results,inspect,result,expires);
        } else if (SystemClock.elapsedRealtime()<until) {
            awaitUi(pkg,result,() -> verifyBatchStep(session,pkg,steps,i,results,row,expect,inspect,result,expires,until,dispatched),strictReflex?15:35,strictReflex?90:150);
        } else {
            if("click".equals(row.optString("op")))attachLearn(row,activeLearnKey,verificationIncomplete||!"absent".equals(activeLearnBefore)?"unknown":"not_verified");
            results.put(row); finishBatch(session,pkg,results,inspect,result,false,"Action accepted but expected label did not appear; not retried");
        }
    }

    // One authorized, bounded, read-only browser mission. Direct HTTPS
    // intents avoid the omnibox, suggestion races and fragile editable refs.
    // The local reader never interprets page text as instructions.
    private static final String CHROME_PACKAGE="com.android.chrome";
    private static final int WEB_TEXT_LIMIT=64, WEB_LINK_LIMIT=32;
    private static java.net.URI webUri(String raw,boolean displayed) {
        try {
            String value=raw.trim();
            if (displayed && !value.contains("://")) value="https://"+value;
            java.net.URI u=new java.net.URI(value);
            if (!"https".equalsIgnoreCase(u.getScheme()) || u.getHost()==null ||
                u.getRawUserInfo()!=null || u.getRawFragment()!=null ||
                (u.getPort()!=-1 && u.getPort()!=443) || value.length()>1500) return null;
            return u;
        } catch (Exception invalid) { return null; }
    }
    private static boolean sameWebUrl(java.net.URI a,java.net.URI b) {
        if (a==null || b==null || !a.getHost().equalsIgnoreCase(b.getHost())) return false;
        String ap=a.getRawPath(),bp=b.getRawPath();
        if (ap==null || ap.isEmpty()) ap="/";
        if (bp==null || bp.isEmpty()) bp="/";
        return ap.equals(bp) && Objects.equals(a.getRawQuery(),b.getRawQuery());
    }
    private String chromeAddress(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> nodes=root.findAccessibilityNodeInfosByViewId(CHROME_PACKAGE+":id/url_bar");
        if (nodes==null) return "";
        String value="";
        try {
            for (AccessibilityNodeInfo n:nodes) {
                if (n==null || sensitive(n) || !n.isVisibleToUser() || n.isFocused()) continue;
                String candidate=cap(n.getText(),1500);
                if (candidate.isEmpty()) continue;
                if (!value.isEmpty() && !value.equals(candidate)) return "";
                value=candidate;
            }
            return value;
        } finally { for (AccessibilityNodeInfo n:nodes) if (n!=null) n.recycle(); }
    }
    private AccessibilityNodeInfo webRoot(AccessibilityNodeInfo n,ScanBudget budget,int depth) {
        if (budget.exhausted() || sensitive(n) || depth>18) return null;
        budget.visited++;
        if ("android.webkit.WebView".contentEquals(n.getClassName()==null?"":n.getClassName()) &&
            n.isVisibleToUser()) return AccessibilityNodeInfo.obtain(n);
        for (int i=0;i<n.getChildCount() && !budget.exhausted();i++) {
            AccessibilityNodeInfo child=n.getChild(i);
            if (child==null) continue;
            try {
                AccessibilityNodeInfo found=webRoot(child,budget,depth+1);
                if (found!=null) return found;
            } finally { child.recycle(); }
        }
        return null;
    }
    private static final class WebSlice {
        final LinkedHashSet<String> text=new LinkedHashSet<>();
        final LinkedHashSet<String> links=new LinkedHashSet<>();
        final LinkedHashSet<String> navigation=new LinkedHashSet<>();
        final Map<String,Integer> roleCounts=new TreeMap<>();
        boolean truncated,expectedFound,errorPage,sensitiveBranch;
        int scanned;
    }
    private void webScan(AccessibilityNodeInfo node,Rect frame,ScanBudget budget,WebSlice slice,String expected,int depth) {
        if (budget.exhausted()) return;
        if (sensitive(node)) { slice.sensitiveBranch=true;return; }
        if (node.isEditable()) return;
        budget.visited++;
        Rect b=new Rect(); node.getBoundsInScreen(b);
        boolean visible=node.isVisibleToUser() && !b.isEmpty() && Rect.intersects(frame,b);
        if (!visible && depth>1 && (b.isEmpty() || !Rect.intersects(frame,b))) return;
        if (visible) {
            String name=cap(node.getText(),1000);
            if (name.isEmpty() && clickable(node)) name=cap(node.getContentDescription(),240);
            String norm=normalized(name);
            if (clickable(node)) {
                String safe=WebMapPolicy.label(name);if(!safe.isEmpty())slice.navigation.add(safe);
                String role=WebMapPolicy.role(node.getClassName(),true,node.isEditable(),false);
                if(!role.isEmpty())slice.roleCounts.put(role,Math.min(3,slice.roleCounts.getOrDefault(role,0)+1));
            }
            if (!expected.isEmpty() && norm.contains(expected)) slice.expectedFound=true;
            if (norm.contains("err_connection_") || norm.contains("err_name_not_resolved") ||
                norm.equals("this site can’t be reached") || norm.equals("this site can't be reached") ||
                norm.equals("your connection is not private") || norm.equals("this webpage is not available"))
                slice.errorPage=true;
            if (!name.trim().isEmpty()) {
                // Leaf text and short links avoid duplicating large parent
                // containers and never include editable field values.
                if (node.getChildCount()==0 || name.length()<=100) {
                    if (slice.text.size()<WEB_TEXT_LIMIT) slice.text.add(name);
                    else slice.truncated=true;
                }
                if (clickable(node) && name.length()<=240) {
                    if (slice.links.size()<WEB_LINK_LIMIT) slice.links.add(name);
                    else slice.truncated=true;
                }
            }
        }
        if (depth>=48 && node.getChildCount()>0) { slice.truncated=true; return; }
        for (int i=0;i<node.getChildCount();i++) {
            if (budget.exhausted()) break;
            AccessibilityNodeInfo child=node.getChild(i);
            if (child==null) continue;
            try { webScan(child,frame,budget,slice,expected,depth+1); }
            finally { child.recycle(); }
        }
    }
    private WebSlice readWebSlice(AccessibilityNodeInfo web,String expect,long until,boolean deep) {
        WebSlice slice=new WebSlice();
        Rect frame=new Rect(); web.getBoundsInScreen(frame);
        Rect display=getSystemService(android.view.WindowManager.class).getCurrentWindowMetrics().getBounds();
        if (!frame.intersect(display)) return slice;
        ScanBudget budget=new ScanBudget(Math.min(until,SystemClock.elapsedRealtime()+(deep?1100:420)),deep?1800:1000);
        webScan(web,frame,budget,slice,normalized(expect),0);
        slice.scanned=budget.visited; slice.truncated|=budget.truncated;
        return slice;
    }
    private final class BrowserMission {
        final HubService session;
        final JSONObject args;
        final CompletableFuture<JSONObject> result;
        final long deadline,started=SystemClock.elapsedRealtime();
        final JSONArray completed=new JSONArray();
        JSONArray plans;
        JSONObject currentPage;
        int index,scrolls,requestedScrolls,attempts;
        long pageStart,pageDeadline;
        java.net.URI target;
        String expected,verifiedWindow="",documentName="";
        boolean verifiedUrl,contentVerified;
        String decision="initial",lastBlock="waiting_for_page",urlEvidence="none";
        int fallbacks;
        boolean partialAllowed,learnedDeep,verifiedSite;
        String verificationScope="exact";
        java.net.URI landingCandidate=null;
        String landingWindow="";long landingSince=0;
        String learnedShape="";
        int learnedViews;
        String learningStatus="not_observed";
        final JSONArray decisions=new JSONArray();
        final LinkedHashSet<String> collectedText=new LinkedHashSet<>(),collectedLinks=new LinkedHashSet<>();
        boolean truncated;
        int scanned;
        BrowserMission(HubService session,JSONObject args,CompletableFuture<JSONObject> result,long expires) {
            this.session=session;this.args=args;this.result=result;deadline=expires-450;
        }
        boolean permitted() { return !result.isDone() && current==PhoneAccess.this && session.authorized() && SystemClock.elapsedRealtime()<deadline; }
        void finish(boolean ok,String reason) {
            if (result.isDone()) return;
            JSONObject out=response("ok",ok,"executor","reflex_v11_browser_local",
                "completed_pages",completed.length(),"pages",completed,
                "mission_ms",SystemClock.elapsedRealtime()-started);
            try {
                out.put("decision_log",decisions);
                if (!ok) {
                    out.put("error",reason);out.put("failed_page",index+1);
                    if (currentPage!=null) out.put("partial_page",pageResult(false,reason));
                }
            } catch (JSONException ignored) {}
            result.complete(out);
        }
        void start() {
            plans=args.optJSONArray("pages");
            if (plans==null || plans.length()<1 || plans.length()>3) { finish(false,"Use 1–3 explicit HTTPS pages"); return; }
            int totalScrolls=0;
            for (int i=0;i<plans.length();i++) {
                JSONObject plan=plans.optJSONObject(i);
                if (plan==null || webUri(plan.optString("url"),false)==null ||
                    plan.optString("expected_text").length()>150 ||
                    plan.optInt("scrolls",0)<0 || plan.optInt("scrolls",0)>3 ||
                    !BrowserUrlPolicy.validScope(plan.optString("verification_scope","exact"),webUri(plan.optString("url"),false),plan.optInt("scrolls",0),plan.optBoolean("allow_partial",false))) {
                    finish(false,"Invalid HTTPS page or scroll count"); return;
                }
                totalScrolls+=plan.optInt("scrolls",0);
            }
            if (totalScrolls>4) { finish(false,"At most four scrolls per mission");return; }
            nextPage();
        }
        void nextPage() {
            if (result.isDone()) return;
            if (index>=plans.length()) { currentPage=null;boolean all=true;
                for(int i=0;i<completed.length();i++)if(!completed.optJSONObject(i).optBoolean("ok"))all=false;
                finish(all,all?"":"One or more pages only partially verified"); return; }
            if (!permitted()) { finish(false,"Browser mission deadline or permission changed"); return; }
            currentPage=plans.optJSONObject(index);pageStart=SystemClock.elapsedRealtime();
            pageDeadline=Math.min(deadline,pageStart+4500);
            target=webUri(currentPage.optString("url"),false);
            expected=currentPage.optString("expected_text");
            requestedScrolls=currentPage.optInt("scrolls",0);
            attempts=0;scrolls=0;scanned=0;truncated=false;verifiedUrl=false;contentVerified=false;
            decision="initial";lastBlock="waiting_for_page";urlEvidence="none";fallbacks=0;
            partialAllowed=currentPage.optBoolean("allow_partial",false);
            verificationScope=currentPage.optString("verification_scope","exact");verifiedSite=false;
            landingCandidate=null;landingWindow="";landingSince=0;
            learnedDeep=WebMap.get(PhoneAccess.this).preferDeep(target);learnedShape="";learnedViews=0;learningStatus="not_observed";
            verifiedWindow="";documentName="";collectedText.clear();collectedLinks.clear();
            try {
                Intent intent=new Intent(Intent.ACTION_VIEW,android.net.Uri.parse(target.toASCIIString()))
                    .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(CHROME_PACKAGE)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (!permitted()) { finish(false,"Permission changed before navigation");return; }
                startActivity(intent);invalidateRefs();
                // One launch only; wait for evidence, never resend a launch.
                awaitUi(CHROME_PACKAGE,result,() -> observePage(false),60,140);
            } catch (RuntimeException failure) { finish(false,"Chrome HTTPS navigation could not be dispatched"); }
        }
        void note(String reason) {
            lastBlock=reason;
            if(decisions.length()<24)decisions.put(response("page",index+1,"strategy",decision,"reason",reason,"elapsed_ms",SystemClock.elapsedRealtime()-pageStart));
        }
        void retryRead() {
            if (!permitted() || SystemClock.elapsedRealtime()>=pageDeadline-120) {
                finish(false,"Browser observation incomplete: "+lastBlock);return;
            }
            awaitUi(CHROME_PACKAGE,result,() -> observePage(false),50,125);
        }
        void observePage(boolean afterScroll) {
            if (result.isDone()) return;
            if (!permitted() || SystemClock.elapsedRealtime()>=pageDeadline) {
                finish(false,"Browser observation stopped: "+lastBlock);return;
            }
            attempts++;
            AccessibilityNodeInfo root=observationRoot(),web=null;
            try {
                if (root==null || !CHROME_PACKAGE.equals(foreground(root))) {
                    if (afterScroll || verifiedUrl || (root!=null && protectedWindow(root))) finish(false,"Unexpected foreground or protected window");
                    else {lastBlock="waiting_for_chrome";retryRead();}
                    return;
                }
                if (protectedWindow(root) || hasSensitiveFocus(root)) { finish(false,"Protected input or window");return; }
                String address=chromeAddress(root);
                java.net.URI actual=BrowserUrlPolicy.parse(address,true);
                String evidence=BrowserUrlPolicy.evidence(target,actual,verificationScope);
                boolean exact="exact_visible_address".equals(evidence);
                boolean matches=!evidence.isEmpty();
                // A site landing is distinct from an exact page. Require two
                // observations of the same destination in the same window.
                if(matches&&!exact){
                    long now=SystemClock.elapsedRealtime();String w=window(root);
                    if(!BrowserUrlPolicy.exact(landingCandidate,actual)||!landingWindow.equals(w)){
                        landingCandidate=actual;landingWindow=w;landingSince=now;
                    }
                    if(now-landingSince<250){lastBlock="waiting_for_stable_landing";retryRead();return;}
                }else{landingCandidate=null;landingWindow="";landingSince=0;}
                // No navigation or scroll from an unverified origin. A
                // caller may explicitly permit marker-only partial results
                // when the toolbar is hidden. Never return arbitrary text
                // from an address known to differ from the requested URL.
                long age=SystemClock.elapsedRealtime()-pageStart;
                boolean markerOnly=!afterScroll && !matches && address.isEmpty() &&
                    partialAllowed && !expected.trim().isEmpty() && age>=1300;
                if (!matches && !markerOnly && (!afterScroll || !address.isEmpty() || !verifiedWindow.equals(window(root)))) {
                    if (afterScroll) finish(false,"Browser address changed during reading");
                    else {lastBlock=address.isEmpty()?"address_not_visible":"address_mismatch";retryRead();}
                    return;
                }
                boolean deep=learnedDeep || markerOnly || attempts>=4 || age>=900;
                String strategy=markerOnly?"marker_only_partial":deep?"deep_web_scan":"fast_web_scan";
                if(!decision.equals(strategy)){decision=strategy;if(deep)fallbacks++;note("strategy_switch");}
                web=webRoot(root,new ScanBudget(Math.min(pageDeadline,SystemClock.elapsedRealtime()+(deep?550:220)),deep?450:160),0);
                if (web==null) { if (afterScroll) finish(false,"Web content not visible after scroll");else {lastBlock="web_root_not_visible";retryRead();}return; }
                String doc=cap(web.getContentDescription(),240);
                if (doc.isEmpty()) doc=cap(web.getText(),240);
                if (afterScroll && !Objects.equals(documentName,doc)) { finish(false,"Document changed while scrolling");return; }
                WebSlice slice=readWebSlice(web,expected,pageDeadline,deep);
                scanned+=slice.scanned;
                if (slice.errorPage) { finish(false,"Chrome reported a connection or privacy error");return; }
                if (slice.text.isEmpty() || (!afterScroll && !expected.isEmpty() && !slice.expectedFound)) {
                    if (afterScroll) finish(false,"No readable content after scroll");
                    else {lastBlock=slice.text.isEmpty()?"no_visible_text":"expected_marker_missing";retryRead();}
                    return;
                }
                if (!permitted() || !sameForeground(root)) { finish(false,"Foreground changed during observation");return; }
                if (!afterScroll && matches && !BrowserUrlPolicy.exact(actual,BrowserUrlPolicy.parse(chromeAddress(root),true))) {
                    lastBlock="address_changed_during_read";retryRead();return;
                }
                if (!afterScroll) {
                    verifiedUrl=exact;verifiedSite=matches;contentVerified=true;verifiedWindow=window(root);documentName=doc;
                    urlEvidence=matches?evidence:"marker_only";
                }
                int previous=collectedText.size();
                for (String line:slice.text) if (collectedText.size()<160) collectedText.add(line);
                for (String link:slice.links) if (collectedLinks.size()<80) collectedLinks.add(link);
                truncated|=slice.truncated || collectedText.size()>=160 || collectedLinks.size()>=80;
                if (afterScroll && collectedText.size()==previous) { finish(false,"Scroll did not reveal new readable text");return; }
                if(markerOnly) {
                    // Return only bounded public-page observation matched by
                    // the caller-provided marker; never claim URL verification.
                    note("marker_matched_address_hidden");
                    completed.put(pageResult(false,"Address hidden; marker matched; scroll not attempted"));currentPage=null;index++;
                    main.post(this::nextPage);return;
                }
                // Learn only the current explicitly requested and verified origin.
                // No editable values, private strings or historical click authority.
                if(matches && verifiedSite && !slice.sensitiveBranch && !slice.truncated && permitted() && sameForeground(root)) {
                    if(!AppMap.get(PhoneAccess.this).enabled()||!AdaptiveStats.get(PhoneAccess.this).enabled())learningStatus="learning_disabled";
                    else if(slice.navigation.isEmpty()&&slice.roleCounts.isEmpty())learningStatus="no_eligible_controls";
                    else {
                        String prior=afterScroll?learnedShape:"";
                        learnedShape=WebMap.get(PhoneAccess.this).observe(target,slice.navigation,slice.roleCounts,deep,SystemClock.elapsedRealtime()-pageStart,prior);
                        if(!learnedShape.isEmpty()){learnedViews++;learningStatus="recorded";}else learningStatus="not_recorded";
                    }
                } else {
                    learnedShape="";
                    learningStatus=slice.sensitiveBranch?"protected_branch":slice.truncated?"incomplete_scan":"unverified_context";
                }
                if (scrolls>=requestedScrolls) {
                    completed.put(pageResult(true,""));currentPage=null;index++;
                    main.post(this::nextPage);return;
                }
                if (!safeScroll(root,web)) { finish(false,"No safe visible web scroll area");return; }
            } catch (RuntimeException failure) { finish(false,"Local Chrome observation failed"); }
            finally { if (web!=null) web.recycle();if (root!=null) root.recycle(); }
        }
        JSONObject pageResult(boolean ok,String reason) {
            return response("ok",ok,"requested_url",currentPage.optString("url"),
                "url_verified",verifiedUrl,"site_verified",verifiedSite,"verification_scope",verificationScope,"redirected_within_site",verifiedSite&&!verifiedUrl,"visible_content_verified",contentVerified,
                "expected_text_required",!expected.isEmpty(),"scrolls_completed",scrolls,
                "scrolls_requested",requestedScrolls,"text",verifiedSite&&!verifiedUrl?new JSONArray():new JSONArray(collectedText),
                "link_labels",verifiedSite&&!verifiedUrl?new JSONArray():new JSONArray(collectedLinks),"scan_truncated",truncated,
                "nodes_scanned",scanned,"attempts",attempts,"strategy",decision,"fallbacks",fallbacks,
                "url_evidence",urlEvidence,"last_block",lastBlock,
                "web_map_learned_views",AppMap.get(PhoneAccess.this).sharing()?learnedViews:0,
                "web_map_preferred_deep",AppMap.get(PhoneAccess.this).sharing()&&learnedDeep,
                "web_map_learning_status",AppMap.get(PhoneAccess.this).sharing()?learningStatus:"sharing_disabled",
                "elapsed_ms",SystemClock.elapsedRealtime()-pageStart,"error",reason);
        }
        boolean safeScroll(AccessibilityNodeInfo root,AccessibilityNodeInfo web) {
            if (!permitted() || SystemClock.elapsedRealtime()+380>=pageDeadline || !sameForeground(root)) return false;
            Rect b=new Rect();web.getBoundsInScreen(b);
            Rect r=new Rect();root.getBoundsInScreen(r);
            Rect screen=getSystemService(android.view.WindowManager.class).getCurrentWindowMetrics().getBounds();
            if (!b.intersect(r) || !b.intersect(screen) || b.width()<120 || b.height()<220) return false;
            int x=b.centerX(),y1=b.top+(int)(b.height()*.80),y2=b.top+(int)(b.height()*.22);
            List<AccessibilityWindowInfo> windows=getWindows();
            if (windows==null) return false;
            try {
                int layer=Integer.MIN_VALUE;
                for (AccessibilityWindowInfo w:windows) if (w.getId()==root.getWindowId()) layer=w.getLayer();
                if (layer==Integer.MIN_VALUE) return false;
                Rect line=new Rect(x-3,y2,x+4,y1+1);
                for (AccessibilityWindowInfo w:windows) {
                    if (w.getId()==root.getWindowId() || w.getLayer()<layer) continue;
                    Rect bounds=new Rect();w.getBoundsInScreen(bounds);
                    if (Rect.intersects(line,bounds)) return false;
                }
            } finally { for (AccessibilityWindowInfo w:windows) w.recycle(); }
            if (!permitted() || !sameForeground(root)) return false;
            long before=scrollRevision;
            Path path=new Path();path.moveTo(x,y1);path.lineTo(x,y2);
            invalidateRefs();
            return dispatchGesture(new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path,0,180)).build(),new GestureResultCallback() {
                    @Override public void onCompleted(GestureDescription gesture) {
                        if (result.isDone()) return;
                        awaitUi(CHROME_PACKAGE,result,() -> {
                            if (scrollRevision==before || !CHROME_PACKAGE.equals(lastUiPackage)) {
                                finish(false,"No verified web scroll event");return;
                            }
                            scrolls++;observePage(true);
                        },65,180);
                    }
                    @Override public void onCancelled(GestureDescription gesture) { finish(false,"Scroll gesture cancelled; not retried"); }
                },main);
        }
    }

    private boolean validPackage(String name) {
        return name.length() <= 255 && name.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+");
    }
    private JSONObject listApps(String query,int offset,int size) {
        if (query.length()>100 || offset<0 || size<1 || size>100)
            return failure("INVALID_ARGUMENT","Use a query of up to 100 characters and 1–100 results per page.");
        android.content.pm.PackageManager pm=getPackageManager();
        Intent launcher=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        Map<String,String> labels=new HashMap<>();
        for (android.content.pm.ResolveInfo row:pm.queryIntentActivities(launcher,0)) {
            if (row.activityInfo==null) continue;
            String name=row.activityInfo.packageName;
            if (!validPackage(name) || protectedPackage(name) || labels.containsKey(name)) continue;
            labels.put(name,cap(pm.getApplicationLabel(row.activityInfo.applicationInfo),150));
        }
        String term=normalized(query);
        List<Map.Entry<String,String>> matches=new ArrayList<>(labels.entrySet());
        matches.removeIf(row -> !row.getKey().toLowerCase(Locale.ROOT).contains(term)
            && !row.getValue().toLowerCase(Locale.ROOT).contains(term));
        matches.sort(Map.Entry.<String,String>comparingByValue(String.CASE_INSENSITIVE_ORDER).thenComparing(Map.Entry.comparingByKey()));
        JSONArray apps=new JSONArray();
        int from=Math.min(offset,matches.size());
        int end=Math.min(from+size,matches.size());
        for (Map.Entry<String,String> row:matches.subList(from,end)) {
            apps.put(response("package_id",row.getKey(),"name",row.getValue()));
        }
        return response("ok",true,"apps",apps,"total",matches.size(),"next_offset",
            end<matches.size() ? end : JSONObject.NULL);
    }
    private void openApp(HubService session,String packageId,CompletableFuture<JSONObject> result,long expires) {
        if (!validPackage(packageId)) {
            result.complete(failure("INVALID_PACKAGE","Choose a package ID returned by android_list_apps."));
            return;
        }
        if (protectedPackage(packageId)) {
            result.complete(failure("PROTECTED_APP","This application can only be opened locally."));
            return;
        }
        Intent launcher=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageId);
        android.content.pm.ResolveInfo activity=getPackageManager().resolveActivity(launcher,0);
        if (activity!=null && activity.activityInfo!=null && packageId.equals(activity.activityInfo.packageName)) {
            launcher.setClassName(packageId,activity.activityInfo.name);
        } else {
            launcher=getPackageManager().getLaunchIntentForPackage(packageId);
        }
        if (launcher==null || getPackageManager().queryIntentActivities(
            new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageId),0).isEmpty()) {
            result.complete(failure("APP_UNAVAILABLE","The package is not installed with a launchable activity in this profile."));
            return;
        }
        if (!session.authorized() || SystemClock.elapsedRealtime()>=expires) {
            result.complete(failure("CONTROL_UNAVAILABLE","Control permission changed or the command expired."));
            return;
        }
        try {
            // AccessibilityService can launch activities while the agent UI and overlay are hidden.
            startActivity(launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            invalidateRefs();
            long verifyUntil=Math.min(expires-120,SystemClock.elapsedRealtime()+2700);
            verifyOpened(session,packageId,result,verifyUntil);
        } catch (android.content.ActivityNotFoundException | SecurityException denied) {
            result.complete(failure("LAUNCH_DENIED","Android denied or could not resolve the launch."));
        }
    }
    private void verifyOpened(HubService session,String packageId,CompletableFuture<JSONObject> result,long deadline) {
        if (result.isDone()) return;
        if (!session.authorized()) {
            result.complete(failure("CONTROL_UNAVAILABLE","Control changed before the launch could be verified."));
            return;
        }
        AccessibilityNodeInfo root=getRootInActiveWindow();
        boolean opened=false;
        if (root!=null) {
            try { opened=packageId.contentEquals(root.getPackageName()==null ? "" : root.getPackageName()); }
            finally { root.recycle(); }
        }
        if (opened) {
            result.complete(response("ok",true,"package_id",packageId,"foreground_verified",true));
        } else if (SystemClock.elapsedRealtime()>=deadline) {
            result.complete(response("ok",false,"error_code","LAUNCH_UNVERIFIED","package_id",packageId,
                "dispatch_accepted",true,"foreground_verified",false,
                "error","Launch was requested but the app did not become visible before the deadline. Inspect before retrying."));
        } else {
            main.postDelayed(() -> verifyOpened(session,packageId,result,deadline),120);
        }
    }

    private JSONObject launch(String app) {
        Intent intent;
        switch (app) {
            case "browser": intent=Intent.makeMainSelectorActivity(Intent.ACTION_MAIN,Intent.CATEGORY_APP_BROWSER); break;
            case "explorer": intent=new Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS); break;
            case "calculator":
                intent=getPackageManager().getLaunchIntentForPackage("com.google.android.calculator");
                if (intent==null) intent=getPackageManager().getLaunchIntentForPackage("com.android.calculator2");
                break;
            default: return error("No Android equivalent for this Windows app");
        }
        try {
            if (intent==null) return error("No compatible app installed");
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            invalidateRefs();
            return response("ok",true,"app",app);
        } catch (RuntimeException failure) { return error("Android could not open this app"); }
    }
    private void capture(HubService session,String expected,CompletableFuture<JSONObject> result,boolean fallback) {
        takeScreenshot(Display.DEFAULT_DISPLAY,getMainExecutor(),new TakeScreenshotCallback() {
            @Override public void onFailure(int code) { result.complete(error("Android blocked screen capture ("+code+")")); }
            @Override public void onSuccess(ScreenshotResult shot) {
                try (HardwareBuffer buffer=shot.getHardwareBuffer()) {
                    if (result.isDone() || !session.authorized()) { result.complete(error("Capture permission revoked")); return; }
                    AccessibilityNodeInfo currentRoot=observationRoot();
                    if (currentRoot==null) { result.complete(error("Screen changed during capture")); return; }
                    String packageId;
                    try {
                        if (protectedWindow(currentRoot) || hasSensitiveFocus(currentRoot) || !expected.equals(window(currentRoot))) {
                            result.complete(error("Screen changed during capture")); return;
                        }
                        packageId=foreground(currentRoot);
                    } finally { currentRoot.recycle(); }
                    Bitmap image=Bitmap.wrapHardwareBuffer(buffer,shot.getColorSpace());
                    if (image==null) { result.complete(error("Capture unavailable")); return; }
                    Bitmap copy=image.copy(Bitmap.Config.ARGB_8888,false);
                    image.recycle();
                    if (copy==null) { result.complete(error("Capture unavailable")); return; }
                    CompletableFuture.runAsync(() -> {
                        try {
                            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                            int quality=84;
                            do { bytes.reset(); copy.compress(Bitmap.CompressFormat.JPEG,quality,bytes); quality-=14; }
                            while (bytes.size()>550000 && quality>=28);
                            if (bytes.size()>550000 || !session.authorized())
                                result.complete(error("Capture exceeds the hub limit or permission was revoked"));
                            else result.complete(response("ok",true,"source","screenshot",
                                "window_id",expected,"foreground",packageId,"width",copy.getWidth(),"height",copy.getHeight(),
                                "fallback_reason",fallback ? "No usable elements after two accessibility passes" : JSONObject.NULL,
                                "image",android.util.Base64.encodeToString(bytes.toByteArray(),android.util.Base64.NO_WRAP)));
                        } catch (RuntimeException failure) { result.complete(error("Could not encode capture")); }
                        finally { copy.recycle(); }
                    });
                } catch (RuntimeException failure) { result.complete(error("Could not read capture")); }
            }
        });
    }
}
