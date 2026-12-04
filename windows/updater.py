"""Opt-in updater for packaged Windows clients; private repo uses a read-only token."""
import hashlib, json, os, re, subprocess, sys, tempfile, urllib.request
from pathlib import Path

REPO = "persamplex/desktop-agent-mcp"
VERSION = "0.22"
API = "https://api.github.com/repos/" + REPO

def request(url, token, accept):
    headers = {"Accept": accept, "User-Agent": "DesktopAgentHub-Updater"}
    if token:
        headers["Authorization"] = "Bearer " + token
    return urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=30)

def stage():
    if not getattr(sys, "frozen", False) or os.name != "nt":
        return None
    token = os.environ.get("DESKTOP_HUB_UPDATE_TOKEN", "")
    with request(API + "/releases?per_page=100", token, "application/vnd.github+json") as response:
        releases = json.load(response)
    current = tuple(map(int, VERSION.split(".")))
    choices = []
    for release in releases:
        match = re.fullmatch(r"windows-v(\d+\.\d+(?:\.\d+)?)-build\.(\d+)\.(\d+)", release["tag_name"])
        if match and not release["draft"] and not release["prerelease"]:
            version = tuple(map(int, match[1].split(".")))
            if version > current:
                choices.append((version, int(match[2]), int(match[3]), release))
    if not choices:
        return None
    release = max(choices, key=lambda x:x[:3])[3]
    assets = {a["name"]: a for a in release["assets"]}
    def asset(name):
        return request(API + "/releases/assets/" + str(int(assets[name]["id"])), token, "application/octet-stream")
    with asset("SHA256SUMS.txt") as response:
        sums = response.read(65536).decode("utf-8-sig")
    match = re.search(r"(?im)^([a-f0-9]{64})\s+\*?DesktopAgentHub\.exe\s*$", sums)
    if not match:
        raise ValueError("Missing executable checksum")
    expected = match[1].lower()
    target = Path(sys.executable).resolve()
    fd, filename = tempfile.mkstemp(prefix="hub-update-", suffix=".exe", dir=target.parent)
    staged = Path(filename)
    try:
        digest = hashlib.sha256()
        total = 0
        with os.fdopen(fd, "wb") as out, asset("DesktopAgentHub.exe") as response:
            while chunk := response.read(1024*1024):
                total += len(chunk)
                if total > 250*1024*1024:
                    raise ValueError("Update too large")
                digest.update(chunk)
                out.write(chunk)
        if digest.hexdigest() != expected or total != assets["DesktopAgentHub.exe"]["size"]:
            raise ValueError("Update integrity check failed")
        with staged.open("rb") as f:
            if f.read(2) != b"MZ":
                raise ValueError("Not a Windows executable")
        return staged, target, release["tag_name"]
    except Exception:
        staged.unlink(missing_ok=True)
        raise

def install(staged, target):
    # Paths are passed as arguments, never interpolated into executable script text.
    script = r'''
param([int]$ParentId,[string]$Staged,[string]$Target)
$ErrorActionPreference = 'Stop'
Wait-Process -Id $ParentId -Timeout 120 -ErrorAction SilentlyContinue
if (Get-Process -Id $ParentId -ErrorAction SilentlyContinue) { exit 1 }
$backup = $Target + '.previous'
try {
    [System.IO.File]::Replace($Staged,$Target,$backup,$true)
    Start-Process -FilePath $Target
} catch {
    if (Test-Path -LiteralPath $backup) {
        Copy-Item -LiteralPath $backup -Destination $Target -Force
        Start-Process -FilePath $Target
    }
    exit 1
}
'''
    fd, name = tempfile.mkstemp(prefix="hub-install-", suffix=".ps1")
    with os.fdopen(fd,"w",encoding="utf-8") as f:
        f.write(script)
    powershell = Path(os.environ.get("SystemRoot",r"C:\Windows")) / "System32/WindowsPowerShell/v1.0/powershell.exe"
    subprocess.Popen([str(powershell),"-NoProfile","-NonInteractive","-File",name,str(os.getpid()),str(staged),str(target)],creationflags=subprocess.CREATE_NO_WINDOW)
