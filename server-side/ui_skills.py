"""V10 bounded, reusable, verified navigation skills. No private values retained."""
import json,re,time,hashlib,heapq
from mental_simulation import simulate
# Automatic replay limited to benign controls in specifically known apps.
SAFE={
 "com.android.deskclock":{"alarm","world clock","stopwatch","timer","add clock","search for country or city","back"},
 "com.google.android.deskclock":{"alarm","world clock","stopwatch","timer","add clock","search for country or city","back"},
 "com.miui.calculator":{"calculator","converter","finance"},
 "com.android.chrome":{"new tab","close","back","search","search or type web address","customize and control google chrome","open the home page"},
}
def norm(v):return " ".join(str(v).casefold().split())
def marker(label,selected=False):
 return json.dumps([norm(label),bool(selected)],ensure_ascii=False,separators=(",",":"))
def decode(m): 
 l,s=json.loads(m);return {"label":l,"selected":s}
def safe_recipe(pkg,steps):
 allowed=SAFE.get(pkg)
 if not allowed or not 1<=len(steps)<=8:return None
 clean=[];params=0
 for i,s in enumerate(steps):
  op=s.get("op")
  if op not in ("click","type","wait"):return None
  label=s.get("label","");expected=s.get("expect","")
  if norm(label) not in allowed and not (op=="type" and norm(label)=="@focused_editor"):return None
  if s.get("skip_if_visible") or s.get("abort_if_visible"):return None
  guard=s.get("require_visible","")
  if guard and norm(guard) not in allowed and not (op=="type" and norm(guard)=="@focused_editor"):return None
  if op=="wait" and (expected or s.get("text")):return None
  if op=="click" and (not expected or norm(expected) not in allowed or s.get("text")):return None
  if op=="type":
   # Only explicit, observed search fields; typed value becomes a parameter,
   # and the expected marker must equal the supplied value. No history of it.
   if norm(label) not in {"search","search or type web address","search for country or city","@focused_editor"} or not s.get("text") or expected!=s["text"] or s.get("expect_selected"):return None
   params+=1
   if params>1 or i!=len(steps)-1:return None
  row={k:s[k] for k in ("op","label","expect","wait_ms","require_visible","require_selected","expect_selected") if k in s}
  if op=="type":row["expect"]="$value";row["text"]="$value"
  clean.append(row)
 if not any(x["op"] in ("click","type") for x in clean):return None
 if not clean[0].get("require_visible"):
  clean[0]["require_visible"]=clean[0]["label"];clean[0]["require_selected"]=False
 src=marker(clean[0]["require_visible"],clean[0].get("require_selected",False))
 last=clean[-1]
 dst=marker(last.get("expect") or last["label"],last.get("expect_selected",False))
 if src==dst and not params:return None
 return clean,params,src,dst
def train(c,agent,pkg,recipe,result,elapsed,*,replay_ids=None):
 if not recipe or not result.get("ok"):return None
 steps,params,src,dst=recipe;rows=result.get("results",[])
 if len(rows)!=len(steps) or result.get("completed_steps")!=len(steps):return None
 # Fresh recipes require genuinely new postcondition evidence. Replays
 # may instead rely on the exact previously learned guarded sequence.
 replay=bool(replay_ids)
 if replay:
  expected=[]
  for ident in replay_ids:
   old=c.execute("SELECT steps FROM learning.skills WHERE agent=? AND package=? AND id=?",(agent,pkg,ident)).fetchone()
   if not old:return None
   expected.extend(json.loads(old[0]))
  if expected!=steps:return None
 for step,row in zip(steps,rows):
  if not row.get("verified") or row.get("skipped"):return None
  if step["op"] in ("click","type") and not(row.get("action_accepted") and (row.get("transition_verified") or replay)):return None
 raw=json.dumps(steps,ensure_ascii=False,separators=(",",":"),sort_keys=True)
 ident=hashlib.sha256((pkg+"|"+raw).encode()).hexdigest()[:24]
 c.execute("INSERT INTO learning.skills VALUES(?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(agent,package,id) DO UPDATE SET good=min(100000,good+1),mean_ms=0.8*mean_ms+0.2*excluded.mean_ms,stamp=excluded.stamp",(agent,pkg,ident,src,dst,raw,params,1,0,max(1,min(10000,elapsed)),time.time()))
 c.execute("DELETE FROM learning.skills WHERE agent=? AND rowid NOT IN(SELECT rowid FROM learning.skills WHERE agent=? ORDER BY stamp DESC LIMIT 128)",(agent,agent))
 return ident
def entries(c,agent,pkg):
 out=[]
 for id,src,dst,raw,p,good,bad,ms,stamp in c.execute("SELECT id,source,target,steps,param_count,good,bad,mean_ms,stamp FROM learning.skills WHERE agent=? AND package=?",(agent,pkg)):
  steps=json.loads(raw)
  age=max(0,time.time()-stamp);decay=2**(-age/(7*86400))
  reliability=(2+good*decay)/(4+(good+bad)*decay)
  out.append({"skill_id":id,"start":decode(src),"goal":decode(dst),"source":src,"target":dst,"steps":steps,"parameters":p,"successes":good,"failures":bad,"mean_ms":round(ms,1),"reliability":round(reliability,3),"cost":round(ms/max(.15,reliability),1),"age_seconds":round(age)})
 return out
# Human demonstrations are hints, not verified autonomous skills.
CLOCKS={"com.android.deskclock","com.google.android.deskclock"}
TABS={"alarm":"Alarm","timer":"Timer","stopwatch":"Stopwatch","world clock":"World clock"}
def import_demonstrations(c,agent,pkg,edges):
 if pkg not in CLOCKS or not isinstance(edges,list) or len(edges)>12:raise ValueError("Invalid clock demonstration")
 clean={}
 for e in edges:
  if not isinstance(e,dict):raise ValueError("Invalid demonstration edge")
  a,b=e.get("from"),e.get("to")
  if a not in TABS or b not in TABS or a==b:raise ValueError("Invalid clock tab")
  n,ms=e.get("count"),e.get("mean_ms")
  if type(n) is not int or not 1<=n<=1000 or type(ms) not in (int,float) or not 1<=ms<=4000:raise ValueError("Invalid demonstration evidence")
  clean[(a,b)]=(n,ms)
 c.execute("DELETE FROM learning.demo_edges WHERE agent=? AND package=?",(agent,pkg))
 for (a,b),(n,ms) in clean.items():
  c.execute("INSERT INTO learning.demo_edges VALUES(?,?,?,?,?,?,?)",(agent,pkg,a,b,n,ms,time.time()))
 return len(clean)
def demo_entries(c,agent,pkg):
 out=[]
 for a,b,n,ms in c.execute("SELECT src,dst,seen,mean_ms FROM learning.demo_edges WHERE agent=? AND package=?",(agent,pkg)):
  if a not in TABS or b not in TABS:continue
  # Human observations may suggest a route, but never increase verified skill counts.
  ident="demo-"+hashlib.sha256((pkg+"|"+a+"|"+b).encode()).hexdigest()[:19]
  out.append({"skill_id":ident,"source":marker(a,True),"target":marker(b,True),"start":decode(marker(a,True)),"goal":decode(marker(b,True)),
   "steps":[{"op":"click","label":TABS[b],"expect":TABS[b],"expect_selected":True,"require_visible":TABS[a],"require_selected":True,"wait_ms":1800}],
   "parameters":0,"successes":0,"failures":0,"demonstrations":n,"demonstration_only":True,"mean_ms":max(100,ms),"reliability":0.45})
 return out
def plan(c,agent,pkg,start,goal,start_selected=False,goal_selected=False,skill_id="",include_demonstrations=False):
 src=marker(start,start_selected);dst=marker(goal,goal_selected)
 rows=entries(c,agent,pkg)
 if include_demonstrations and not skill_id:
  existing={(e["source"],e["target"]) for e in rows}
  rows += [e for e in demo_entries(c,agent,pkg) if (e["source"],e["target"]) not in existing]
 if skill_id:
  rows=[x for x in rows if x["skill_id"]==skill_id and x["source"]==src and x["target"]==dst]
 result=simulate(rows,src,dst)
 if not result["alternatives"]:
  return {"ok":False,"error":"No bounded route for this start and goal",**result}
 best=result["alternatives"][0]
 return {"ok":True,**result,**best}

def mark_failure(c,agent,pkg,route,result):
 # Only score failure against an actually dispatched unverified step in a
 # single known recipe; stale context, permission and timeouts are unknown.
 if len(route)!=1:return
 rows=result.get("results",[])
 if result.get("ok") or not rows:return
 last=rows[-1]
 if last.get("action_accepted") and not last.get("verified") and "expected label did not appear" in result.get("error",""):
  c.execute("UPDATE learning.skills SET bad=min(100000,bad+1),stamp=? WHERE agent=? AND package=? AND id=?",(time.time(),agent,pkg,route[0]["skill_id"]))
