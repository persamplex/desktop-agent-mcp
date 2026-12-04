"""Bounded historical app-map routing, never a click authority."""
import heapq,math,re
REPLAY={"customize and control google chrome","new tab","open the home page","back","close","menu","more options","alarm","timer","stopwatch","world clock","calculator","converter","finance","navigation menu","open navigation drawer","close navigation drawer"}
def valid_package_id(p):
    return isinstance(p,str) and len(p)<=255 and bool(re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)+",p))

def valid_id(s):return isinstance(s,str) and bool(re.fullmatch(r"[a-f0-9]{32}",s))
def plan(data,start,goal,execution_only=False):
    states={s["id"]:s for s in data.get("states",[]) if isinstance(s,dict) and valid_id(s.get("id"))}
    if start not in states or goal not in states:return {"ok":False,"error":"Unknown structural state"}
    if start==goal:return {"ok":True,"route":[],"alternatives":[{"route":[],"confidence":1.0}],"historical_only":True}
    graph={}
    raw=data.get("edges",[])[:64]
    for e in raw:
        if not isinstance(e,dict) or not all(valid_id(e.get(k)) for k in ("from","to","action")):continue
        src,dst=e["from"],e["to"]
        if src not in states or dst not in states or src==dst:continue
        node=next((n for n in states[src].get("nodes",[]) if n.get("id")==e["action"] and n.get("clickable")),None)
        if not node:continue
        n=max(0,int(e.get("observations",0)));v=max(0,int(e.get("verified",0)));bad=max(0,int(e.get("failed",0)))
        if n+v<1:continue
        competing=any(o.get("from")==src and o.get("action")==e["action"] and o.get("to")!=dst and int(o.get("observations",0))>0 for o in raw if isinstance(o,dict))
        candidate=node.get("advisory_only",False) or node.get("kind")=="inferred_row" or states[src].get("partial",False) or states[dst].get("partial",False) or n+v<2 or not node.get("stable") or not states[dst].get("stable") or bad>v or competing or node.get("label") not in REPLAY
        if execution_only and candidate:continue
        confidence=max(.01,min(.99,float(e.get("confidence",.5))))
        row={"from":src,"to":dst,"action":e["action"],"label":node.get("label",""),"confidence":round(confidence,3),"candidate":candidate,"observations":n,"verified":v,"failed":bad}
        graph.setdefault(src,[]).append(row)
    q=[(0.,0,start,[],{start},1.)];serial=0;expanded=0;routes=[]
    while q and expanded<1024 and len(routes)<3:
        cost,_,state,route,visited,confidence=heapq.heappop(q);expanded+=1
        if state==goal:
            routes.append({"route":route,"confidence":round(confidence,3),"cost":round(cost,3),"requires_validation":any(e["candidate"] for e in route)});continue
        if len(route)>=4:continue
        for e in graph.get(state,[]):
            if e["to"] in visited or serial>=4096:continue
            serial+=1
            heapq.heappush(q,(cost+1-math.log(e["confidence"])+(2 if e["candidate"] else 0),serial,e["to"],route+[e],visited|{e["to"]},confidence*e["confidence"]))
    if not routes:return {"ok":False,"error":"No sufficiently observed bounded structural route","expanded_states":expanded,"historical_only":True}
    return {"ok":True,**routes[0],"alternatives":routes,"expanded_states":expanded,"historical_only":True,"confidence_is_heuristic":True}
