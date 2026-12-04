"""Local opt-in packaged runtime smoke test; no connection or remote input."""
import os,sys,time,json
from pathlib import Path
def run(report_path):
    result={'ok':False,'frozen':bool(getattr(sys,'frozen',False)),'checks':{}}
    engine=None
    try:
        if not result['frozen']: raise RuntimeError('Test requires the built EXE')
        from PySide6.QtWidgets import QApplication,QLabel
        from app_icon import app_icon
        from protocol import Channel
        import native_actions
        import websockets
        from websockets.asyncio.client import connect
        app=QApplication(['DesktopAgentHub self-test'])
        label=QLabel('Runtime test')
        label.setWindowIcon(app_icon())
        label.resize(150,45)
        if label.grab().isNull(): raise RuntimeError('Qt rendering failed')
        result['checks']['qt_render']=True
        a=Channel(b'a'*32,b'test',True); b=Channel(b'a'*32,b'test',False)
        if b.open(a.seal({'test':True}))!={'test':True}: raise RuntimeError('Crypto test failed')
        result['checks']['crypto']=True
        result['checks']['websocket_import']=True
        bundled=(Path(sys._MEIPASS)/'native'/'agent-desktop.exe').resolve()
        cmd=native_actions.engine_command()
        if not cmd or Path(cmd[0]).resolve()!=bundled or cmd[1:]!=['mcp']:
            raise RuntimeError('Native engine is not the bundled executable')
        result['checks']['bundled_engine']=True
        engine=native_actions.Engine(cmd)
        r=engine.execute('native_status',{},time.monotonic()+15,lambda:True)
        if not r.get('ok'): raise RuntimeError('Native status failed: '+str(r.get('error','unknown'))[:160])
        result['checks']['native_status']=True
        result['ok']=True
    except Exception as exc:
        result['error']=str(exc)[:240]
    finally:
        if engine is not None: engine.close()
        Path(report_path).write_text(json.dumps(result,indent=2),encoding='utf-8')
    return 0 if result['ok'] else 1
