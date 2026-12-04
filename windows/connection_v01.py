import asyncio,json,hmac,secrets,platform,time,threading,sys,queue
from PySide6.QtCore import Qt,Signal,QObject,QTimer
from PySide6.QtWidgets import QApplication,QWidget,QVBoxLayout,QLabel,QLineEdit,QPushButton,QFrame,QSystemTrayIcon,QStyle
from websockets.asyncio.client import connect
from protocol import Channel,enc,dec,mac,transcript

class Events(QObject):
    status=Signal(str)
    preview=Signal(str)
    action=Signal(str)
    task=Signal(object)
class Window(QWidget):
    def __init__(self):
        super().__init__()
        self.setWindowTitle('Desktop Agent Hub')
        self.resize(490,400)
        self.setStyleSheet('QWidget{background:#101622;color:#eaf1ff;font-family:Segoe UI;font-size:14px} QLineEdit{background:#1b2638;border:1px solid #34465c;border-radius:10px;padding:12px} QPushButton{background:#526ce8;border:0;border-radius:10px;padding:13px;font-weight:600} QPushButton:disabled{background:#30394a} QLabel{background:transparent}')
        self.events=Events(); self.events.status.connect(self.status.setText) if False else None
        self.stop_event=threading.Event(); self.worker=None
        self.preview_acks=queue.SimpleQueue(); self.preview_enabled=False
        self.action_results=queue.SimpleQueue(); self.remote_enabled=False
        self.file_enabled=False; self.terminal_enabled=False; self.headed_enabled=False; self._wake_loop=None; self._wake_event=None
        l=QVBoxLayout(self); l.setContentsMargins(30,26,30,26); l.setSpacing(14)
        title=QLabel('Desktop Agent Hub'); title.setStyleSheet('font-size:28px;font-weight:700'); l.addWidget(title)
        l.addWidget(QLabel('Encrypted device connection  |  v0.1'))
        self.status=QLabel('Offline'); self.status.setStyleSheet('color:#8edfc5;background:#1b2638;border-radius:10px;padding:12px'); l.addWidget(self.status)
        self.events.status.connect(self.status.setText)
        self.url=QLineEdit(); l.addWidget(QLabel('Server URL')); l.addWidget(self.url)
        self.key=QLineEdit(); self.key.setPlaceholderText('Device API key'); self.key.setEchoMode(QLineEdit.EchoMode.Password); l.addWidget(QLabel('API key')); l.addWidget(self.key)
        self.btn=QPushButton('Connect'); self.btn.clicked.connect(self.toggle); l.addWidget(self.btn)
        self.tray=QSystemTrayIcon(self.style().standardIcon(QStyle.StandardPixmap.SP_ComputerIcon),self)
        self.tray.setToolTip('Desktop Agent Hub'); self.tray.activated.connect(lambda _: self.show()); self.tray.show()
        self.timer=QTimer(self); self.timer.timeout.connect(self.poll); self.timer.start(250)
    def poll(self):
        if self.worker and not self.worker.is_alive():
            self.worker=None; self.btn.setText('Connect'); self.url.setEnabled(True); self.key.setEnabled(True)
    def toggle(self):
        if self.worker and self.worker.is_alive():
            self.stop_event.set(); self.wake_connection(); self.events.status.emit('Disconnecting'); return
        url=self.url.text().strip()
        try:
            aid,k=self.key.text().strip().split('.',1); key=dec(k)
            assert len(key)==32 and aid
            assert url.startswith(('ws://','wss://'))
        except Exception:
            self.status.setText('Invalid URL or API key'); return
        self.stop_event.clear(); self.btn.setText('Disconnect'); self.url.setEnabled(False); self.key.setEnabled(False)
        screens=[{'name':s.name(),'width':s.size().width(),'height':s.size().height()} for s in QApplication.screens()]
        self.worker=threading.Thread(target=lambda: asyncio.run(self.loop(url,aid,key,screens)),daemon=True); self.worker.start()
    def wake_connection(self):
        loop,event=self._wake_loop,self._wake_event
        if loop is not None and event is not None:
            try: loop.call_soon_threadsafe(event.set)
            except RuntimeError: pass
    def submit_action_result(self,result):
        self.action_results.put(result); self.wake_connection()
    async def loop(self,url,aid,key,screens):
        self._wake_loop=asyncio.get_running_loop(); self._wake_event=asyncio.Event()
        delay=1
        while not self.stop_event.is_set():
            try:
                self.events.status.emit('Connecting...')
                async with connect(url,open_timeout=8,close_timeout=2,max_size=1048576) as ws:
                    cn=enc(secrets.token_bytes(32))
                    await ws.send(json.dumps({'agent':aid,'nonce':cn}))
                    hello=json.loads(await asyncio.wait_for(ws.recv(),8))
                    sn=hello['nonce']
                    if len(dec(sn))!=32: raise ValueError('Invalid challenge')
                    t=transcript(aid,cn,sn)
                    if not hmac.compare_digest(hello['proof'],mac(key,b'server',t)): raise ValueError('Server authentication failed')
                    await ws.send(json.dumps({'proof':mac(key,b'client',t)}))
                    ch=Channel(key,t,True)
                    if ch.open(await asyncio.wait_for(ws.recv(),8)).get('type')!='ready': raise ValueError('Handshake failed')
                    delay=1
                    while not self.stop_event.is_set():
                        self._wake_event.clear()
                        sent=time.monotonic()
                        message={'type':'heartbeat','sent':sent,'info':{'os':platform.system(),'release':platform.release(),'monitors':screens,'preview_supported':self.preview_enabled,'remote_supported':True,'remote_enabled':self.remote_enabled,'native_supported':__import__('native_actions').available(),'file_supported':True,'file_enabled':bool(self.file_enabled and self.remote_enabled),'terminal_supported':True,'terminal_enabled':bool(self.terminal_enabled and self.remote_enabled),'client_version':'0.24','headed_enabled':bool(self.headed_enabled and self.remote_enabled),'task_state_supported':True}}
                        try: message['preview_ack']=self.preview_acks.get_nowait()
                        except queue.Empty: pass
                        try: message['action_result']=self.action_results.get_nowait()
                        except queue.Empty: pass
                        await ws.send(ch.seal(message))
                        ack=ch.open(await asyncio.wait_for(ws.recv(),8))
                        if ack.get('type')!='ack' or ack.get('sent')!=sent: raise ValueError('Invalid acknowledgement')
                        task=ack.get('task_session')
                        if isinstance(task,dict):
                            task['remaining_ms']=max(0,int(task.get('remaining_ms',0)-(time.monotonic()-sent)*1000))
                        self.events.task.emit(task if isinstance(task,dict) and self.remote_enabled else None)
                        remote=ack.get('remote_job')
                        if isinstance(remote,dict): self.events.action.emit(json.dumps(remote))
                        job=ack.get('preview_job')
                        if self.preview_enabled and isinstance(job,str) and len(job)==24 and all(c in '0123456789abcdef' for c in job): self.events.preview.emit(json.dumps({'job_id':job,'activity':ack.get('activity',{})}))
                        self.events.status.emit(f'Connected  |  {round((time.monotonic()-sent)*1000)} ms')
                        if self.action_results.empty() and self.preview_acks.empty() and not self.stop_event.is_set():
                            try: await asyncio.wait_for(self._wake_event.wait(),1.0)
                            except asyncio.TimeoutError: pass
            except Exception as e:
                self.events.task.emit(None)
                if self.stop_event.is_set(): break
                self.events.status.emit(f'Reconnecting in {delay}s  |  {type(e).__name__}')
                for _ in range(delay*5):
                    if self.stop_event.is_set(): break
                    await asyncio.sleep(.2)
                delay=min(delay*2,30)
        self._wake_loop=None; self._wake_event=None
        self.events.task.emit(None)
        self.events.status.emit('Offline')
    def closeEvent(self,event):
        self.stop_event.set(); self.wake_connection(); self.tray.hide(); event.accept()
if __name__=='__main__':
    app=QApplication(sys.argv); w=Window(); w.show(); sys.exit(app.exec())
