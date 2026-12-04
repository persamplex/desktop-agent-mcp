import ctypes, os, subprocess, time, base64
from ctypes import wintypes
from PySide6.QtCore import QByteArray,QBuffer,QIODevice,Qt
from PySide6.QtGui import QGuiApplication
from PySide6.QtWidgets import QApplication
u=ctypes.windll.user32
u.GetForegroundWindow.restype=wintypes.HWND
u.GetWindowTextW.argtypes=[wintypes.HWND,wintypes.LPWSTR,ctypes.c_int]
u.GetWindowThreadProcessId.argtypes=[wintypes.HWND,ctypes.POINTER(wintypes.DWORD)]
u.GetWindowThreadProcessId.restype=wintypes.DWORD
u.GetWindowRect.argtypes=[wintypes.HWND,ctypes.POINTER(wintypes.RECT)]
u.ClientToScreen.argtypes=[wintypes.HWND,ctypes.POINTER(wintypes.POINT)]
class GUIINFO(ctypes.Structure):
    _fields_=[('cbSize',wintypes.DWORD),('flags',wintypes.DWORD)]+[(n,wintypes.HWND) for n in ('hwndActive','hwndFocus','hwndCapture','hwndMenuOwner','hwndMoveSize','hwndCaret')]+[('rcCaret',wintypes.RECT)]
u.GetGUIThreadInfo.argtypes=[wintypes.DWORD,ctypes.POINTER(GUIINFO)]
def focus_position():
    try:
        hwnd=u.GetForegroundWindow()
        if not hwnd: return None
        info=GUIINFO(); info.cbSize=ctypes.sizeof(info)
        if u.GetGUIThreadInfo(u.GetWindowThreadProcessId(hwnd,None),ctypes.byref(info)):
            if info.hwndCaret:
                pt=wintypes.POINT(info.rcCaret.left,(info.rcCaret.top+info.rcCaret.bottom)//2)
                if u.ClientToScreen(info.hwndCaret,ctypes.byref(pt)): return (pt.x,pt.y)
            hwnd=info.hwndFocus or hwnd
        r=wintypes.RECT()
        if u.GetWindowRect(hwnd,ctypes.byref(r)): return ((r.left+r.right)//2,(r.top+r.bottom)//2)
    except Exception: pass
    return None

def foreground():
    hwnd=u.GetForegroundWindow(); buf=ctypes.create_unicode_buffer(512)
    u.GetWindowTextW(hwnd,buf,512)
    return buf.value
class MOUSEINPUT(ctypes.Structure):
    _fields_=[('dx',wintypes.LONG),('dy',wintypes.LONG),('mouseData',wintypes.DWORD),('dwFlags',wintypes.DWORD),('time',wintypes.DWORD),('dwExtraInfo',wintypes.WPARAM)]
class KEYBDINPUT(ctypes.Structure):
    _fields_=[('wVk',wintypes.WORD),('wScan',wintypes.WORD),('dwFlags',wintypes.DWORD),('time',wintypes.DWORD),('dwExtraInfo',wintypes.WPARAM)]
class HARDWAREINPUT(ctypes.Structure):
    _fields_=[('uMsg',wintypes.DWORD),('wParamL',wintypes.WORD),('wParamH',wintypes.WORD)]
class UNION(ctypes.Union):
    _fields_=[('mi',MOUSEINPUT),('ki',KEYBDINPUT),('hi',HARDWAREINPUT)]
class INPUT(ctypes.Structure):
    _fields_=[('type',wintypes.DWORD),('data',UNION)]
u.SendInput.argtypes=[wintypes.UINT,ctypes.POINTER(INPUT),ctypes.c_int]
u.SendInput.restype=wintypes.UINT
def send(events):
    arr=(INPUT*len(events))(*events)
    n=u.SendInput(len(arr),arr,ctypes.sizeof(INPUT))
    if n!=len(arr): raise RuntimeError('Windows rejected some or all input events')
def keyboard_event(vk,scan,flags):
    obj=INPUT(); obj.type=1; obj.data.ki=KEYBDINPUT(vk,scan,flags,0,0); return obj
def type_text(text,title):
    if foreground()!=title: raise ValueError('Foreground window title does not match')
    if not 1<=len(text)<=500 or any(ord(c)<32 for c in text): raise ValueError('Use single-line text up to 500 characters')
    raw=text.encode('utf-16-le')
    events=[]
    for i in range(0,len(raw),2):
        unit=int.from_bytes(raw[i:i+2],'little')
        events.extend((keyboard_event(0,unit,4),keyboard_event(0,unit,6)))
    send(events)
    return {'ok':True,'characters':len(text)}
def capture(screen):
    screens=QGuiApplication.screens()
    if not 0<=screen<len(screens): raise ValueError('Unknown screen')
    img=screens[screen].grabWindow(0).toImage()
    if img.isNull(): raise RuntimeError('Screen capture unavailable')
    if img.width()>1600 or img.height()>1000:
        img=img.scaled(1600,1000,Qt.AspectRatioMode.KeepAspectRatio,Qt.TransformationMode.SmoothTransformation)
    for quality in (78,60,45,30):
        data=QByteArray(); buffer=QBuffer(data); buffer.open(QIODevice.OpenModeFlag.WriteOnly)
        img.save(buffer,'JPEG',quality); buffer.close()
        if len(data)<=350000:
            return {'ok':True,'image':base64.b64encode(bytes(data)).decode('ascii'),'width':img.width(),'height':img.height()}
    raise RuntimeError('Screenshot exceeds transport size limit')
def execute(operation,args):
    if operation=='screen_info':
        return {'ok':True,'foreground':foreground(),'monitors':[{'name':s.name(),'width':s.size().width(),'height':s.size().height(),'scale':s.devicePixelRatio()} for s in QGuiApplication.screens()]}
    if operation=='screenshot': return capture(int(args.get('screen',0)))
    if operation=='mouse':
        x,y=int(args['x']),int(args['y'])
        left,top,w,h=[u.GetSystemMetrics(i) for i in (76,77,78,79)]
        if not (left<=x<left+w and top<=y<top+h): raise ValueError('Coordinate outside virtual display')
        action=args.get('action','move')
        if action not in ('move','click'): raise ValueError('Unsupported mouse action')
        if not u.SetCursorPos(x,y): raise RuntimeError('Cursor move failed')
        if action=='click':
            events=[]
            for flag in (2,4):
                obj=INPUT(); obj.type=0; obj.data.mi=MOUSEINPUT(0,0,0,flag,0,0); events.append(obj)
            send(events)
        return {'ok':True,'x':x,'y':y,'action':action}
    if operation=='keyboard': return type_text(str(args['text']),str(args['window_title']))
    if operation=='launch':
        app=args.get('app')
        system=os.path.join(os.environ.get('WINDIR',r'C:\Windows'),'System32')
        if app in ('notepad','calculator','explorer'):
            target=os.path.join(system,{'notepad':'notepad.exe','calculator':'calc.exe','explorer':'explorer.exe'}[app])
            subprocess.Popen([target],shell=False)
        elif app=='browser':
            roots=[os.environ.get('ProgramFiles',''),os.environ.get('ProgramFiles(x86)',''),os.environ.get('LOCALAPPDATA','')]
            choices=[os.path.join(r,part) for r in roots if r for part in ('Google/Chrome/Application/chrome.exe','Microsoft/Edge/Application/msedge.exe')]
            target=next((x for x in choices if os.path.isfile(x)),None)
            if not target: raise ValueError('Supported browser not installed')
            subprocess.Popen([target,'--new-window','about:blank'],shell=False)
        else: raise ValueError('App not in local allowlist')
        return {'ok':True,'app':app,'state':'launch_requested'}
    raise ValueError('Unknown operation')
