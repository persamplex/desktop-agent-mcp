package io.persamplex.agent;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;

public final class LearningActivity extends Activity {
    private static final int BG=0xff0d1421,CARD=0xff182336,EDGE=0xff2b3c53,TEXT=0xffeef4ff,MUTED=0xff9aabc1,TEAL=0xff56dfb7,BLUE=0xff8299ff,AMBER=0xffffc577;
    private LinearLayout body,root;
    private Spinner apps,metric;
    private AdaptiveStats store;
    private JSONObject data;
    private final ArrayList<String> keys=new ArrayList<>();
    private boolean loading;
    private int dp(float v){return Math.round(v*getResources().getDisplayMetrics().density);}
    private GradientDrawable shape(int color,int radius){GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(radius));g.setStroke(dp(1),EDGE);return g;}
    private TextView text(String s,int size,int color){TextView v=new TextView(this);v.setText(s);v.setTextSize(size);v.setTextColor(color);return v;}
    private void add(LinearLayout p,View v,int bottom){LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(-1,-2);l.bottomMargin=dp(bottom);p.addView(v,l);}
    private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private LinearLayout panel(){LinearLayout l=column();l.setBackground(shape(CARD,14));l.setPadding(dp(15),dp(14),dp(15),dp(14));add(body,l,12);return l;}
    private void heading(LinearLayout p,String s){TextView t=text(s,16,TEXT);t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);add(p,t,7);}
    private Button button(String s){Button b=new Button(this);b.setText(s);b.setTextColor(TEXT);b.setAllCaps(false);b.setBackground(shape(CARD,9));return b;}
    @Override public void onCreate(Bundle state){
        super.onCreate(state);store=AdaptiveStats.get(this);
        getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setBackgroundColor(BG);
        root=column();root.setPadding(dp(18),dp(18),dp(18),dp(24));scroll.addView(root);
        LinearLayout shell=column();shell.setBackgroundColor(BG);
        shell.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        shell.addView(new BottomNavigation(this,true,()->finish(),()->{}),new LinearLayout.LayoutParams(-1,-2));
        setContentView(shell);
        LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title=text("Learning lab",28,TEXT);title.setTypeface(Typeface.DEFAULT,Typeface.BOLD);top.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        add(root,top,9);
        add(root,text("REFLEX  ·  ADAPTIVE ENGINE",12,TEAL),6);
        add(root,text("On-device observations. No AI model or cloud analytics.",13,MUTED),16);
        Switch learning=new Switch(this);learning.setText("Adaptive learning");learning.setTextColor(TEXT);learning.setChecked(store.enabled());
        learning.setOnCheckedChangeListener((b,on)->{store.setEnabled(on);render();});add(root,learning,8);
        LinearLayout buttons=new LinearLayout(this);
        Button refresh=button("Refresh"),reset=button("Clear statistics");
        refresh.setOnClickListener(v->load());
        reset.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("Clear local learning statistics?")
            .setMessage("This removes indexer preferences and chart history on this device. Server skills are not affected.")
            .setNegativeButton("Cancel",null).setPositiveButton("Clear",(d,w)->{store.clear();load();}).show());
        buttons.addView(refresh,new LinearLayout.LayoutParams(0,dp(45),1));LinearLayout.LayoutParams second=new LinearLayout.LayoutParams(0,dp(45),1);second.leftMargin=dp(8);buttons.addView(reset,second);add(root,buttons,14);
        AppMap maps=AppMap.get(this);
        add(root,text("STRUCTURAL APP MEMORY",12,TEAL),6);
        add(root,text("Automatically learns stable native controls in approved foreground apps. No web pages, chat lists, editable values or coordinates are retained.",13,MUTED),8);
        Switch automatic=new Switch(this);automatic.setText("Continuous structural learning");automatic.setTextColor(TEXT);automatic.setChecked(maps.enabled());
        automatic.setOnCheckedChangeListener((v,on)->{
            if(on&&maps.approved().isEmpty()){v.setChecked(false);chooseMapApps();return;}
            maps.setEnabled(on);
        });add(root,automatic,8);
        Button scope=button("Choose apps to learn");scope.setOnClickListener(v->chooseMapApps());add(root,scope,8);
        Switch sharing=new Switch(this);sharing.setText("Share structural maps with enrolled hub");sharing.setTextColor(TEXT);sharing.setChecked(maps.sharing());
        sharing.setOnCheckedChangeListener((v,on)->maps.setSharing(on));add(root,sharing,8);
        Button memory=button("Inspect learned app maps");memory.setOnClickListener(v->showMaps());add(root,memory,8);
        Button forget=button("Clear app maps");forget.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("Clear structural memory?")
            .setMessage("Deletes all local app trees and observed routes. Does not clear existing server skills.")
            .setNegativeButton("Cancel",null).setPositiveButton("Clear",(d,w)->maps.clear()).show());add(root,forget,14);
        add(root,text("APP",11,MUTED),4);apps=new Spinner(this);apps.setBackground(shape(CARD,8));add(root,apps,12);
        add(root,text("METRIC",11,MUTED),4);metric=new Spinner(this);metric.setBackground(shape(CARD,8));
        metric.setAdapter(adapter(Arrays.asList("Batch · per completed step","Browser · per completed page")));add(root,metric,12);
        body=column();add(root,body,0);
        AdapterView.OnItemSelectedListener listen=new AdapterView.OnItemSelectedListener(){public void onItemSelected(AdapterView<?> p,View v,int i,long id){if(!loading)render();}public void onNothingSelected(AdapterView<?> p){}};
        apps.setOnItemSelectedListener(listen);metric.setOnItemSelectedListener(listen);
        load();
    }
    private void chooseMapApps(){
        AppMap maps=AppMap.get(this);
        android.content.pm.PackageManager pm=getPackageManager();
        Intent launcher=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        TreeMap<String,String> labels=new TreeMap<>();
        for(android.content.pm.ResolveInfo row:pm.queryIntentActivities(launcher,0)){
            if(row.activityInfo==null)continue;String pkg=row.activityInfo.packageName;
            if(AppMap.allowedPackage(pkg)&&!pkg.equals(getPackageName()))labels.put(pkg,appName(pkg)+" · "+pkg);
        }
        List<String> packages=new ArrayList<>(labels.keySet());String[] names=new String[packages.size()];boolean[] checked=new boolean[packages.size()];
        Set<String> approved=maps.approved();
        for(int i=0;i<packages.size();i++){names[i]=labels.get(packages.get(i));checked[i]=approved.contains(packages.get(i));}
        new AlertDialog.Builder(this).setTitle("Approve up to 24 apps")
            .setMultiChoiceItems(names,checked,(d,i,on)->checked[i]=on)
            .setNegativeButton("Cancel",null).setPositiveButton("Save",(d,w)->{
                Set<String> chosen=new LinkedHashSet<>();for(int i=0;i<packages.size();i++)if(checked[i])chosen.add(packages.get(i));
                if(chosen.size()>AppMap.MAX_APPS){Toast.makeText(this,"Select at most 24 apps",Toast.LENGTH_LONG).show();return;}
                maps.setApproved(chosen);maps.setEnabled(!chosen.isEmpty());recreate();
            }).show();
    }
    private void showMaps(){
        AppMap maps=AppMap.get(this);JSONArray rows=maps.catalog(false).optJSONArray("apps");
        if(rows==null||rows.length()==0){Toast.makeText(this,"No structural maps learned yet",Toast.LENGTH_SHORT).show();return;}
        String[] names=new String[rows.length()],packages=new String[rows.length()];
        for(int i=0;i<rows.length();i++){JSONObject r=rows.optJSONObject(i);packages[i]=r.optString("package_id");names[i]=appName(packages[i])+" · "+r.optInt("states")+" states · "+r.optInt("transitions")+" routes";}
        new AlertDialog.Builder(this).setTitle("Learned app maps").setItems(names,(d,i)->{
            JSONObject map=maps.read(packages[i],false);JSONArray states=map.optJSONArray("states"),edges=map.optJSONArray("edges");
            StringBuilder body=new StringBuilder();if(states!=null)for(int j=0;j<states.length();j++){
                JSONObject state=states.optJSONObject(j);body.append("State ").append(j+1).append(" · ").append(state.optInt("visits")).append(" visits\n");
                JSONArray nodes=state.optJSONArray("nodes");if(nodes!=null)for(int k=0;k<nodes.length();k++){
                    JSONObject n=nodes.optJSONObject(k);if(!n.optString("label").isEmpty())body.append("  ").append(n.optString("label")).append(n.optBoolean("stable")?" ✓":" · candidate").append("\n");
                }body.append("\n");
            }
            body.append("Observed routes: ").append(edges==null?0:edges.length());
            new AlertDialog.Builder(this).setTitle(appName(packages[i])).setMessage(body.toString()).setPositiveButton("Close",null).show();
        }).setNegativeButton("Close",null).show();
    }
    private ArrayAdapter<String> adapter(List<String> labels){return new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,labels){
        @Override public View getView(int p,View old,android.view.ViewGroup parent){TextView t=(TextView)super.getView(p,old,parent);t.setTextColor(TEXT);t.setPadding(dp(12),dp(10),dp(12),dp(10));return t;}
        @Override public View getDropDownView(int p,View old,android.view.ViewGroup parent){TextView t=(TextView)super.getDropDownView(p,old,parent);t.setTextColor(TEXT);t.setBackgroundColor(CARD);return t;}
    };}
    @Override protected void onResume(){super.onResume();if(store!=null&&apps!=null)load();}
    private String appName(String pkg){
        try{return getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(pkg,0)).toString();}
        catch(Exception ignored){return pkg;}
    }
    private void load(){
        String old=apps.getSelectedItemPosition()>=0&&apps.getSelectedItemPosition()<keys.size()?keys.get(apps.getSelectedItemPosition()):"";
        loading=true;data=store.snapshot();keys.clear();for(Iterator<String> it=data.keys();it.hasNext();)keys.add(it.next());Collections.sort(keys);
        List<String> names=new ArrayList<>();for(String k:keys)names.add(appName(k));
        if(names.isEmpty())names.add("No observed apps");
        apps.setAdapter(adapter(names));if(keys.contains(old))apps.setSelection(keys.indexOf(old));
        loading=false;render();
    }
    private static JSONObject obj(JSONObject parent,String key){JSONObject x=parent==null?null:parent.optJSONObject(key);return x==null?new JSONObject():x;}
    private static String pct(int n,int d){return d<=0?"—":String.format(Locale.ROOT,"%.0f%%",100.0*n/d);}
    private static String ms(double n){return String.format(Locale.ROOT,"%.0f ms",n);}
    private void render(){
        body.removeAllViews();int selected=apps.getSelectedItemPosition();
        if(data==null||keys.isEmpty()||selected<0||selected>=keys.size()){
            LinearLayout p=panel();heading(p,"Waiting for real observations");add(p,text("Run a few authorized Reflex actions in an app. Indexer rankings and measured trends will appear here. No fabricated baseline.",14,MUTED),0);return;
        }
        String pkg=keys.get(selected);JSONObject a=obj(data,pkg);String operation=metric.getSelectedItemPosition()==1?"android_browse":"android_batch";
        JSONObject mission=obj(obj(a,"missions"),operation);
        LinearLayout overview=panel();heading(overview,appName(pkg));add(overview,text(pkg,11,MUTED),12);
        LinearLayout numbers=new LinearLayout(this);
        kpi(numbers,"MISSIONS",String.valueOf(mission.optInt("runs")),BLUE);
        kpi(numbers,"SUCCESS",pct(mission.optInt("success"),mission.optInt("runs")),TEAL);
        kpi(numbers,"RECENT EMA",mission.has("mean_ms")?ms(mission.optDouble("mean_ms")):"—",TEXT);add(overview,numbers,8);
        int n=mission.optInt("samples");JSONArray h=mission.optJSONArray("history");
        if(n>=6&&h!=null&&h.length()>=3){
            double baseline=mission.optLong("baseline_sum")/3.0,recent=0;
            for(int i=h.length()-3;i<h.length();i++)recent+=h.optLong(i)/3.0;
            double change=100*(baseline-recent)/Math.max(1,baseline);
            String delta=String.format(Locale.ROOT,"%+.1f%%",change);
            TextView t=text(delta+(change>=0?" lower latency":" change in speed"),24,change>=0?TEAL:AMBER);t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);add(overview,t,5);
            add(overview,text("First 3 vs latest 3 successful samples. Workloads may differ.",12,MUTED),0);
        }else add(overview,text("Trend comparison needs 6 successful samples. Recorded: "+n,12,MUTED),0);
        LinearLayout trend=panel();heading(trend,"Execution latency");
        add(trend,text("Milliseconds per completed "+(operation.equals("android_batch")?"step":"page")+" · successful missions",12,MUTED),10);
        if(h!=null&&h.length()>0){Trend chart=new Trend(h);add(trend,chart,0);}
        else add(trend,text("No successful samples for this metric yet.",14,MUTED),0);
        JSONObject index=obj(a,"indexers");
        LinearLayout methods=panel();heading(methods,"Adaptive indexer");
        add(methods,text("Preferred resolver is chosen per operation using smoothed search yield, verified outcomes and latency. It never authorizes a click.",12,MUTED),12);
        for(String op:new String[]{"click","type","wait","selected"}){
            JSONObject group=index.optJSONObject(op);if(group==null)continue;
            String preferred=AdaptiveStats.preferred(a,op,pkg.startsWith("com.android.chrome"));
            TextView label=text(op.toUpperCase(Locale.ROOT)+"  ·  "+friendly(preferred),13,BLUE);label.setTypeface(Typeface.DEFAULT,Typeface.BOLD);add(methods,label,7);
            for(String m:new String[]{"native","tree","focused_editor"}){
                JSONObject x=group.optJSONObject(m);if(x==null)continue;
                int attempts=x.optInt("attempts"),hits=x.optInt("hits"),verified=x.optInt("verified"),failed=x.optInt("unverified");
                add(methods,text(friendly(m)+"   "+ms(x.optDouble("mean_ms"))+"   ·   "+hits+"/"+attempts+" hits",13,TEXT),4);
                add(methods,new Meter(attempts==0?0:(float)hits/attempts,TEAL),5);
                add(methods,text("Verified actions: "+verified+"/"+(verified+failed)+" ("+pct(verified,verified+failed)+")  ·  Unknown searches: "+x.optInt("unknown")+"  ·  Ambiguous: "+x.optInt("ambiguous"),11,MUTED),4);
                JSONObject evidence=obj(x,"evidence");StringBuilder e=new StringBuilder();for(String k:new String[]{"text","description","hint","semantic","focus"})if(evidence.optInt(k)>0){if(e.length()>0)e.append("  ·  ");e.append(k).append(' ').append(evidence.optInt(k));}
                if(e.length()>0)add(methods,text("Match source: "+e,11,MUTED),8);
            }
        }
        if(index.length()==0)add(methods,text("No exact-search observations yet.",14,MUTED),0);
        LinearLayout privacy=panel();heading(privacy,"Learning boundaries");add(privacy,text("Up to 24 apps and 40 recent successful samples per metric. Search-hit rates are not text recognition accuracy; only verified outcomes support action quality. No screenshots, page text, input values or URLs are retained in these statistics.",12,MUTED),0);
    }
    private String friendly(String s){return "native".equals(s)?"Native text": "tree".equals(s)?"Semantic tree":"Focused editor";}
    private void kpi(LinearLayout row,String name,String value,int color){
        LinearLayout l=column();TextView v=text(value,18,color);v.setTypeface(Typeface.DEFAULT,Typeface.BOLD);add(l,v,4);add(l,text(name,10,MUTED),0);row.addView(l,new LinearLayout.LayoutParams(0,-2,1));
    }
    private final class Meter extends View {
        final float amount;final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);final int color;
        Meter(float amount,int color){super(LearningActivity.this);this.amount=Math.max(0,Math.min(1,amount));this.color=color;setMinimumHeight(dp(7));}
        @Override protected void onMeasure(int w,int h){setMeasuredDimension(MeasureSpec.getSize(w),dp(7));}
        @Override protected void onDraw(Canvas c){paint.setColor(EDGE);c.drawRoundRect(0,0,getWidth(),getHeight(),dp(4),dp(4),paint);paint.setColor(color);c.drawRoundRect(0,0,getWidth()*amount,getHeight(),dp(4),dp(4),paint);}
    }
    private final class Trend extends View {
        final JSONArray h;final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Trend(JSONArray h){super(LearningActivity.this);this.h=h;setContentDescription("Measured latency trend, "+h.length()+" samples");}
        @Override protected void onMeasure(int w,int height){setMeasuredDimension(MeasureSpec.getSize(w),dp(158));}
        @Override protected void onDraw(Canvas c){
            float left=dp(43),right=getWidth()-dp(8),top=dp(10),bottom=getHeight()-dp(26);
            double max=1;for(int i=0;i<h.length();i++)max=Math.max(max,h.optDouble(i));max=Math.ceil(max/50)*50;
            p.setTextSize(dp(10));p.setStrokeWidth(dp(1));p.setStyle(Paint.Style.FILL);
            for(int i=0;i<=3;i++){float y=bottom-(bottom-top)*i/3f;p.setColor(EDGE);c.drawLine(left,y,right,y,p);p.setColor(MUTED);c.drawText(String.valueOf(Math.round(max*i/3)),0,y+dp(3),p);}
            Path line=new Path();for(int i=0;i<h.length();i++){float x=h.length()==1?(left+right)/2:left+(right-left)*i/(h.length()-1);float y=bottom-(float)(h.optDouble(i)/max)*(bottom-top);if(i==0)line.moveTo(x,y);else line.lineTo(x,y);}
            p.setColor(TEAL);p.setStrokeWidth(dp(2.4f));p.setStyle(Paint.Style.STROKE);c.drawPath(line,p);p.setStyle(Paint.Style.FILL);
            for(int i=0;i<h.length();i++){float x=h.length()==1?(left+right)/2:left+(right-left)*i/(h.length()-1);float y=bottom-(float)(h.optDouble(i)/max)*(bottom-top);c.drawCircle(x,y,dp(2.5f),p);}
            p.setColor(MUTED);c.drawText("Older",left,bottom+dp(19),p);c.drawText("Latest",right-dp(33),bottom+dp(19),p);
        }
    }
}
