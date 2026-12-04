"""Build and smoke-test the one-file Windows EXE on Windows."""
import os,sys,subprocess,json
from pathlib import Path
import tempfile,shutil
import native_actions
from app_icon import write_ico
from PySide6.QtWidgets import QApplication
def main():
    if os.name!='nt': raise SystemExit('Build Windows EXE on Windows.')
    root=Path(__file__).resolve().parent
    os.chdir(root)
    cmd=native_actions.engine_command()
    if not cmd or len(cmd)!=2 or Path(cmd[0]).suffix.lower()!='.exe':
        raise SystemExit('A standalone agent-desktop native Windows EXE is needed for a self-contained build. Install Agent Desktop first.')
    native=Path(cmd[0]).resolve()
    app=QApplication.instance() or QApplication(['Icon builder'])
    dist=root/'dist'
    dist.mkdir(exist_ok=True)
    stage=Path(tempfile.mkdtemp(prefix='release-',dir=dist))
    with tempfile.TemporaryDirectory(prefix='desktop-hub-build-') as tmp:
        target=Path(tmp)/'agent-desktop.exe'
        shutil.copy2(native,target)
        ico=Path(tmp)/'app.ico'
        write_ico(ico)
        args=[sys.executable,'-m','PyInstaller','--noconfirm','--clean','--onefile','--windowed','--noupx','--name','DesktopAgentHub','--distpath',str(stage),'--workpath',str(Path(tmp)/'work'),'--specpath',str(Path(tmp)/'spec'),'--icon',str(ico),'--hidden-import','native_actions','--add-binary',str(target)+':native','main.py']
        subprocess.run(args,check=True)
    exe=stage/'DesktopAgentHub.exe'
    with exe.open('rb') as f:
        assert f.read(2)==b'MZ','Expected Windows executable'
    print('Built:',exe,'bytes:',exe.stat().st_size,flush=True)
    report=exe.with_name('standalone-test.json')
    report.unlink(missing_ok=True)
    env=os.environ.copy()
    for key in list(env):
        if key.upper().startswith(('PYTHON','NPM_','NODE_','PYINSTALLER','_PYI_')) or key.upper() in ('DESKTOP_HUB_NATIVE_EXE','VIRTUAL_ENV','QT_PLUGIN_PATH','QT_QPA_PLATFORM_PLUGIN_PATH'):
            env.pop(key,None)
    windows=Path(env.get('SystemRoot',r'C:\Windows'))
    env['PATH']=os.pathsep.join((str(windows/'System32'),str(windows)))
    with tempfile.TemporaryDirectory(prefix='desktop-hub-selftest-') as tmp:
        env['APPDATA']=tmp
        env['LOCALAPPDATA']=tmp
        proc=subprocess.run([str(exe),'--self-test',str(report)],cwd=tmp,env=env,timeout=120)
    if not report.is_file(): raise SystemExit('Standalone test produced no report.')
    result=json.loads(report.read_text(encoding='utf-8'))
    print(json.dumps(result,indent=2),flush=True)
    if proc.returncode or not result.get('ok'):
        raise SystemExit('Standalone test failed; inspect dist/standalone-test.json.')
    print('PASS: packaged EXE + Qt + crypto + bundled Native engine, with restricted PATH.')
    final=dist/'DesktopAgentHub.exe'
    try:
        os.replace(exe,final)
    except PermissionError:
        # Windows locks running executables. Preserve the verified staged build.
        final=dist/('DesktopAgentHub-0.19-'+stage.name+'.exe')
        os.replace(exe,final)
        print('Previous EXE is locked. New verified build saved separately.',flush=True)
    os.replace(report,dist/'standalone-test.json')
    stage.rmdir()
    print('READY:',final,flush=True)

if __name__=='__main__':main()
