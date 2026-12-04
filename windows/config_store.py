"""User-local INI configuration. No real endpoint or credential is a default."""
import os
from pathlib import Path
from PySide6.QtCore import QSettings
def config_path():
    root=Path(os.environ.get('LOCALAPPDATA') or Path.home()/ 'AppData'/'Local')
    return root/'DesktopAgentHub'/'config.ini'
def settings(section):
    path=config_path()
    path.parent.mkdir(parents=True,exist_ok=True)
    obj=QSettings(str(path),QSettings.Format.IniFormat)
    obj.setFallbacksEnabled(False)
    obj.beginGroup(section)
    return obj
