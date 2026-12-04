"""Read-only, bounded task preflight. Historical evidence is not click authority."""
import app_map_planner as maps

REPLAY_PACKAGES = frozenset({"com.android.chrome","com.chrome.beta","com.chrome.dev",
    "com.chrome.canary","com.android.deskclock","com.google.android.deskclock","com.miui.calculator"})

def summarize(package_id, data, start_state="", goal_state=""):
    result={"package_id":package_id,"historical_only":True,"actions_dispatched":0,
            "strategy":"manual_observe","states":[],"transitions":[],
            "fallback":"Inspect fresh foreground; after any accepted or uncertain action, never retry blindly.",
            "agent_must_choose":True}
    if not data.get("ok"):
        result["memory_available"]=False
        result["memory_error_code"]=data.get("error_code","MAP_UNAVAILABLE")
        return result
    result["memory_available"]=True
    states={s["id"]:s for s in data.get("states",[])[:20]
            if isinstance(s,dict) and maps.valid_id(s.get("id"))}
    for sid,s in sorted(states.items(),key=lambda item:(bool(item[1].get("stable")),item[1].get("visits",0)),reverse=True):
        nodes=[{"id":n["id"],"label":n["label"],"stable":bool(n.get("stable")),
                "advisory_only":bool(n.get("advisory_only")),"selected":bool(n.get("selected"))}
               for n in s.get("nodes",[])[:48] if isinstance(n,dict) and maps.valid_id(n.get("id"))
               and n.get("clickable") and isinstance(n.get("label"),str) and 0<len(n["label"])<=100]
        result["states"].append({"id":sid,"stable":bool(s.get("stable")),"partial":bool(s.get("partial")),
                                 "visits":s.get("visits",0),"controls":nodes})
    for e in data.get("edges",[])[:64]:
        if not isinstance(e,dict) or not all(maps.valid_id(e.get(k)) for k in ("from","to","action")):continue
        if e["from"] not in states or e["to"] not in states:continue
        result["transitions"].append({k:e.get(k) for k in ("from","to","action","observations","verified","failed","confidence","candidate")})
    if any(s["controls"] for s in result["states"]):
        result["strategy"]="inspect_then_reflex"
    if start_state and goal_state:
        plan=maps.plan(data,start_state,goal_state)
        result["historical_plan"]=plan
        if package_id in REPLAY_PACKAGES and start_state!=goal_state:
            executable=maps.plan(data,start_state,goal_state,execution_only=True)
            if executable.get("ok") and executable.get("route"):
                result["strategy"]="guarded_map_candidate"
                result["guarded_plan"]=executable
    return result
