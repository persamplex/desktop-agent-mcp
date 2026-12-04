import json,time,sqlite3,secrets,socket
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
        conn.execute('BEGIN IMMEDIATE')
        conn.execute('CREATE TABLE IF NOT EXISTS jobs(id TEXT PRIMARY KEY, agent TEXT, created REAL, state TEXT, operation TEXT, args TEXT, result TEXT)')
        conn.execute('CREATE TABLE IF NOT EXISTS batches(id TEXT PRIMARY KEY, agent TEXT, created REAL, state TEXT, steps TEXT, idx INTEGER, attempt INTEGER, results TEXT, inflight TEXT, notice INTEGER DEFAULT 0)')
        conn.execute('CREATE TABLE IF NOT EXISTS notices(agent TEXT PRIMARY KEY, created REAL, text TEXT)')
        conn.execute("CREATE TABLE IF NOT EXISTS task_sessions (agent TEXT PRIMARY KEY, id TEXT NOT NULL, label TEXT NOT NULL, expires REAL NOT NULL, last_display REAL NOT NULL)")
        conn.execute("CREATE TABLE IF NOT EXISTS trace_events (seq INTEGER PRIMARY KEY AUTOINCREMENT, agent TEXT NOT NULL, task TEXT NOT NULL, job TEXT NOT NULL, event TEXT NOT NULL, operation TEXT NOT NULL, stamp REAL NOT NULL, mono REAL NOT NULL, metrics TEXT NOT NULL)")
        now=time.time()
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
def heartbeat(agent,msg,reply):
    with db() as c:
        expire(c)
        if not msg.get('info',{}).get('remote_enabled'):
            c.execute("UPDATE jobs SET state='disabled',args='{}' WHERE agent=? AND state IN ('queued','delivered')",(agent,))
            for bid,raw in c.execute("SELECT id,results FROM batches WHERE agent=? AND state='running'",(agent,)).fetchall():
                finish(c,bid,agent,'disabled',json.loads(raw))
            c.execute('DELETE FROM notices WHERE agent=?',(agent,))
            c.execute('DELETE FROM task_sessions WHERE agent=?',(agent,))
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

