"""Opt-in structural app memory. No screen text history or notifications."""
import json,re,time,difflib,hashlib,unicodedata
LABELS=set("""back|close|cancel|search|search for country or city|settings|menu|more options|customize and control google chrome|new tab|open the home page|clear|delete|equals|plus|minus|multiply|divide|percent|calculator|converter|finance|world clock|alarm|stopwatch|timer|add clock|reset|start|pause|resume|stop|next|previous|home|refresh|reload|edit|done|ok|save|select|filter|sort|view|list|grid|editable field|جستجو|جست‌وجو|بازگشت|بستن|لغو|تنظیمات|منو|تایمر|شروع|توقف|ساعت|ماشین حساب""".split("|"))|set("0123456789")
STATES={"focused","selected","editable","clickable","scrollable","checked","unchecked","disabled"}
def init(c):
    c.execute("CREATE TABLE IF NOT EXISTS atlas_consent(agent TEXT PRIMARY KEY,task TEXT,stream TEXT,package TEXT)")
    c.execute("CREATE TABLE IF NOT EXISTS atlas_states(agent TEXT,package TEXT,id TEXT,shape TEXT,seen INTEGER,stamp REAL,PRIMARY KEY(agent,package,id))")
    c.execute("CREATE TABLE IF NOT EXISTS atlas_edges(agent TEXT,package TEXT,src TEXT,dst TEXT,label TEXT,path TEXT,seen INTEGER,stamp REAL,PRIMARY KEY(agent,package,src,dst,label,path))")
    now=time.time()
    c.execute("DELETE FROM atlas_consent WHERE NOT EXISTS(SELECT 1 FROM live_ui l WHERE l.agent=atlas_consent.agent AND l.id=atlas_consent.stream AND l.expires>?)",(now,))
    c.execute("DELETE FROM atlas_states WHERE stamp<?",(now-86400,))
    c.execute("DELETE FROM atlas_edges WHERE stamp<? OR NOT EXISTS(SELECT 1 FROM atlas_states s WHERE s.agent=atlas_edges.agent AND s.package=atlas_edges.package AND s.id=atlas_edges.src) OR NOT EXISTS(SELECT 1 FROM atlas_states s WHERE s.agent=atlas_edges.agent AND s.package=atlas_edges.package AND s.id=atlas_edges.dst)",(now-86400,))
def path(p):
    if not isinstance(p,list) or len(p)>36 or any(type(x) is not int or not 0<=x<=10000 for x in p):raise ValueError("invalid path")
    return p
def state_id(s):
    if not isinstance(s,str) or not re.fullmatch(r"[a-f0-9]{32}",s):raise ValueError("invalid id")
    return s
def normalize_node(n):
    if not isinstance(n,dict):raise ValueError("invalid node")
    role=n.get("role","custom")
    if not isinstance(role,str) or not re.fullmatch(r"(?:(?:android|androidx)\.[A-Za-z0-9_.$]{1,90}|custom)",role):role="custom"
    resource=n.get("resource_key","")
    if not isinstance(resource,str) or not re.fullmatch(r"[a-f0-9]{32}",resource):resource=""
    label=n.get("label","")
    if not isinstance(label,str) or label not in LABELS:label=""
    states=n.get("states",[])
    if not isinstance(states,list):raise ValueError("invalid states")
    states=[x for x in states if isinstance(x,str) and x in STATES]
    if "editable" in states:label=""
    return {"path":path(n["path"]),"role":role,"resource_key":resource,"label":label,"states":states}
def learn(c,agent,package,update):
    if not isinstance(update,dict):return
    s=update.get("state")
    if not isinstance(s,dict) or s.get("package_id")!=package:return
    nodes=s.get("nodes")
    if not isinstance(nodes,list) or not 1<=len(nodes)<=96:raise ValueError("invalid tree")
    sid=state_id(s.get("state_id"))
    shape={"nodes":[normalize_node(n) for n in nodes],"truncated":bool(s.get("truncated"))}
    raw=json.dumps(shape,ensure_ascii=False,separators=(",",":"))
    if len(raw)>60000:raise ValueError("tree too large")
    previous=c.execute("SELECT shape,seen FROM atlas_states WHERE agent=? AND package=? AND id=?",(agent,package,sid)).fetchone()
    if previous and previous[0]!=raw:raise ValueError("state identity mismatch")
    now=time.time()
    seen=max(1,min(100000,int(s.get("seen",1))))
    c.execute("INSERT INTO atlas_states VALUES(?,?,?,?,?,?) ON CONFLICT(agent,package,id) DO UPDATE SET seen=max(seen,excluded.seen),stamp=excluded.stamp",(agent,package,sid,raw,seen,now))
    edge=update.get("transition")
    if isinstance(edge,dict) and edge.get("kind")=="observed_after_click" and edge.get("to")==sid:
        src=state_id(edge.get("from"))
        label=edge.get("label","")
        if not isinstance(label,str) or label not in LABELS:label=""
        p=json.dumps(path(edge.get("path")),separators=(",",":"))
        if src!=sid and c.execute("SELECT 1 FROM atlas_states WHERE agent=? AND package=? AND id=?",(agent,package,src)).fetchone():
            c.execute("INSERT INTO atlas_edges VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(agent,package,src,dst,label,path) DO UPDATE SET stamp=excluded.stamp",(agent,package,src,sid,label,p,1,now))
    c.execute("DELETE FROM atlas_states WHERE agent=? AND package=? AND id NOT IN (SELECT id FROM atlas_states WHERE agent=? AND package=? ORDER BY stamp DESC LIMIT 16)",(agent,package,agent,package))
    c.execute("DELETE FROM atlas_states WHERE agent=? AND package NOT IN(SELECT package FROM atlas_states WHERE agent=? GROUP BY package ORDER BY max(stamp) DESC LIMIT 12)",(agent,agent))
    c.execute("DELETE FROM atlas_edges WHERE agent=? AND rowid NOT IN(SELECT rowid FROM atlas_edges WHERE agent=? ORDER BY stamp DESC LIMIT 128)",(agent,agent))
def read(c,agent,package,limit=8):
    rows=c.execute("SELECT id,shape,seen,stamp FROM atlas_states WHERE agent=? AND package=? ORDER BY stamp DESC LIMIT ?",(agent,package,limit)).fetchall()
    ids={row[0] for row in rows}
    states=[{"state_id":id,**json.loads(shape),"seen":seen,"age_seconds":round(max(0,time.time()-stamp))} for id,shape,seen,stamp in rows]
    edges=[{"from":a,"to":b,"label":label,"path":json.loads(p),"kind":"observed_after_click"} for a,b,label,p in c.execute("SELECT src,dst,label,path FROM atlas_edges WHERE agent=? AND package=? ORDER BY stamp DESC",(agent,package)).fetchall() if a in ids and b in ids]
    return {"ok":True,"package_id":package,"states":states,"edges":edges,"historical_only":True,"ttl_seconds":86400}
def clear(c,agent,package=""):
    if package:
        for table in ("atlas_states","atlas_edges","atlas_consent"):c.execute("DELETE FROM "+table+" WHERE agent=? AND package=?",(agent,package))
    else:
        for table in ("atlas_states","atlas_edges","atlas_consent"):c.execute("DELETE FROM "+table+" WHERE agent=?",(agent,))
def norm(s):
    return " ".join(unicodedata.normalize("NFKC",s).casefold().replace("ي","ی").replace("ك","ک").replace("\u200c"," ").split())
ALIASES={"جستجو":"search","جست وجو":"search","بازگشت":"back","تنظیمات":"settings","بستن":"close","ساعت جهانی":"world clock","کرنومتر":"stopwatch","تایمر":"timer","پاک کردن":"clear","جمع":"plus","مساوی":"equals","منو":"menu","شروع":"start","توقف":"stop"}
def suggest(frame,query,limit):
    if frame.get("state")!="ready":return {"ok":False,"error":"Live frame is not ready"}
    q=norm(query);q=ALIASES.get(q,q)
    scored=[]
    for e in frame.get("elements",[]):
        if not e.get("selectable"):continue
        n=norm(e.get("name",""));n=ALIASES.get(n,n)
        if not n:continue
        score=1.0 if n==q else max(.85 if q in n and len(q)>2 else 0,difflib.SequenceMatcher(None,q,n).ratio())
        if score>=.5:scored.append({"element_id":e["id"],"name":e["name"],"role":e["role"],"score":round(score,3)})
    scored.sort(key=lambda e:-e["score"])
    return {"ok":True,"stream_id":frame["stream_id"],"revision":frame["revision"],"candidates":scored[:limit],"suggestions_only":True,"ambiguous":len(scored)>1 and scored[0]["score"]-scored[1]["score"]<.08}
