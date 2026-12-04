"""Explicitly authorized CMD execution on the enrolled Windows account.

No elevation. A command is noninteractive and bounded by the hub deadline.
Windows Job Objects terminate attached subprocesses when the command ends.
This is remote administration, NOT an operating-system sandbox.
"""
import ctypes,locale,os,subprocess,threading,time
from ctypes import wintypes
from pathlib import Path
OUTPUT_LIMIT=24000

class BasicLimits(ctypes.Structure):
    _fields_=[('PerProcessUserTimeLimit',ctypes.c_longlong),('PerJobUserTimeLimit',ctypes.c_longlong),
              ('LimitFlags',wintypes.DWORD),('MinimumWorkingSetSize',ctypes.c_size_t),
              ('MaximumWorkingSetSize',ctypes.c_size_t),('ActiveProcessLimit',wintypes.DWORD),
              ('Affinity',ctypes.c_size_t),('PriorityClass',wintypes.DWORD),('SchedulingClass',wintypes.DWORD)]
class IOCounts(ctypes.Structure):
    _fields_=[(name,ctypes.c_ulonglong) for name in ('ReadOperationCount','WriteOperationCount','OtherOperationCount','ReadTransferCount','WriteTransferCount','OtherTransferCount')]
class ExtendedLimits(ctypes.Structure):
    _fields_=[('BasicLimitInformation',BasicLimits),('IoInfo',IOCounts),
              ('ProcessMemoryLimit',ctypes.c_size_t),('JobMemoryLimit',ctypes.c_size_t),
              ('PeakProcessMemoryUsed',ctypes.c_size_t),('PeakJobMemoryUsed',ctypes.c_size_t)]
class CommandJob:
    def __init__(self):
        k=ctypes.WinDLL('kernel32',use_last_error=True)
        self.k=k
        k.CreateJobObjectW.argtypes=[ctypes.c_void_p,wintypes.LPCWSTR];k.CreateJobObjectW.restype=wintypes.HANDLE
        k.SetInformationJobObject.argtypes=[wintypes.HANDLE,ctypes.c_int,ctypes.c_void_p,wintypes.DWORD];k.SetInformationJobObject.restype=wintypes.BOOL
        k.AssignProcessToJobObject.argtypes=[wintypes.HANDLE,wintypes.HANDLE];k.AssignProcessToJobObject.restype=wintypes.BOOL
        k.CloseHandle.argtypes=[wintypes.HANDLE];k.CloseHandle.restype=wintypes.BOOL
        self.handle=k.CreateJobObjectW(None,None)
        if not self.handle:raise ctypes.WinError(ctypes.get_last_error())
        limits=ExtendedLimits();limits.BasicLimitInformation.LimitFlags=0x2000
        if not k.SetInformationJobObject(self.handle,9,ctypes.byref(limits),ctypes.sizeof(limits)):
            err=ctypes.get_last_error();self.close();raise ctypes.WinError(err)
    def attach(self,process):
        if not self.k.AssignProcessToJobObject(self.handle,int(process._handle)):
            raise ctypes.WinError(ctypes.get_last_error())
    def close(self):
        if self.handle:self.k.CloseHandle(self.handle);self.handle=None

def validate_command(command):
    if not isinstance(command,str) or not command.strip() or len(command)>4096 or any(c in command for c in ('\x00','\r','\n')):
        raise ValueError('Expected one nonempty CMD command line, up to 4096 characters')
    return command
def execute(operation,args,deadline,permitted):
    def check():
        if not permitted():raise PermissionError('Terminal permission disabled')
        if time.monotonic()>=deadline:raise TimeoutError('Command deadline reached')
    check()
    system=Path(os.environ.get('SystemRoot',r'C:\Windows'))/'System32'
    if operation=='terminal_open':
        shell=args.get('shell','cmd')
        targets={'cmd':(system/'cmd.exe',['/d']), 'powershell':(system/'WindowsPowerShell'/'v1.0'/'powershell.exe',['-NoLogo','-NoProfile'])}
        if shell not in targets:raise ValueError('Unsupported terminal')
        exe,argv=targets[shell]
        check()
        p=subprocess.Popen([str(exe),*argv],shell=False,creationflags=getattr(subprocess,'CREATE_NEW_CONSOLE',0))
        return {'ok':True,'launch_requested':True,'shell':shell,'pid':p.pid}
    if operation!='terminal_command':raise ValueError('Unsupported operation')
    command=validate_command(args.get('command',''))
    cwd=args.get('cwd') or str(Path.home())
    if not isinstance(cwd,str) or not Path(cwd).is_absolute() or not Path(cwd).is_dir():
        raise ValueError('Working directory must be an existing absolute directory')
    exe=system/'cmd.exe'
    # /D disables AutoRun; /S strips the outer /C quote pair. Full CMD syntax
    # inside is deliberately supported after explicit local authorization.
    line=f'"{exe}" /d /s /c "{command}"'
    job=CommandJob();p=None;threads=[]
    buffers=[bytearray(),bytearray()];truncated=[False,False]
    def drain(stream,index):
        try:
            while True:
                block=stream.read(4096)
                if not block:break
                room=max(0,OUTPUT_LIMIT-len(buffers[index]))
                buffers[index].extend(block[:room])
                if len(block)>room:truncated[index]=True
        except (OSError,ValueError):pass
        finally:
            try:stream.close()
            except Exception:pass
    started=time.monotonic();timed_out=False;revoked=False
    try:
        check()
        p=subprocess.Popen(line,executable=str(exe),cwd=cwd,shell=False,stdin=subprocess.DEVNULL,
                           stdout=subprocess.PIPE,stderr=subprocess.PIPE,creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
        try:job.attach(p)
        except Exception:
            p.kill();p.wait(timeout=1);raise
        for i,stream in enumerate((p.stdout,p.stderr)):
            thread=threading.Thread(target=drain,args=(stream,i),daemon=True);thread.start();threads.append(thread)
        while p.poll() is None:
            if not permitted():revoked=True;break
            if time.monotonic()>=deadline:timed_out=True;break
            time.sleep(.05)
    finally:
        job.close()
        if p is not None:
            try:p.wait(timeout=.5)
            except subprocess.TimeoutExpired:p.kill()
        for thread in threads:thread.join(.2)
    if p is None:raise RuntimeError('Process not started')
    encoding=locale.getpreferredencoding(False)
    try:encoding='cp'+str(ctypes.windll.kernel32.GetOEMCP())
    except Exception:pass
    return {'ok':not (timed_out or revoked) and p.returncode==0,'exit_code':p.returncode,
            'stdout':bytes(buffers[0]).decode(encoding,errors='replace'),
            'stderr':bytes(buffers[1]).decode(encoding,errors='replace'),
            'output_truncated':any(truncated) or any(t.is_alive() for t in threads),
            'timed_out':timed_out,'permission_revoked':revoked,'duration_ms':round((time.monotonic()-started)*1000),
            'cwd':cwd}
