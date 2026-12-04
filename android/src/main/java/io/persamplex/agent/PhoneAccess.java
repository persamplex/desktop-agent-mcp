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
        final String window, signature;
        final List<Integer> path;
        Target(String window,String signature,List<Integer> path) {
            this.window=window; this.signature=signature; this.path=new ArrayList<>(path);
        }
    }
    @Override protected void onServiceConnected() { current=this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() {}
    @Override public boolean onUnbind(Intent intent) {
        clearService();
        return super.onUnbind(intent);
    }
    @Override public void onDestroy() { clearService(); super.onDestroy(); }
    private void clearService() {
        if (current==this) {
            current=null;
            HubService hub=HubService.current;
            if (hub!=null) hub.setControl(false);
        }
    }
    static JSONObject response(Object... fields) { return HubService.object(fields); }
    static JSONObject error(String message) { return response("ok",false,"error",message); }
    JSONObject perform(HubService session,String operation,JSONObject args,long budget) throws InterruptedException {
        CompletableFuture<JSONObject> result = new CompletableFuture<>();
        long expires=SystemClock.elapsedRealtime()+budget;
        main.post(() -> {
            if (current!=this || !session.authorized() || SystemClock.elapsedRealtime()>=expires || result.isDone()) {
                result.complete(error("Permission revoked or action expired"));
                return;
            }
            try { execute(session,operation,args,result,expires); }
            catch (Exception failure) { result.complete(error("Android could not complete this action")); }
        });
        try { return result.get(budget,TimeUnit.MILLISECONDS); }
        catch (TimeoutException failure) {
            result.complete(error("Action deadline reached"));
            return error("Action deadline reached");
        } catch (ExecutionException failure) { return error("Android could not complete this action"); }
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
        return node.getClassName()+"|"+node.getViewIdResourceName()+"|"+cap(node.getText(),200)+"|"+cap(node.getContentDescription(),200);
    }
    private JSONObject tree(AccessibilityNodeInfo node,String window,List<Integer> path,int[] count,int depth) {
        count[0]++;
        if (sensitive(node)) return response("role","protected","name","Protected field");
        Rect bounds=new Rect(); node.getBoundsInScreen(bounds);
        JSONArray states=new JSONArray();
        if (node.isFocused()) states.put("focused");
        if (node.isSelected()) states.put("selected");
        if (node.isEditable()) states.put("editable");
        if (!node.isEnabled()) states.put("disabled");
        String name=cap(node.getText(),240);
        if (name.isEmpty()) name=cap(node.getContentDescription(),240);
        JSONObject data=response("role",cap(node.getClassName(),120),"name",name,"states",states,"visible",node.isVisibleToUser(),
            "bounds",response("x",bounds.left,"y",bounds.top,"width",bounds.width(),"height",bounds.height()));
        try {
            if (node.isVisibleToUser() && node.isEnabled() && (node.isClickable() || node.isEditable() || node.isFocusable() || (node.getActions() & AccessibilityNodeInfo.ACTION_SELECT)!=0)) {
                String ref="a"+UUID.randomUUID().toString().replace("-","");
                refs.put(ref,new Target(window,signature(node),path));
                data.put("ref_id",ref);
            }
            JSONArray children=new JSONArray();
            for (int i=0;depth<20 && i<node.getChildCount() && count[0]<230;i++) {
                AccessibilityNodeInfo child=node.getChild(i);
                if (child==null) continue;
                path.add(i);
                try { children.put(tree(child,window,path,count,depth+1)); }
                finally { path.remove(path.size()-1); child.recycle(); }
            }
            if (children.length()>0) data.put("children",children);
        } catch (JSONException failure) { throw new IllegalStateException(failure); }
        return data;
    }
    private JSONObject snapshot(HubService session,AccessibilityNodeInfo root) {
        refs.clear();
        snapshotSession=session;
        int[] count={0};
        JSONObject rootData=tree(root,window(root),new ArrayList<>(),count,0);
        return response("ok",true,"data",response("window_id",window(root),"app",foreground(root),
            "tree",rootData,"truncated",count[0]>=230));
    }
    private JSONObject findElements(HubService session,AccessibilityNodeInfo root,String query,int limit) {
        String term=query.trim().toLowerCase(Locale.ROOT);
        if (term.isEmpty() || term.length()>100 || limit<1 || limit>30)
            return failure("INVALID_ARGUMENT","Use a label containing 1–100 characters and a limit of 1–30.");
        JSONObject full=snapshot(session,root).optJSONObject("data");
        JSONArray elements=new JSONArray();
        collectMatches(full.optJSONObject("tree"),term,limit,elements);
        return response("ok",true,"window_id",window(root),"foreground",foreground(root),
            "elements",elements,"scan_truncated",full.optBoolean("truncated"),"limit_reached",elements.length()==limit);
    }
    private void collectMatches(JSONObject node,String term,int limit,JSONArray out) {
        if (node==null || out.length()>=limit) return;
        String name=node.optString("name");
        if (node.optBoolean("visible") && !node.optString("role").equals("protected")
            && name.toLowerCase(Locale.ROOT).contains(term)) {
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
        String query=args.optString("query").trim().toLowerCase(Locale.ROOT);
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
            JSONObject data=snapshot(session,root).optJSONObject("data");
            JSONObject first=data.optJSONObject("tree");
            if (query.isEmpty() && hasObservableChild(first)) {
                result.complete(response("ok",true,"source","accessibility","data",data));
                return;
            }
            if (!query.isEmpty()) {
                JSONArray matches=new JSONArray();
                collectMatches(first,query,limit,matches);
                if (matches.length()>0) {
                    result.complete(response("ok",true,"source","accessibility","window_id",expected,
                        "foreground",foreground(root),"elements",matches));
                    return;
                }
            }
        } finally { root.recycle(); }
        main.postDelayed(() -> retryObservation(session,args,query,limit,expected,result,expires),150);
    }

    private boolean hasObservableChild(JSONObject tree) {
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
                refs.clear();
                snapshotSession=session;
                JSONArray matches=new JSONArray();
                long searchUntil=Math.min(expires-1200,SystemClock.elapsedRealtime()+650);
                deepScan(root,actual,query,limit,matches,new ArrayList<>(),new int[]{0},searchUntil);
                if (matches.length()>0) {
                    result.complete(response("ok",true,"source","deep_accessibility","window_id",actual,
                        "foreground",foreground(root),"elements",matches));
                    return;
                }
                if (!args.optBoolean("screenshot_fallback",true)) {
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

    // Search from the end of the freshly acquired tree and also match resource IDs.
    // The usual tree walk starts at the beginning and may hit its node budget first.
    private void deepScan(AccessibilityNodeInfo node,String windowId,String query,int limit,JSONArray out,
                          List<Integer> path,int[] visited,long deadline) {
        if (visited[0]++>=850 || out.length()>=limit || SystemClock.elapsedRealtime()>=deadline || sensitive(node)) return;
        String name=cap(node.getText(),240);
        if (name.isEmpty()) name=cap(node.getContentDescription(),240);
        String resourceId=cap(node.getViewIdResourceName(),160);
        String searchable=(name+" "+resourceId).toLowerCase(Locale.ROOT);
        boolean actionable=node.isEnabled() && (node.isClickable() || node.isEditable() || node.isFocusable() || (node.getActions() & AccessibilityNodeInfo.ACTION_SELECT)!=0);
        Rect bounds=new Rect(); node.getBoundsInScreen(bounds);
        if (!path.isEmpty() && node.isVisibleToUser() && !bounds.isEmpty() &&
            (query.isEmpty() ? actionable || !name.isEmpty() : searchable.contains(query))) {
            JSONObject match=response("name",name,"role",cap(node.getClassName(),120),"resource_id",resourceId,
                "bounds",response("x",bounds.left,"y",bounds.top,"width",bounds.width(),"height",bounds.height()));
            if (actionable) {
                String ref="a"+UUID.randomUUID().toString().replace("-","");
                refs.put(ref,new Target(windowId,signature(node),path));
                try { match.put("ref_id",ref); }
                catch (JSONException failure) { throw new IllegalStateException(failure); }
            }
            out.put(match);
        }
        if (path.size()>=36) return;
        for (int i=node.getChildCount()-1;i>=0 && visited[0]<850 && out.length()<limit
            && SystemClock.elapsedRealtime()<deadline;i--) {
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
            refs.clear();
            if (!success) return error("Android rejected the element action");
            if (!args.optBoolean("inspect_after",true)) return response("ok",true,"action",response("ok",true));
            AccessibilityNodeInfo fresh=getRootInActiveWindow();
            if (fresh==null) return response("ok",true,"inspection",error("No current window"));
            try {
                return response("ok",true,"action",response("ok",true),"inspection",
                    protectedWindow(fresh) ? error("Protected window") : snapshot(session,fresh));
            } finally { fresh.recycle(); }
        } finally { if (node!=null) node.recycle(); }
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
                        ? snapshot(session,root) : error("Requested app is not in the foreground")); break;
                case "native_click":
                case "native_type":
                case "native_focus":
                case "native_select":
                case "native_select_all":
                    result.complete(mutate(session,root,args,op,expires)); break;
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
                    refs.clear();
                    break;
                case "mouse":
                    tap(root,args,result); break;
                case "screenshot":
                    if (args.optInt("screen",0)!=0) { result.complete(error("Only screen 0 is available")); break; }
                    if (hasSensitiveFocus(root)) { result.complete(error("Protected input is focused")); break; }
                    capture(session,window(root),result,false); break;
                default:
                    result.complete(error("Action unavailable on Android"));
            }
        } finally { root.recycle(); }
    }
    private void tap(AccessibilityNodeInfo root,JSONObject args,CompletableFuture<JSONObject> result) {
        if (!args.optString("action").equals("click")) { result.complete(error("Android supports taps. Set action to click.")); return; }
        Rect bounds=new Rect(); root.getBoundsInScreen(bounds);
        int x=args.optInt("x",-1),y=args.optInt("y",-1);
        if (!bounds.contains(x,y)) { result.complete(error("Tap is outside the foreground app")); return; }
        Path path=new Path(); path.moveTo(x,y);
        refs.clear();
        boolean accepted=dispatchGesture(new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(path,0,45)).build(),
            new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription gesture) { result.complete(response("ok",true,"action","click","x",x,"y",y)); }
                @Override public void onCancelled(GestureDescription gesture) { result.complete(error("Tap was cancelled")); }
            },main);
        if (!accepted) result.complete(error("Android refused the tap"));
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
        String term=query.trim().toLowerCase(Locale.ROOT);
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
            refs.clear();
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
            refs.clear();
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
