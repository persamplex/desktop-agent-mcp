import asyncio, json, os, sqlite3, secrets, time, argparse, hmac, re, socket
from contextlib import contextmanager
from fastapi import FastAPI, WebSocket, WebSocketDisconnect
import remote_actions
from protocol import Channel, enc, dec, mac, transcript
DB=os.getenv('HUB_DB','/data/hub.sqlite3')
COMMAND_TIMEOUT=10
@contextmanager
def database():
    os.makedirs(os.path.dirname(DB),exist_ok=True)
    with sqlite3.connect(DB,timeout=2) as db:
        db.execute('CREATE TABLE IF NOT EXISTS agents (id TEXT PRIMARY KEY, name TEXT UNIQUE, key TEXT NOT NULL, revoked INTEGER DEFAULT 0)')
        db.execute('CREATE TABLE IF NOT EXISTS presence (id TEXT PRIMARY KEY, seen REAL, info TEXT)')
        db.execute('CREATE TABLE IF NOT EXISTS preview_jobs (id TEXT PRIMARY KEY, agent_id TEXT, created REAL, state TEXT, delivered REAL, acknowledged REAL)')
        db.execute("CREATE TABLE IF NOT EXISTS preview_payloads (id TEXT PRIMARY KEY, activity TEXT NOT NULL, label TEXT NOT NULL)")
        yield db
    db.close()
app=FastAPI(title='Desktop Agent Hub')
@app.on_event('startup')
def reset_presence():
    with database() as db: db.execute('DELETE FROM presence')
active={}
wake_socket=None
@app.on_event('startup')
async def start_dispatch_wake():
    global wake_socket
    try:
        try: os.unlink(remote_actions.WAKE_PATH)
        except FileNotFoundError: pass
        sock=socket.socket(socket.AF_UNIX,socket.SOCK_DGRAM)
        sock.setblocking(False)
        sock.bind(remote_actions.WAKE_PATH)
        os.chmod(remote_actions.WAKE_PATH,0o600)
        wake_socket=sock
        loop=asyncio.get_running_loop()
        def receive():
            while True:
                try: aid=sock.recv(256).decode('ascii')
                except BlockingIOError: break
                except (OSError,UnicodeError): continue
                entry=active.get(aid)
                if entry: entry['wake'].set()
        loop.add_reader(sock.fileno(),receive)
    except OSError:
        if wake_socket: wake_socket.close()
        wake_socket=None
@app.on_event('shutdown')
async def stop_dispatch_wake():
    global wake_socket
    if wake_socket:
        asyncio.get_running_loop().remove_reader(wake_socket.fileno())
        wake_socket.close()
        wake_socket=None
        try: os.unlink(remote_actions.WAKE_PATH)
        except FileNotFoundError: pass
@app.get('/health')
def health(): return {'ok':True,'online':len(active)}
@app.websocket('/agent')
async def agent(ws:WebSocket):
    await ws.accept()
    aid=None; token=object()
    try:
        hello=await asyncio.wait_for(ws.receive_json(),8)
        aid=hello['agent']; cn=hello['nonce']
        if not isinstance(aid,str) or len(aid)>100 or len(dec(cn))!=32: raise ValueError('bad hello')
        with database() as db: row=db.execute('SELECT name,key FROM agents WHERE id=? AND revoked=0',(aid,)).fetchone()
        if not row: raise ValueError('unknown agent')
        key=dec(row[1]); sn=enc(secrets.token_bytes(32)); t=transcript(aid,cn,sn)
        await ws.send_json({'nonce':sn,'proof':mac(key,b'server',t)})
        auth=await asyncio.wait_for(ws.receive_json(),8)
        if not hmac.compare_digest(auth['proof'],mac(key,b'client',t)): raise ValueError('bad proof')
        channel=Channel(key,t,False)
        if aid in active: raise ValueError('duplicate active connection')
        active[aid]={'token':token,'name':row[0],'last_seen':time.time(),'info':{},'wake':asyncio.Event()}
        await ws.send_text(channel.seal({'type':'ready'}))
        last_presence = float("-inf")
        previous_info = None
        while True:
            msg=channel.open(await asyncio.wait_for(ws.receive_text(),35))
            if msg.get("type")!="heartbeat": raise ValueError("unexpected message")
            now=time.time()
            now_mono=time.monotonic()
            info=msg.get("info",{})
            with database() as db:
                if not db.execute("SELECT 1 FROM agents WHERE id=? AND revoked=0",(aid,)).fetchone():
                    break
                # Publish permission changes immediately and coalesce identical fast heartbeats.
                if info!=previous_info or now_mono-last_presence>=1:
                    db.execute("INSERT OR REPLACE INTO presence VALUES(?,?,?)",(aid,now,json.dumps(info)))
                    last_presence=now_mono
                    previous_info=info
            active[aid]["last_seen"]=now
            active[aid]["info"]=info
            event=active[aid]['wake']
            event.clear()
            reply={'type':'ack','sent':msg.get('sent')}
            if active[aid]['info'].get('preview_supported'):
                with database() as db:
                    now=time.time()
                    db.execute("UPDATE preview_jobs SET state='timeout' WHERE state IN ('queued','delivered') AND created<?",(now-COMMAND_TIMEOUT,))
                    job_ack=msg.get('preview_ack')
                    if isinstance(job_ack,str):
                        db.execute("UPDATE preview_jobs SET state='acknowledged',acknowledged=? WHERE id=? AND agent_id=? AND state='delivered'",(now,job_ack,aid))
                    job=db.execute("SELECT j.id,COALESCE(p.activity,'thinking'),COALESCE(p.label,''),j.created FROM preview_jobs j LEFT JOIN preview_payloads p ON j.id=p.id WHERE j.agent_id=? AND j.state='queued' AND j.created>=? ORDER BY j.created LIMIT 1",(aid,now-COMMAND_TIMEOUT)).fetchone()
                    if job:
                        db.execute("UPDATE preview_jobs SET state='delivered',delivered=? WHERE id=?",(now,job[0]))
                        reply['preview_job']=job[0]
                        reply['activity']={'kind':job[1],'text':job[2],'remaining_ms':max(0,int((job[3]+COMMAND_TIMEOUT-now)*1000))}
            if msg.get("info",{}).get("remote_supported"): remote_actions.heartbeat(aid,msg,reply)
            # Keep one authenticated heartbeat reply pending until a local
            # enqueue signal wakes it. Old clients retain their original protocol.
            fast=bool(wake_socket and info.get('android_fast_dispatch') and info.get('remote_enabled'))
            if fast:
                reply['fast_dispatch']=True
                if not reply.get('remote_job') and not reply.get('preview_job') and not reply.get('activity'):
                    start=time.monotonic()
                    try: await asyncio.wait_for(event.wait(),.18 if reply.get('live_ui') else .9)
                    except asyncio.TimeoutError: pass
                    reply['server_wait_ms']=int((time.monotonic()-start)*1000)
                    with database() as db:
                        if not db.execute("SELECT 1 FROM agents WHERE id=? AND revoked=0",(aid,)).fetchone(): break
                    if event.is_set():
                        reply.pop('task_session',None)
                        reply.pop('live_ui',None)
                        remote_actions.heartbeat(aid,{'info':info},reply)
            await asyncio.wait_for(ws.send_text(channel.seal(reply)),3)
    except (Exception, WebSocketDisconnect):
        pass
    finally:
        if aid in active and active[aid]['token'] is token:
            active.pop(aid,None)
            remote_actions.live_disconnect(aid)
            with database() as db: db.execute('DELETE FROM presence WHERE id=?',(aid,))
        try: await ws.close()
        except Exception: pass
def cli():
    from rich.console import Console
    from rich.text import Text
    from rich.table import Table
    from rich.panel import Panel
    from rich.prompt import Prompt, Confirm
    c=Console()
    def listing():
        table=Table(title="Desktop Agent Hub | Devices", header_style="bold cyan")
        for title in ("Name","ID","Status","OS","Monitors","Last seen"):
            table.add_column(title)
        with database() as db:
            rows=db.execute("SELECT a.name,a.id,a.revoked,p.seen,p.info FROM agents a LEFT JOIN presence p ON a.id=p.id ORDER BY a.name").fetchall()
        for name,aid,rev,seen,raw in rows:
            info=json.loads(raw or "{}")
            online=seen is not None and time.time()-seen<35
            state="[red]Revoked[/]" if rev else "[green]Online[/]" if online else "[yellow]Offline[/]"
            table.add_row(name,aid,state,str(info.get("os","-")),str(len(info.get("monitors",[]))) if online else "-",time.strftime("%H:%M:%S",time.localtime(seen)) if seen else "-")
        c.print(table)
    def add(name):
        if not re.fullmatch(r"[a-zA-Z0-9_.-]{1,64}",name):
            c.print("[red]Use 1-64 letters, numbers, dots, underscores or hyphens.[/]"); return
        aid=secrets.token_hex(12); key=enc(secrets.token_bytes(32))
        try:
            with database() as db: db.execute("INSERT INTO agents(id,name,key) VALUES(?,?,?)",(aid,name,key))
        except sqlite3.IntegrityError:
            c.print("[red]Device name already exists.[/]"); return
        c.print(Panel(Text(f"Device: {name}\nAPI key: {aid}.{key}\nSave the key securely."),title="Device registered",border_style="green"))
    def show_key(name):
        # Deliberate local administrator action only; never exposed by HTTP/MCP.
        if not (os.isatty(0) and os.isatty(1)):
            c.print("[red]Key display requires an interactive administrator terminal.[/]")
            return False
        with database() as db:
            row=db.execute("SELECT id,key,revoked FROM agents WHERE name=?",(name,)).fetchone()
        if not row:
            c.print("[yellow]Device not found.[/]")
            return False
        if row[2]:
            c.print("[yellow]Device is revoked; register a new device instead.[/]")
            return False
        if not Confirm.ask("Reveal API key in this terminal? Keep it private.",default=False):
            return False
        c.print(Panel(Text(f"Device: {name}\nAPI key: {row[0]}.{row[1]}"),title="Device API key",border_style="yellow"))
        return True
    def revoke(name):
        with database() as db:
            n=db.execute("UPDATE agents SET revoked=1 WHERE name=?",(name,)).rowcount
        c.print("[green]Access revoked.[/]" if n else "[yellow]Device not found.[/]")
    def delete(name,yes=False):
        with database() as db:
            row=db.execute("SELECT id FROM agents WHERE name=?",(name,)).fetchone()
        if not row:
            c.print("[yellow]Device not found.[/]"); return False
        if not yes:
            if not os.isatty(0):
                c.print("[yellow]Permanent deletion requires --yes in non-interactive mode.[/]"); return False
            if not Confirm.ask(f"Permanently delete {name} and its key?",default=False): return False
        with database() as db:
            aid=row[0]
            db.execute("DELETE FROM preview_payloads WHERE id IN (SELECT id FROM preview_jobs WHERE agent_id=?)",(aid,))
            db.execute("DELETE FROM preview_jobs WHERE agent_id=?",(aid,))
            db.execute("DELETE FROM presence WHERE id=?",(aid,))
            db.execute("DELETE FROM agents WHERE id=?",(aid,))
        c.print("[green]Device permanently deleted.[/]")
        return True
    p=argparse.ArgumentParser(description="Desktop Agent Hub v0.13")
    sub=p.add_subparsers(dest="cmd")
    a=sub.add_parser("add"); a.add_argument("name")
    r=sub.add_parser("revoke"); r.add_argument("name")
    d=sub.add_parser("delete"); d.add_argument("name"); d.add_argument("--yes",action="store_true")
    k=sub.add_parser("show-key"); k.add_argument("name")
    sub.add_parser("list"); sub.add_parser("menu")
    args=p.parse_args()
    if args.cmd=="show-key":
        if not show_key(args.name): raise SystemExit(1)
        return
    if args.cmd=="list": listing(); return
    if args.cmd=="add": add(args.name); return
    if args.cmd=="revoke": revoke(args.name); return
    if args.cmd=="delete":
        if not delete(args.name,args.yes): raise SystemExit(1)
        return
    if not os.isatty(0): p.print_help(); return
    while True:
        c.print(Panel("1  Devices\n2  Register device\n3  Revoke access\n4  Delete device\n5  Show device API key\n0  Exit",title="DESKTOP AGENT HUB / 0.13",border_style="cyan"))
        choice=Prompt.ask("Select",choices=["1","2","3","4","5","0"])
        if choice=="0": break
        if choice=="1": listing()
        if choice=="2": add(Prompt.ask("Device name"))
        if choice=="3":
            name=Prompt.ask("Device name")
            if Confirm.ask("Revoke this device?",default=False): revoke(name)
        if choice=="4": delete(Prompt.ask("Device name"))
        if choice=="5": show_key(Prompt.ask("Device name"))
if __name__=="__main__": cli()
