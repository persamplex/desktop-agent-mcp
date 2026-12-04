import json,time,sqlite3,secrets,socket,re,os
import ui_atlas
from contextlib import contextmanager
TIMEOUT=10
WAKE_PATH='/dev/shm/desktop-hub-wake.sock'
def wake(agent):
    # The supervisor and hub share the container IPC filesystem. Failure to
    # notify is harmless: the normal heartbeat remains a bounded fallback.
    try:
        with socket.socket(socket.AF_UNIX,socket.SOCK_DGRAM) as sock:
            sock.setblocking(False)
            sock.sendto(agent.encode('ascii'),WAKE_PATH)
    except (OSError,UnicodeError):
        pass
@contextmanager
def db():
    conn=sqlite3.connect('/dev/shm/desktop-hub-actions.sqlite3',timeout=1,isolation_level=None)
    try:
        conn.execute('ATTACH DATABASE ? AS learning',(os.getenv('HUB_LEARNING_DB','/data/ui-learning.sqlite3'),))
        conn.execute('PRAGMA learning.secure_delete=ON')
        conn.execute('PRAGMA secure_delete=ON')
        conn.execute('BEGIN IMMEDIATE')
        conn.execute('CREATE TABLE IF NOT EXISTS jobs(id TEXT PRIMARY KEY, agent TEXT, created REAL, state TEXT, operation TEXT, args TEXT, result TEXT)')
        conn.execute('CREATE TABLE IF NOT EXISTS batches(id TEXT PRIMARY KEY, agent TEXT, created REAL, state TEXT, steps TEXT, idx INTEGER, attempt INTEGER, results TEXT, inflight TEXT, notice INTEGER DEFAULT 0)')
        conn.execute('CREATE TABLE IF NOT EXISTS notices(agent TEXT PRIMARY KEY, created REAL, text TEXT)')
        conn.execute("CREATE TABLE IF NOT EXISTS task_sessions (agent TEXT PRIMARY KEY, id TEXT NOT NULL, label TEXT NOT NULL, expires REAL NOT NULL, last_display REAL NOT NULL)")
        conn.execute("CREATE TABLE IF NOT EXISTS trace_events (seq INTEGER PRIMARY KEY AUTOINCREMENT, agent TEXT NOT NULL, task TEXT NOT NULL, job TEXT NOT NULL, event TEXT NOT NULL, operation TEXT NOT NULL, stamp REAL NOT NULL, mono REAL NOT NULL, metrics TEXT NOT NULL)")
        conn.execute("CREATE TABLE IF NOT EXISTS live_ui (agent TEXT PRIMARY KEY, task TEXT NOT NULL, id TEXT NOT NULL, package TEXT NOT NULL, expires REAL NOT NULL, received REAL NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT -1, frame TEXT NOT NULL DEFAULT '', delta TEXT NOT NULL DEFAULT '')")
        ui_atlas.init(conn)
        now=time.time()
        conn.execute("DELETE FROM live_ui WHERE expires<=? OR NOT EXISTS (SELECT 1 FROM task_sessions t WHERE t.agent=live_ui.agent AND t.id=live_ui.task AND t.expires>?)",(now,now))
        conn.execute("UPDATE live_ui SET frame='',delta='',revision=-1,received=0 WHERE received>0 AND received<?",(now-2.5,))
        conn.execute("DELETE FROM jobs WHERE created<?",(now-30,))
        conn.execute("DELETE FROM batches WHERE created<?",(now-30,))
        conn.execute("DELETE FROM notices WHERE created<?",(now-10,))
        yield conn
        conn.commit()
    except BaseException:
        conn.rollback()
        raise
    finally:
        conn.close()
def trace(c,agent,event,job='',op='',metrics=None):
    task=c.execute('SELECT id FROM task_sessions WHERE agent=?',(agent,)).fetchone()
    tid=task[0] if task else ''
    stamp=time.time(); mono=time.monotonic()
    fields=dict(metrics or {})
    if event=='enqueue' and tid:
        previous=c.execute("SELECT mono FROM trace_events WHERE agent=? AND task=? AND event IN ('task_start','return') ORDER BY seq DESC LIMIT 1",(agent,tid)).fetchone()
        if previous: fields['between_calls_ms']=round(max(0,mono-previous[0])*1000,1)
    c.execute('INSERT INTO trace_events(agent,task,job,event,operation,stamp,mono,metrics) VALUES(?,?,?,?,?,?,?,?)',(agent,tid,job,event,op,stamp,mono,json.dumps(fields)))
    c.execute("DELETE FROM trace_events WHERE stamp<? OR seq<= (SELECT MAX(seq)-2000 FROM trace_events)",(stamp-86400,))
def trace_read(agent,limit=60):
    with db() as c:
        rows=c.execute("SELECT task,job,event,operation,stamp,mono,metrics FROM trace_events WHERE agent=? ORDER BY seq DESC LIMIT ?",(agent,limit)).fetchall()
        return [dict(task_id=r[0],job_id=r[1],event=r[2],operation=r[3],timestamp=r[4],monotonic_ms=round(r[5]*1000,1),**json.loads(r[6])) for r in reversed(rows)]
def numeric_metrics(source,keys):
    if not isinstance(source,dict): return {}
    return {k:round(source[k],2) for k in keys if type(source.get(k)) in (int,float) and -1<=source[k]<=120000}
def trace_result(actual):
    out={'ok':bool(actual.get('ok'))}
    out.update(numeric_metrics(actual.get('device_timing'),('total_ms','ui_queue_ms','event_wakes')))
    out.update(numeric_metrics(actual.get('link_timing'),('estimated_rtt_ms',)))
    if isinstance(actual.get('results'),list):
        out['steps']=[numeric_metrics(r.get('timing'),('search_and_action_ms','attempts','verify_ms','ref_resolutions')) for r in actual['results'][:8] if isinstance(r,dict)]
    if isinstance(actual.get('failed_step'),dict):
        failed=actual['failed_step']
        out['failed_step']={**numeric_metrics(failed,('step',)),
            'action_dispatched':bool(failed.get('action_dispatched')),
            **numeric_metrics(failed.get('timing'),('elapsed_ms','attempts','ref_resolutions'))}
    return out
def notice(c,agent,label):
    c.execute('INSERT OR REPLACE INTO notices VALUES(?,?,?)',(agent,time.time(),label))
def result_caption(op,result):
    labels={'mouse':'Mouse moved' if result.get('action')=='move' else 'Mouse input sent','keyboard':'Text entered','launch':'App launch requested','screen_info':'Window inspected','wait_window':'Window found','screenshot':'Screenshot captured','native_snapshot':'UI inspected','native_click':'Element clicked','native_type':'Text entered','native_focus':'Element focused','native_select':'Element selected','native_select_all':'Text selected','native_windows':'Windows listed','native_status':'Native engine checked','file_read':'File read','file_edit':'File saved'}
    if op=='terminal_command':
        if result.get('permission_revoked'): return 'CMD permission revoked'
        if result.get('timed_out'): return 'CMD timed out'
        return 'CMD finished' if result.get('ok') else 'CMD failed'
    if op=='terminal_open': return 'Terminal launch requested' if result.get('ok') else 'Terminal launch failed'
    if not result.get('ok'):
        failures={'native_click':'Click failed','native_type':'Typing failed','native_snapshot':'Inspect failed','file_read':'File read failed','file_edit':'File edit failed','wait_window':'Window not found','mouse':'Mouse action stopped','keyboard':'Typing stopped','launch':'Launch failed'}
        return failures.get(op,'Step failed')
    if op=='file_read' and 'entries' in result: return 'Folder listed'
    if op=='file_read' and 'bytes_read' not in result: return 'File details checked'
    if op in ('native_click','native_type','native_focus','native_select','native_select_all') and isinstance(result.get('inspection'),dict):
        if result['inspection'].get('ok'): return labels[op]+' - UI checked'
    return labels.get(op,'Step verified')

def finish(c,bid,agent,state,results):
    c.execute("UPDATE batches SET state=?,results=?,steps='[]',inflight=NULL WHERE id=?",(state,json.dumps(results),bid))
    if state in ('done','failed') and results:
        last=results[-1]
        text=result_caption(last.get('operation',''),last)
        if state=='failed' and last.get('ok'): text='Batch stopped'
    else:
        text={'done':'Steps finished','failed':'Batch stopped','timeout':'Task timed out','disabled':'Control disabled'}.get(state,'Batch stopped')
    notice(c,agent,text)
def expire(c):
    now=time.time()
    for aid, in c.execute("SELECT agent FROM task_sessions WHERE expires<=?",(now,)).fetchall():
        c.execute('DELETE FROM task_sessions WHERE agent=?',(aid,))
        notice(c,aid,'Task lease expired')
    for jid,aid in c.execute("SELECT id,agent FROM jobs WHERE state IN ('queued','delivered') AND created<=?",(now-TIMEOUT,)).fetchall():
        c.execute("UPDATE jobs SET state='timeout',args='{}' WHERE id=?",(jid,))
        notice(c,aid,'Action timed out')
    for bid,aid,raw in c.execute("SELECT id,agent,results FROM batches WHERE state='running' AND created<=?",(now-TIMEOUT,)).fetchall():
        finish(c,bid,aid,'timeout',json.loads(raw))
def busy(c,agent):
    return c.execute("SELECT 1 FROM jobs WHERE agent=? AND state IN ('queued','delivered') UNION SELECT 1 FROM batches WHERE agent=? AND state='running'",(agent,agent)).fetchone()
def task_begin(agent,label,lease=120):
    with db() as c:
        expire(c)
        if busy(c,agent): return {'ok':False,'error':'Device busy'}
        if c.execute('SELECT 1 FROM task_sessions WHERE agent=?',(agent,)).fetchone():
            return {'ok':False,'error':'A task is already active; update or end that task first'}
        tid=secrets.token_hex(12)
        c.execute('INSERT INTO task_sessions VALUES(?,?,?,?,?)',(agent,tid,label[:65] or 'Thinking...',time.time()+lease,0))
        trace(c,agent,'task_start')
        c.execute('DELETE FROM notices WHERE agent=?',(agent,))
        return {'ok':True,'task_id':tid,'state':'active','lease_seconds':lease}

def task_update(agent,tid,label=None,lease=120):
    with db() as c:
        expire(c)
        row=c.execute('SELECT label FROM task_sessions WHERE agent=? AND id=?',(agent,tid)).fetchone()
        if not row: return {'ok':False,'error':'Unknown or expired task'}
        c.execute('UPDATE task_sessions SET label=?,expires=?,last_display=0 WHERE agent=? AND id=?',((label[:65] or 'Thinking...') if label is not None else row[0],time.time()+lease,agent,tid))
        return {'ok':True,'task_id':tid,'state':'active','lease_seconds':lease}

def task_end(agent,tid,outcome):
    with db() as c:
        expire(c)
        if not c.execute('SELECT 1 FROM task_sessions WHERE agent=? AND id=?',(agent,tid)).fetchone():
            return {'ok':False,'error':'Unknown or expired task'}
        if busy(c,agent): return {'ok':False,'error':'A command is still in flight; wait for its bounded result before ending'}
        trace(c,agent,'task_end',metrics={'outcome':outcome})
        c.execute('DELETE FROM task_sessions WHERE agent=? AND id=?',(agent,tid))
        c.execute('DELETE FROM live_ui WHERE agent=?',(agent,))
        notice(c,agent,{'done':'Task complete','failed':'Task stopped','cancelled':'Task cancelled'}[outcome])
        return {'ok':True,'task_id':tid,'state':outcome}

def task_state(agent):
    with db() as c:
        expire(c)
        r=c.execute('SELECT id,label,expires FROM task_sessions WHERE agent=?',(agent,)).fetchone()
        return {'state':'active','task_id':r[0],'label':r[1],'remaining_seconds':max(0,round(r[2]-time.time()))} if r else {'state':'idle'}

class TaskRequired(ValueError):
    pass

def renew_required_task(c,agent):
    deadline=time.time()+120
    if not c.execute("UPDATE task_sessions SET expires=? WHERE agent=?",(deadline,agent)).rowcount:
        raise TaskRequired("Start a task with agent_task_start before using control tools.")

def enqueue(agent,op,args,*,require_task=False):
    with db() as c:
        expire(c)
        if busy(c,agent): raise ValueError('Device busy')
        if require_task: renew_required_task(c,agent)
        jid=secrets.token_hex(12)
        c.execute('INSERT INTO jobs VALUES(?,?,?,?,?,?,?)',(jid,agent,time.time(),'queued',op,json.dumps(args),None))
        trace(c,agent,'enqueue',jid,op)
    wake(agent)
    return jid
def enqueue_batch(agent,steps,*,require_task=False):
    with db() as c:
        expire(c)
        if busy(c,agent): raise ValueError('Device busy')
        if require_task: renew_required_task(c,agent)
        bid=secrets.token_hex(12)
        c.execute("INSERT INTO batches(id,agent,created,state,steps,idx,attempt,results,inflight) VALUES(?,?,?,'running',?,0,0,'[]',NULL)",(bid,agent,time.time(),json.dumps(steps)))
    wake(agent)
    return bid
def clean_result(result):
    if not isinstance(result,dict): return {'ok':False,'error':'Invalid client result'}
    if len(json.dumps(result))>850000: return {'ok':False,'error':'Result exceeds size limit'}
    return result

# Task-scoped latest frame only, stored in the volatile IPC database.
def live_start(agent,tid,package,seconds=60,learn=False):
    with db() as c:
        expire(c)
        task=c.execute("SELECT id,expires FROM task_sessions WHERE agent=?",(agent,)).fetchone()
        if not task or task[0]!=tid or task[1]<=time.time():
            return {"ok":False,"error":"An active matching task is required"}
        sid=secrets.token_hex(12)
        c.execute("INSERT OR REPLACE INTO live_ui(agent,task,id,package,expires) VALUES(?,?,?,?,?)",
                  (agent,tid,sid,package,min(task[1],time.time()+seconds)))
        c.execute("DELETE FROM atlas_consent WHERE agent=?",(agent,))
        if learn:c.execute("INSERT INTO atlas_consent VALUES(?,?,?,?)",(agent,tid,sid,package))
    wake(agent)
    return {"ok":True,"stream_id":sid,"package_id":package,"expires_in_seconds":seconds}

def live_stop(agent,tid,sid):
    with db() as c:
        n=c.execute("DELETE FROM live_ui WHERE agent=? AND task=? AND id=?",(agent,tid,sid)).rowcount
    wake(agent)
    return {"ok":bool(n),"state":"stopped" if n else "not_active"}

def live_disconnect(agent):
    with db() as c:
        c.execute("DELETE FROM live_ui WHERE agent=?",(agent,))
        c.execute("DELETE FROM atlas_consent WHERE agent=?",(agent,))

def live_elements(rows):
    if not isinstance(rows,list) or len(rows)>64: raise ValueError("invalid elements")
    out={}
    for e in rows:
        if not isinstance(e,dict): raise ValueError("invalid element")
        key=e.get("id")
        if not isinstance(key,str) or not re.fullmatch(r"[a-f0-9]{32}",key) or key in out:
            raise ValueError("invalid element id")
        name,role=e.get("name"),e.get("role")
        states,bounds=e.get("states"),e.get("bounds")
        if not isinstance(name,str) or len(name)>160 or not isinstance(role,str) or len(role)>100:
            raise ValueError("invalid label")
        if not isinstance(states,list) or len(states)>12 or any(x not in ("focused","selected","editable","clickable","scrollable","checked","unchecked","disabled") for x in states):
            raise ValueError("invalid states")
        if not isinstance(bounds,dict) or any(type(bounds.get(k)) is not int or abs(bounds[k])>100000 for k in ("x","y","width","height")):
            raise ValueError("invalid bounds")
        if bounds["width"]<=0 or bounds["height"]<=0: raise ValueError("invalid bounds")
        if "editable" in states: name="Editable field"
        out[key]={"id":key,"name":name,"role":role,"states":states,
                  "bounds":{k:bounds[k] for k in ("x","y","width","height")},
                  "selectable":bool(e.get("selectable") is True and "editable" not in states and "clickable" in states and name and "disabled" not in states)}
        score_key=e.get("score_key","")
        if isinstance(score_key,str) and re.fullmatch(r"[a-f0-9]{32}",score_key) and out[key]["selectable"] and name.strip().casefold() in ui_atlas.LABELS:
            out[key]["score_key"]=score_key
    return out

def live_apply(previous,update,package):
    if not isinstance(update,dict) or len(json.dumps(update,ensure_ascii=False))>80000: raise ValueError("invalid frame")
    state,revision,window,age=(update.get(k) for k in ("state","revision","window_id","capture_age_ms"))
    if state not in ("ready","changing","unavailable","out_of_scope") or type(revision) is not int or not 1<=revision<=2**53:
        raise ValueError("invalid state")
    if type(age) is not int or not 0<=age<=2500 or update.get("package_id")!=package:
        raise ValueError("invalid age or scope")
    if not isinstance(window,str) or len(window)>350 or (state=="ready" and not re.fullmatch(r"android:-?\d+:"+re.escape(package),window)):
        raise ValueError("invalid window")
    if previous and revision<previous["revision"]: raise ValueError("old revision")
    kind=update.get("kind")
    if kind=="full":
        elements=live_elements(update.get("elements"))
    elif kind=="delta":
        if not previous or update.get("base_revision")!=previous["revision"] or window!=previous["window_id"] or state!=previous["state"]:
            raise ValueError("baseline mismatch")
        elements=live_elements(previous["elements"])
        upsert=live_elements(update.get("upsert"))
        removed,order=update.get("removed"),update.get("order")
        if not isinstance(removed,list) or len(removed)>64 or not isinstance(order,list) or len(order)>64:
            raise ValueError("invalid delta")
        if any(not isinstance(x,str) or not re.fullmatch(r"[a-f0-9]{32}",x) for x in removed+order):
            raise ValueError("invalid delta ids")
        for key in removed: elements.pop(key,None)
        elements.update(upsert)
        if len(order)!=len(set(order)) or set(order)!=set(elements): raise ValueError("invalid order")
        elements={k:elements[k] for k in order}
    else: raise ValueError("invalid frame kind")
    if state!="ready":
        if elements: raise ValueError("unexpected out-of-scope data")
        window=""
    frame={"revision":revision,"state":state,"package_id":package,"window_id":window,
           "elements":list(elements.values()),"scan_truncated":bool(update.get("scan_truncated")),
           "nodes_scanned":max(0,min(1000,int(update.get("nodes_scanned",0)))),
           "scan_ms":max(0,min(2500,int(update.get("scan_ms",0))))}
    if previous and revision==previous["revision"] and any(frame[k]!=previous[k] for k in ("state","window_id","elements","scan_truncated")):
        raise ValueError("revision reused")
    old={e["id"]:e for e in previous["elements"]} if previous else {}
    delta={"base_revision":previous["revision"] if previous else None,"revision":revision,
           "added":[e for k,e in elements.items() if k not in old],
           "changed":[e for k,e in elements.items() if k in old and old[k]!=e],
           "removed":[k for k in old if k not in elements]}
    if state!="ready" or (previous and previous["window_id"]!=window):
        delta={"base_revision":None,"revision":revision,"reset":True}
    return frame,delta,age

def live_heartbeat(c,agent,msg,reply,task):
    reply.pop("live_ui",None)
    if not task or not msg.get("info",{}).get("android_live_v7"):
        c.execute("DELETE FROM live_ui WHERE agent=?",(agent,))
        return
    row=c.execute("SELECT task,id,package,expires,revision,frame FROM live_ui WHERE agent=?",(agent,)).fetchone()
    if not row or row[0]!=task[0] or row[3]<=time.time(): return
    tid,sid,package,expires,revision,raw=row
    update=msg.get("live_ui")
    # Never serve the pre-action frame once a job is dispatched.
    if busy(c,agent):
        if raw: c.execute("UPDATE live_ui SET received=0,revision=-1,frame='',delta='' WHERE agent=? AND id=?",(agent,sid))
        revision=-1
    elif isinstance(update,dict) and update.get("stream_id")==sid:
        try:
            frame,delta,age=live_apply(json.loads(raw) if raw else None,update,package)
            new_revision=frame["revision"]
            c.execute("UPDATE live_ui SET received=?,revision=?,frame=?,delta=CASE WHEN revision=? THEN delta ELSE ? END WHERE agent=? AND id=?",
                      (time.time()-age/1000,new_revision,json.dumps(frame,ensure_ascii=False),new_revision,json.dumps(delta,ensure_ascii=False),agent,sid))
            revision=new_revision
            if msg.get("info",{}).get("android_atlas_v8") and frame["state"]=="ready" and c.execute("SELECT 1 FROM atlas_consent WHERE agent=? AND task=? AND stream=? AND package=?",(agent,tid,sid,package)).fetchone():
                try: ui_atlas.learn(c,agent,package,update.get("atlas"))
                except (ValueError,TypeError,KeyError,OverflowError): pass
        except (ValueError,TypeError,KeyError,OverflowError):
            revision=-1
            c.execute("UPDATE live_ui SET received=0,revision=-1,frame='',delta='' WHERE agent=? AND id=?",(agent,sid))
    reply["live_ui"]={"id":sid,"package_id":package,"remaining_ms":max(0,int((min(expires,task[2])-time.time())*1000)),"revision":revision,
        "learn":bool(c.execute("SELECT 1 FROM atlas_consent WHERE agent=? AND task=? AND stream=? AND package=?",(agent,tid,sid,package)).fetchone())}

def live_read(agent,sid,since=None):
    with db() as c:
        expire(c)
        row=c.execute("SELECT id,package,expires,received,revision,frame,delta FROM live_ui WHERE agent=? AND id=?",(agent,sid)).fetchone()
        if not row: return {"ok":False,"error_code":"LIVE_NOT_ACTIVE","error":"Stream stopped or expired"}
        _,package,expires,received,revision,raw,delta=row
        meta={"ok":True,"stream_id":sid,"package_id":package,"revision":revision,
              "age_ms":max(0,round((time.time()-received)*1000)) if received else None}
        if busy(c,agent): return {**meta,"state":"busy","elements":[]}
        if not raw or time.time()-received>2.5: return {**meta,"state":"waiting","elements":[]}
        frame=json.loads(raw)
        if since==revision: return {**meta,"state":frame["state"],"unchanged":True}
        if since is not None and delta:
            d=json.loads(delta)
            if d.get("base_revision")==since and not d.get("reset"):
                return {**meta,"state":frame["state"],"window_id":frame["window_id"],
                        "scan_truncated":frame["scan_truncated"],"delta":d}
        return {**meta,**frame}

def heartbeat(agent,msg,reply):
    with db() as c:
        expire(c)
        if not msg.get('info',{}).get('remote_enabled'):
            c.execute("UPDATE jobs SET state='disabled',args='{}' WHERE agent=? AND state IN ('queued','delivered')",(agent,))
            for bid,raw in c.execute("SELECT id,results FROM batches WHERE agent=? AND state='running'",(agent,)).fetchall():
                finish(c,bid,agent,'disabled',json.loads(raw))
            c.execute('DELETE FROM notices WHERE agent=?',(agent,))
            c.execute('DELETE FROM task_sessions WHERE agent=?',(agent,))
            c.execute('DELETE FROM live_ui WHERE agent=?',(agent,))
            ui_atlas.clear(c,agent)
            return
        if not msg.get('info',{}).get('file_enabled'):
            c.execute("UPDATE jobs SET state='disabled',args='{}' WHERE agent=? AND operation IN ('file_read','file_edit') AND state IN ('queued','delivered')",(agent,))
        if not msg.get('info',{}).get('terminal_enabled'):
            c.execute("UPDATE jobs SET state='disabled',args='{}' WHERE agent=? AND operation IN ('terminal_open','terminal_command') AND state IN ('queued','delivered')",(agent,))
        task=c.execute('SELECT id,label,expires,last_display FROM task_sessions WHERE agent=?',(agent,)).fetchone()
        task_state_supported=bool(msg.get('info',{}).get('task_state_supported'))
        if task and task_state_supported:
            reply['task_session']={'id':task[0],'label':task[1],
                                   'remaining_ms':max(0,int((task[2]-time.time())*1000))}
        live_heartbeat(c,agent,msg,reply,task)
        result=msg.get('action_result')
        b=c.execute("SELECT id,created,steps,idx,attempt,results,inflight FROM batches WHERE agent=? AND state='running'",(agent,)).fetchone()
        if b:
            bid,created,steps,idx,attempt,results,inflight=b
            steps=json.loads(steps); results=json.loads(results)
            if isinstance(result,dict) and inflight and result.get('id')==inflight:
                actual=clean_result(result.get('result',{})); step=steps[idx]
                if step['operation']=='wait_window' and actual.get('ok'):
                    matched=step['args']['title_contains'].casefold() in actual.get('foreground','').casefold()
                    if not matched and attempt<step['args']['max_checks']:
                        inflight=None
                        c.execute('UPDATE batches SET inflight=NULL WHERE id=?',(bid,))
                    elif not matched:
                        results.append({'step':idx+1,'operation':step['operation'],'ok':False,'error':'Expected window did not appear','foreground':actual.get('foreground','')})
                        finish(c,bid,agent,'failed',results)
                        b=None
                    else:
                        results.append({'step':idx+1,'operation':step['operation'],**actual})
                        idx+=1; attempt=0; inflight=None
                else:
                    results.append({'step':idx+1,'operation':step['operation'],**actual})
                    if not actual.get('ok'):
                        finish(c,bid,agent,'failed',results); b=None
                    else:
                        idx+=1; attempt=0; inflight=None
                if b:
                    if idx==len(steps):
                        c.execute('UPDATE batches SET idx=? WHERE id=?',(idx,bid))
                        finish(c,bid,agent,'done',results); b=None
                    else: c.execute('UPDATE batches SET idx=?,attempt=?,results=?,inflight=? WHERE id=?',(idx,attempt,json.dumps(results),inflight,bid))
            if b and not inflight:
                step=steps[idx]
                op=step['operation']; args=dict(step['args'])
                if op=='mouse' and args.get('action')=='click' and not args.pop('standalone',False):
                    expected=args.pop('window_title','')
                    prev=results[-1] if results else {}
                    if prev.get('operation') not in ('screen_info','wait_window') or prev.get('foreground')!=expected:
                        results.append({'step':idx+1,'operation':op,'ok':False,'error':'Foreground guard failed; click not sent'})
                        finish(c,bid,agent,'failed',results); b=None
                if b:
                    if op=='wait_window': op='screen_info'; args={}
                    label=step.get('label') or {'mouse':'Mouse','keyboard':'Typing','screen_info':'Checking screen','screenshot':'Viewing screen','launch':'Opening app','wait_window':'Waiting for window','native_snapshot':'Reading UI','native_click':'Clicking element','native_type':'Typing into element','native_windows':'Listing windows'}[step['operation']]
                    args['label']=f'{idx+1}/{len(steps)} {label}'[:80]
                    remain=int((created+TIMEOUT-time.time())*1000)
                    if remain<350: finish(c,bid,agent,'timeout',results); b=None
                    else:
                        jid=secrets.token_hex(12)
                        c.execute('UPDATE batches SET inflight=?,attempt=? WHERE id=?',(jid,attempt+1,bid))
                        reply['remote_job']={'id':jid,'operation':op,'args':args,'remaining_ms':remain}
                        c.execute('DELETE FROM notices WHERE agent=?',(agent,))
            if b: return
        if isinstance(result,dict) and isinstance(result.get('id'),str):
            actual=clean_result(result.get('result',{}))
            previous=c.execute("SELECT operation FROM jobs WHERE id=? AND agent=? AND state='delivered'",(result['id'],agent)).fetchone()
            n=c.execute("UPDATE jobs SET state='done',result=?,args='{}' WHERE id=? AND agent=? AND state='delivered' AND created>?",(json.dumps(actual),result['id'],agent,time.time()-TIMEOUT)).rowcount
            if n and previous:
                trace(c,agent,'device_result',result['id'],previous[0],trace_result(actual))
                notice(c,agent,result_caption(previous[0],actual))
        row=c.execute("SELECT id,operation,args,created FROM jobs WHERE agent=? AND state='queued' ORDER BY created LIMIT 1",(agent,)).fetchone()
        if row:
            jid,op,args,created=row
            c.execute("UPDATE jobs SET state='delivered',args='{}' WHERE id=?",(jid,))
            trace(c,agent,'dispatch',jid,op,{'queue_ms':round(max(0,time.time()-created)*1000,1)})
            reply['remote_job']={'id':jid,'operation':op,'args':json.loads(args),'remaining_ms':max(0,int((created+TIMEOUT-time.time())*1000))}
            c.execute('DELETE FROM notices WHERE agent=?',(agent,))
        elif not reply.get('preview_job') and not reply.get('remote_job'):
            row=c.execute('SELECT text FROM notices WHERE agent=?',(agent,)).fetchone()
            text=None
            if row:
                c.execute('DELETE FROM notices WHERE agent=?',(agent,))
                text=row[0]
            elif task and not task_state_supported and time.time()-task[3]>=2.0 and not busy(c,agent):
                text=task[1]
            if text is not None:
                reply['preview_job']=secrets.token_hex(12)
                reply['activity']={'kind':'thinking','text':text,'remaining_ms':3200 if task else 2000}
                if task: c.execute('UPDATE task_sessions SET last_display=? WHERE agent=?',(time.time(),agent))
def poll(jid):
    with db() as c:
        expire(c)
        row=c.execute('SELECT state,result,agent,operation,created FROM jobs WHERE id=?',(jid,)).fetchone()
        if not row: return {'ok':False,'state':'timeout'}
        state,raw,agent,op,created=row
        if state=='done':
            trace(c,agent,'return',jid,op,{'elapsed_ms':round(max(0,time.time()-created)*1000,1)})
            c.execute('DELETE FROM jobs WHERE id=?',(jid,))
            return {'state':'done',**json.loads(raw or '{}'),'trace_id':jid}
        if state in ('timeout','disabled'):
            trace(c,agent,'return',jid,op,{'outcome':state,'elapsed_ms':round(max(0,time.time()-created)*1000,1)})
            c.execute('DELETE FROM jobs WHERE id=?',(jid,))
            return {'ok':False,'state':state,'trace_id':jid}
        return {'state':state}
def poll_batch(bid):
    with db() as c:
        expire(c)
        row=c.execute('SELECT state,results,idx FROM batches WHERE id=?',(bid,)).fetchone()
        if not row: return {'ok':False,'state':'timeout','results':[]}
        state,raw,idx=row
        if state!='running':
            c.execute('DELETE FROM batches WHERE id=?',(bid,))
            return {'ok':state=='done','state':state,'results':json.loads(raw),'completed_steps':idx}
        return {'state':state,'completed_steps':idx}
def cancel(jid):
    with db() as c:
        row=c.execute('SELECT agent,state FROM jobs WHERE id=?',(jid,)).fetchone()
        if row and row[1] in ('queued','delivered'): notice(c,row[0],'Action cancelled')
        c.execute("DELETE FROM jobs WHERE id=?",(jid,))
def cancel_batch(bid):
    with db() as c:
        row=c.execute('SELECT agent,state FROM batches WHERE id=?',(bid,)).fetchone()
        if row and row[1]=='running': notice(c,row[0],'Task cancelled')
        c.execute('DELETE FROM batches WHERE id=?',(bid,))

