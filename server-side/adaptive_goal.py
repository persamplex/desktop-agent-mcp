"""Bounded goal execution. Only explicit navigation goals; no message sends or private parameter history."""
import asyncio,re,time,unicodedata
import app_map_planner as maps
from task_preflight import REPLAY_PACKAGES

TELEGRAM="org.telegram.messenger"
VARIANTS=("reflex","fresh_ref")
def norm(s):
    return " ".join(unicodedata.normalize("NFKC",str(s)).casefold().replace("ي","ی").replace("ك","ک").split())
def valid_target(s):
    return isinstance(s,str) and 1<=len(s.strip())<=100 and not any(ord(c)<32 or c in ",\u2028\u2029" for c in s)
def personal_status(s):
    s=norm(s)
    return s in {"online","offline","bot"} or s.startswith("last seen ")
def chat_result(n,target):
    if n.get("role")!="android.view.ViewGroup" or "clickable" not in n.get("states",[]) or not n.get("ref_id"):return False
    label=n.get("name","")
    head,sep,tail=label.partition(", ")
    return bool(sep and norm(head)==norm(target) and personal_status(tail))
def chat_header(nodes,target):
    for n in nodes:
        if n.get("role")!="android.widget.FrameLayout":continue
        name,sep,status=n.get("name","").partition("\n")
        if sep and norm(name)==norm(target) and personal_status(status):return True
    return False
def report(result):
    d=result.get("inspection",result).get("data",{})
    return d.get("page_report",d)
def choose_variant(rows):
    scores={v:(2+rows.get(v,{}).get("good",0))/(4+rows.get(v,{}).get("good",0)+rows.get(v,{}).get("bad",0)) for v in VARIANTS}
    return max(VARIANTS,key=lambda v:(scores[v],v=="reflex"))

class Runner:
    def __init__(self,call,agent,package,budget=22):
        self.call=call;self.agent=agent;self.package=package
        self.deadline=time.monotonic()+budget;self.stages=[];self.reflex_steps=0
        self.variant=None;self.variant_ok=None
    async def invoke(self,name,**kwargs):
        if time.monotonic()>=self.deadline:return {"ok":False,"error_code":"GOAL_BUDGET"}
        start=time.monotonic()
        out=await self.call(name,agent=self.agent,**kwargs)
        self.stages.append({"tool":name,"ok":bool(out.get("ok")),"elapsed_ms":round((time.monotonic()-start)*1000),
            "device_ms":out.get("device_timing",{}).get("total_ms")})
        return out
    def outcome(self,ok,reason,**extra):
        return {"ok":ok,"needs_agent":not ok,"reason":reason,"package_id":self.package,
                "stages":self.stages,"reflex_steps":self.reflex_steps,"variant":self.variant,
                "variant_ok":self.variant_ok,"resume_hint":None if ok else
                "Inspect fresh foreground and continue the explicitly authorized goal; never repeat an uncertain mutation.",
                **extra}
    async def chat(self,memory,target,preferred,resume=False):
        if self.package!=TELEGRAM or not valid_target(target):return self.outcome(False,"INVALID_CHAT_GOAL")
        if not memory.get("ok"):return self.outcome(False,"MAP_UNAVAILABLE")
        labels={norm(n.get("label","")) for s in memory.get("states",[]) for n in s.get("nodes",[]) if n.get("clickable")}
        if "search" not in labels:return self.outcome(False,"SEARCH_NOT_LEARNED")
        if not resume:
            opened=await self.invoke("android_open_app",package_id=self.package)
            if not opened.get("ok"):return self.outcome(False,"OPEN_FAILED")
        else:
            page=await self.invoke("android_page_report")
            if not page.get("ok") or report(page).get("app")!=self.package:return self.outcome(False,"FOREGROUND_CHANGED")
            if chat_header(report(page).get("actionable",[]),target):return self.outcome(True,"ALREADY_AT_GOAL")
            found=await self.invoke("android_find_elements",query=target,limit=12)
            if found.get("ok") and found.get("foreground")==self.package and any(n.get("role")=="android.widget.EditText" and norm(n.get("name",""))==norm(target) for n in found.get("elements",[])):
                return await self.finish_chat(found,target)
        search=await self.invoke("android_find_elements",query="Search",limit=8)
        if not search.get("ok") or search.get("foreground")!=self.package or search.get("scan_truncated") or search.get("limit_reached"):
            return self.outcome(False,"SEARCH_CONTEXT_UNKNOWN")
        nodes=search.get("elements",[])
        fields=[n for n in nodes if n.get("role")=="android.widget.EditText" and "editable" in n.get("states",[]) and norm(n.get("name","")) in {"search","search chats"}]
        buttons=[n for n in nodes if n.get("role")=="android.widget.ImageButton" and "clickable" in n.get("states",[]) and norm(n.get("name",""))=="search"]
        if len(fields)>1 or (not fields and len(buttons)!=1):return self.outcome(False,"SEARCH_AMBIGUOUS_OR_MISSING")
        self.variant=preferred if preferred in VARIANTS else "reflex"
        if self.variant=="fresh_ref":
            if not fields:
                clicked=await self.invoke("android_click_element",window_id=search["window_id"],ref_id=buttons[0]["ref_id"],inspect_after=True)
                if not clicked.get("ok"):return self.outcome(False,"SEARCH_CLICK_UNVERIFIED")
                p=report(clicked)
                if p.get("app")!=self.package:return self.outcome(False,"FOREGROUND_CHANGED")
                fields=[n for n in p.get("actionable",[]) if n.get("role")=="android.widget.EditText" and "focused" in n.get("states",[]) and "editable" in n.get("states",[])]
                search={"window_id":p.get("window_id")}
                if len(fields)!=1:return self.outcome(False,"SEARCH_EDITOR_AMBIGUOUS")
            typed=await self.invoke("android_type_text",window_id=search["window_id"],ref_id=fields[0]["ref_id"],text=target,inspect_after=True)
            if not typed.get("ok"):return self.outcome(False,"TYPE_UNVERIFIED")
            self.variant_ok=True
        else:
            steps=[]
            if fields:
                selector=fields[0]["name"]
            else:
                steps.append({"op":"click","label":buttons[0]["name"],"expect":"@focused_editor","wait_ms":1600})
                selector="@focused_editor"
            steps.append({"op":"type","label":selector,"text":target,"expect":target,"wait_ms":1000})
            local=await self.invoke("android_reflex_chain",package_id=self.package,steps=steps,auto_task=False,learn_skill=False,inspect_after=True)
            self.reflex_steps+=local.get("completed_steps",0)
            self.variant_ok=bool(local.get("ok"))
            rows=local.get("results",[])
            if not local.get("ok") and not any(x.get("op")=="type" and x.get("action_accepted") for x in rows):
                return self.outcome(False,"REFLEX_STOPPED_BEFORE_VERIFIED_TYPE")
        # A failed type postcondition is not retried. Fresh exact search
        # evidence may establish that the previously dispatched input worked.
        for i in range(3):
            found=await self.invoke("android_find_elements",query=target,limit=12)
            if not found.get("ok") or found.get("foreground")!=self.package or found.get("scan_truncated") or found.get("limit_reached"):
                return self.outcome(False,"RESULT_CONTEXT_UNKNOWN")
            exact=[n for n in found.get("elements",[]) if chat_result(n,target)]
            if len(exact)>1:return self.outcome(False,"CHAT_AMBIGUOUS")
            if exact:
                if not any(n.get("role")=="android.widget.EditText" and norm(n.get("name",""))==norm(target) for n in found.get("elements",[])):
                    return self.outcome(False,"QUERY_NOT_VERIFIED")
                return await self.finish_chat(found,target)
            if i<2:await asyncio.sleep(.15)
        return self.outcome(False,"CHAT_NOT_FOUND")
    async def finish_chat(self,found,target):
        if found.get("scan_truncated") or found.get("limit_reached"):return self.outcome(False,"RESULT_CONTEXT_UNKNOWN")
        exact=[n for n in found.get("elements",[]) if chat_result(n,target)]
        if len(exact)!=1:return self.outcome(False,"CHAT_AMBIGUOUS_OR_MISSING")
        clicked=await self.invoke("android_click_element",window_id=found["window_id"],ref_id=exact[0]["ref_id"],inspect_after=True)
        if not clicked.get("ok"):return self.outcome(False,"CHAT_CLICK_UNVERIFIED")
        page=report(clicked)
        if page.get("app")==self.package and chat_header(page.get("actionable",[]),target):
            return self.outcome(True,"CHAT_HEADER_VERIFIED")
        page=await self.invoke("android_page_report")
        if page.get("ok") and report(page).get("app")==self.package and chat_header(report(page).get("actionable",[]),target):
            return self.outcome(True,"CHAT_HEADER_VERIFIED")
        return self.outcome(False,"CHAT_HEADER_UNVERIFIED")
    async def structural(self,memory,goal_state,resume=False):
        if self.package not in REPLAY_PACKAGES or not memory.get("ok") or not maps.valid_id(goal_state):
            return self.outcome(False,"STRUCTURAL_REPLAY_UNAVAILABLE")
        if not resume:
            opened=await self.invoke("android_open_app",package_id=self.package)
            if not opened.get("ok"):return self.outcome(False,"OPEN_FAILED")
        current=await self.invoke("android_app_map_current",package_id=self.package,auto_task=False)
        if not current.get("ok"):return self.outcome(False,"CURRENT_STATE_UNKNOWN")
        start=current.get("state_id")
        if start==goal_state:return self.outcome(True,"ALREADY_AT_GOAL")
        plan=maps.plan(memory,start,goal_state,execution_only=True)
        if not plan.get("ok") or not plan.get("route"):return self.outcome(False,"NO_VERIFIED_ROUTE",current_state=start)
        done=0
        for edge in plan["route"]:
            step=await self.invoke("map_step",package_id=self.package,**{k:edge[k] for k in ("from","action","to")})
            if not step.get("ok"):return self.outcome(False,"MAP_STEP_STOPPED",completed_steps=done)
            done+=1
        return self.outcome(True,"STRUCTURAL_GOAL_VERIFIED",completed_steps=done)

def stats(c,agent,pkg):
    return {v:{"good":g,"bad":b} for v,g,b in c.execute("SELECT variant,good,bad FROM learning.adaptive_routes WHERE agent=? AND package=?",(agent,pkg))}
def record(c,agent,pkg,variant,ok):
    if pkg!=TELEGRAM or variant not in VARIANTS or type(ok) is not bool:return False
    now=time.time()
    if not c.execute("SELECT 1 FROM task_sessions WHERE agent=? AND expires>?",(agent,now)).fetchone():return False
    c.execute("INSERT INTO learning.adaptive_routes VALUES(?,?,?,?,?,?) ON CONFLICT(agent,package,variant) DO UPDATE SET good=min(100000,good+excluded.good),bad=min(100000,bad+excluded.bad),stamp=excluded.stamp",(agent,pkg,variant,int(ok),int(not ok),now))
    return True
