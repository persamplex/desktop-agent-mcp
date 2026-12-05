"""Shared, privacy-minimal strategy feedback. Does not execute actions."""
import time

KINDS={"chat","browser","map","skill","reflex","desktop"}
STRATEGIES={"reflex","fresh_ref","strict_browser","observe_first","guarded_map","verified_recipe","guarded_chain","native"}
BLOCKS={"address_mismatch","address_not_visible","expected_marker_missing","no_visible_text","web_root_not_visible"}

def classify(result):
    if result.get("ok") is True:
        return "verified" if result.get("variant_ok") is not False else "recovered"
    if result.get("partial_page",{}).get("last_block") in BLOCKS:
        return "verification_failed"
    if result.get("error_code") in {"SCREEN_OFF","DEVICE_LOCKED","TASK_REQUIRED","CONTROL_UNAVAILABLE","CLIENT_UPGRADE_REQUIRED","ACCESSIBILITY_DISABLED","MAP_SHARING_DISABLED"}:
        return "blocked"
    if result.get("state")=="timeout" or result.get("error_code")=="ACTION_TIMEOUT":
        return "uncertain"
    if any(row.get("action_accepted") and not row.get("verified") for row in result.get("results",[]) if isinstance(row,dict)):
        return "uncertain"
    if result.get("reason") in {"MAP_UNAVAILABLE","CHAT_AMBIGUOUS","CHAT_NOT_FOUND","NO_VERIFIED_ROUTE","CURRENT_STATE_UNKNOWN","STRUCTURAL_REPLAY_UNAVAILABLE","SEARCH_NOT_LEARNED","SEARCH_CONTEXT_UNKNOWN","SEARCH_AMBIGUOUS_OR_MISSING","GOAL_LABEL_AMBIGUOUS_OR_MISSING"}:
        return "blocked"
    return "failed"

def annotate(result):
    kind=classify(result)
    return {"status":kind,"needs_agent":kind not in {"verified","recovered"},
            "next_action":"complete" if kind in {"verified","recovered"} else "observe_fresh_state",
            "retry_dispatched_action":False}

def choose(rows,variants):
    def score(v):
        r=rows.get(v,{})
        return ((2+r.get("good",0))/(4+r.get("good",0)+r.get("bad",0)),-r.get("mean_ms",0),-variants.index(v))
    return max(variants,key=score)

def init(c):
    c.execute("CREATE TABLE IF NOT EXISTS learning.execution_feedback(agent TEXT,package TEXT,kind TEXT,strategy TEXT,good INTEGER,bad INTEGER,blocked INTEGER,uncertain INTEGER,recovered INTEGER,mean_ms REAL,last_status TEXT,stamp REAL,PRIMARY KEY(agent,package,kind,strategy))")
    c.execute("DELETE FROM learning.execution_feedback WHERE stamp<?",(time.time()-30*86400,))

def history(c,agent,pkg,kind):
    return {s:{"good":g,"bad":b,"blocked":bl,"uncertain":u,"recovered":r,"mean_ms":round(ms,1),"last_status":status}
        for s,g,b,bl,u,r,ms,status in c.execute("SELECT strategy,good,bad,blocked,uncertain,recovered,mean_ms,last_status FROM learning.execution_feedback WHERE agent=? AND package=? AND kind=?",(agent,pkg,kind))}

def record(c,agent,pkg,kind,strategy,result,elapsed,consented=False):
    if not consented or kind not in KINDS or strategy not in STRATEGIES:return False
    if not isinstance(pkg,str) or not 1<=len(pkg)<=255:return False
    now=time.time()
    if not c.execute("SELECT 1 FROM task_sessions WHERE agent=? AND expires>?",(agent,now)).fetchone():return False
    status=classify(result)
    counts=(int(status=="verified"),int(status in {"failed","verification_failed","recovered"}),int(status=="blocked"),int(status=="uncertain"),int(status=="recovered"))
    c.execute("INSERT INTO learning.execution_feedback VALUES(?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(agent,package,kind,strategy) DO UPDATE SET good=min(100000,good+excluded.good),bad=min(100000,bad+excluded.bad),blocked=min(100000,blocked+excluded.blocked),uncertain=min(100000,uncertain+excluded.uncertain),recovered=min(100000,recovered+excluded.recovered),mean_ms=.8*mean_ms+.2*excluded.mean_ms,last_status=excluded.last_status,stamp=excluded.stamp",(agent,pkg,kind,strategy,*counts,max(1,min(30000,elapsed)),status,now))
    c.execute("DELETE FROM learning.execution_feedback WHERE agent=? AND rowid NOT IN(SELECT rowid FROM learning.execution_feedback WHERE agent=? ORDER BY stamp DESC LIMIT 256)",(agent,agent))
    return True
