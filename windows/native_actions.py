"""Local stdio bridge to the installed, original Agent Desktop engine.
Only a small allowlist is reachable from the hub. No listening socket, shell,
file-access endpoints, automatic images, or automatic input retries.
"""
from __future__ import annotations

import atexit
import ctypes
import json
import os
import platform
import queue
import re
import shutil
import subprocess
import sys
import threading
import time
from pathlib import Path

MAX_REPLY = 400_000
REF = re.compile(r"@s[a-zA-Z0-9_-]+:e[0-9]+\Z")
WINDOW = re.compile(r"w-[a-zA-Z0-9_-]+\Z")
ALLOWED_TOOLS = {
    "desktop_status", "desktop_list_windows", "desktop_snapshot",
    "desktop_click", "desktop_type", "desktop_set_value",
    "desktop_focus", "desktop_select", "desktop_press",
}


def engine_command():
    """Use a local native EXE or the installed npm launcher via Node, not cmd.exe."""
    if getattr(sys,'frozen',False):
        bundled=Path(sys._MEIPASS)/'native'/'agent-desktop.exe'
        return [str(bundled),'mcp'] if bundled.is_file() else None
    override = os.environ.get("DESKTOP_HUB_NATIVE_EXE", "")
    if override:
        p = Path(override).expanduser().resolve()
        if p.is_file() and p.suffix.lower() == ".exe":
            return [str(p), "mcp"]
        return None
    direct = shutil.which("agent-desktop.exe")
    if direct:
        return [direct, "mcp"]
    shim = shutil.which("agent-desktop") or shutil.which("agent-desktop.cmd")
    prefixes = []
    if shim:
        prefixes.append(Path(shim).parent)
    if os.environ.get("APPDATA"):
        prefixes.append(Path(os.environ["APPDATA"]) / "npm")
    node = shutil.which("node.exe") or shutil.which("node")
    for prefix in prefixes:
        root = (prefix / "node_modules" / "agent-desktop").resolve()
        try:
            pkg = json.loads((root / "package.json").read_text(encoding="utf-8"))
            if pkg.get("name") != "agent-desktop":
                continue
            arch = "arm64" if platform.machine().lower() in ("arm64", "aarch64") else "x64"
            native = root / "bin" / ("agent-desktop-win32-" + arch + ".exe")
            if native.is_file() and native.resolve().is_relative_to(root):
                return [str(native), "mcp"]
            entry = pkg.get("bin")
            if isinstance(entry, dict):
                entry = entry.get("agent-desktop")
            if isinstance(entry, str) and node:
                launcher = (root / entry).resolve()
                if launcher.is_relative_to(root) and launcher.is_file():
                    return [node, str(launcher), "mcp"]
            candidates = list(root.rglob("agent-desktop.exe"))
            candidates = [p for p in candidates if p.resolve().is_relative_to(root)]
            if len(candidates) == 1:
                return [str(candidates[0]), "mcp"]
        except (OSError, ValueError, TypeError):
            continue
    if shim and Path(shim).suffix.lower() not in (".cmd", ".bat", ".ps1"):
        return [shim, "mcp"]
    return None


_command_cache = None
_command_checked = 0.0


def available():
    global _command_cache, _command_checked
    if time.monotonic() - _command_checked > 5 or _command_checked == 0:
        _command_cache = engine_command()
        _command_checked = time.monotonic()
    return bool(_command_cache)


class Engine:
    def __init__(self, command=None):
        self.command = command
        self.headed = False
        self.proc = None
        self.messages = None
        self.next_id = 0
        self.names = set()
        self.schemas = {}
        self.refs = {}
        self.contexts = {}
        self.lock = threading.Lock()

    def close(self):
        p, self.proc = self.proc, None
        self.names.clear()
        self.schemas.clear()
        self.refs.clear()
        self.contexts.clear()
        if p is not None:
            try:
                p.terminate()
                p.wait(timeout=.5)
            except Exception:
                try:
                    p.kill()
                except Exception:
                    pass
            for stream in (p.stdin,):
                try:
                    stream.close()
                except Exception:
                    pass

    @staticmethod
    def check(deadline, permitted):
        if not permitted():
            raise PermissionError("Remote control disabled locally")
        if time.monotonic() >= deadline:
            raise TimeoutError("Native action deadline reached; inspect before retrying input")

    def _reader(self, proc, messages):
        try:
            while True:
                raw = proc.stdout.readline(2_000_001)
                if not raw:
                    break
                if len(raw) > 2_000_000 or not raw.endswith(b"\n"):
                    messages.put(RuntimeError("Native response exceeds local limit"))
                    break
                try:
                    item = json.loads(raw)
                except (ValueError, UnicodeError):
                    continue
                if isinstance(item, dict) and "id" in item:
                    messages.put(item)
        except Exception as exc:
            messages.put(exc)
        finally:
            try:
                proc.stdout.close()
            except Exception:
                pass
            messages.put(EOFError("Native Agent Desktop process closed"))

    def _send(self, message):
        self.proc.stdin.write((json.dumps(message, ensure_ascii=True) + "\n").encode("utf-8"))
        self.proc.stdin.flush()

    def _rpc(self, method, params, deadline, permitted):
        self.check(deadline, permitted)
        self.next_id += 1
        ident = self.next_id
        self._send({"jsonrpc": "2.0", "id": ident, "method": method, "params": params})
        while True:
            self.check(deadline, permitted)
            try:
                item = self.messages.get(timeout=min(.1, max(.001, deadline - time.monotonic())))
            except queue.Empty:
                continue
            if isinstance(item, Exception):
                raise item
            if item.get("id") != ident:
                continue
            if "error" in item:
                raise RuntimeError("Native MCP RPC error: " + str(item["error"].get("message", "unknown"))[:200])
            return item.get("result", {})

    def start(self, deadline, permitted):
        self.check(deadline, permitted)
        if self.proc is not None and self.proc.poll() is None and self.names:
            return
        self.close()
        command = self.command or engine_command()
        if not command:
            raise RuntimeError("Installed Agent Desktop executable not found")
        if self.headed:
            # Mode is chosen only by the local client permission, never by MCP arguments.
            if command[-1] != 'mcp':
                raise RuntimeError('Unexpected native engine launcher')
            command = [*command[:-1], '--headed', 'mcp']
        self.messages = queue.Queue()
        self.proc = subprocess.Popen(
            command, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL, shell=False,
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        threading.Thread(target=self._reader, args=(self.proc, self.messages), daemon=True).start()
        self._rpc("initialize", {
            "protocolVersion": "2025-03-26", "capabilities": {},
            "clientInfo": {"name": "desktop-agent-hub", "version": "0.12"},
        }, deadline, permitted)
        self._send({"jsonrpc": "2.0", "method": "notifications/initialized", "params": {}})
        cursor = None
        while True:
            listing = self._rpc("tools/list", {"cursor": cursor} if cursor else {}, deadline, permitted)
            self.names.update(t.get("name") for t in listing.get("tools", []))
            self.schemas.update({t.get("name"): t.get("inputSchema", {}) for t in listing.get("tools", [])})
            cursor = listing.get("nextCursor")
            if not cursor:
                break
        missing = (ALLOWED_TOOLS - {"desktop_set_value", "desktop_focus", "desktop_select", "desktop_press"}) - self.names
        if missing:
            self.close()
            raise RuntimeError("Native MCP is missing required tools: " + ", ".join(sorted(missing)))

    def call(self, tool, args, deadline, permitted):
        if tool not in ALLOWED_TOOLS:
            raise ValueError("Native tool is not allowed")
        self.start(deadline, permitted)
        result = self._rpc("tools/call", {"name": tool, "arguments": args}, deadline, permitted)
        envelope = result.get("structuredContent")
        if not isinstance(envelope, dict) or "ok" not in envelope:
            envelope = None
            for content in result.get("content", []):
                if content.get("type") == "text":
                    try:
                        candidate = json.loads(content.get("text", ""))
                    except ValueError:
                        continue
                    if isinstance(candidate, dict) and "ok" in candidate:
                        envelope = candidate
                        break
        if not isinstance(envelope, dict):
            return {"ok": False, "error": "Native tool returned no structured envelope"}
        if result.get("isError") and envelope.get("ok"):
            envelope["ok"] = False
        return envelope

    def windows(self, deadline, permitted):
        result = self.call("desktop_list_windows", {"timeout_ms": 1500}, deadline, permitted)
        if result.get("ok") and isinstance(result.get("data"), list):
            result["data"] = [w for w in result["data"] if isinstance(w, dict) and not _is_hub(w)]
        return result

    def snapshot(self, args, deadline, permitted):
        wid, app = args.get("window_id", ""), args.get("app", "")
        # Explicit window IDs can be observed directly; avoid an extra window inventory RPC.
        if wid:
            if not isinstance(wid,str) or not WINDOW.fullmatch(wid):
                return {"ok": False, "error": "Invalid window ID"}
        else:
            windows = self.windows(deadline, permitted)
            if not windows.get("ok"): return windows
            rows = windows.get("data", [])
            if app:
                choices = [w for w in rows if str(w.get("app_name", "")).casefold() == app.casefold()]
            else:
                choices = [w for w in rows if w.get("is_focused") and w.get("visible", True)]
            if len(choices) != 1:
                return {"ok": False, "error": "Choose an explicit window_id from agent_windows", "windows": rows[:40]}
            target = choices[0]
            wid = target.get("id", "")
            if not WINDOW.fullmatch(wid) or _is_hub(target):
                return {"ok": False, "error": "Invalid or protected target window"}
        ms = min(2200, max(100, int((deadline - time.monotonic()) * 1000) - 100))
        result = self.call("desktop_snapshot", {
            "window_id": wid, "interactive_only": bool(args.get("interactive_only", True)),
            "compact": True, "max_depth": 9, "timeout_ms": ms,
        }, deadline, permitted)
        # The native engine has a single current snapshot namespace.
        self.refs.clear(); self.contexts.clear()
        if result.get("ok"):
            data=result.get("data",{})
            win=data.get("window",{})
            if win.get("id")!=wid or _is_hub(win):
                return {"ok":False,"error":"Unexpected or protected snapshot target"}
            tree=data.get("tree",{})
            collect_refs(tree,self.refs,wid)
            tabs=selected_tabs(tree)
            for n in nodes(tree):
                ref=n.get("ref_id")
                if ref in self.refs:
                    self.contexts[ref]={"window":wid,"title":win.get("title",""),"tabs":tabs,"signature":signature(n),"focused":"focused" in (n.get("states") or [])}
        return result

    def foreground_matches(self,wid,deadline,permitted):
        # Fast local check for Windows HWND-backed IDs, with a native inventory fallback.
        if os.name=="nt" and re.fullmatch(r"w-[0-9]+",wid):
            try:
                u=ctypes.windll.user32
                u.GetForegroundWindow.restype=ctypes.c_void_p
                if u.GetForegroundWindow()==int(wid[2:]): return True
            except (OSError,ValueError,AttributeError): pass
        result=self.windows(deadline,permitted)
        return result.get("ok") and any(w.get("id")==wid and w.get("is_focused") for w in result.get("data",[]))

    def type_preflight(self,owner,ref,deadline,permitted):
        previous=self.contexts.get(ref)
        if not previous or not self.foreground_matches(owner,deadline,permitted):
            return None,{"ok":False,"error":"Target window lost focus; no text sent. Focus the observed element and take a fresh snapshot."}
        # Re-resolve only BEFORE dispatch, from a current snapshot. Never retry a sent mutation.
        fresh=self.snapshot({"window_id":owner,"interactive_only":True},deadline,permitted)
        if not fresh.get("ok"):
            return None,{"ok":False,"error":"Preflight inspection failed; no text sent","inspection":fresh}
        candidates=[r for r,c in self.contexts.items() if c["window"]==owner and c["title"]==previous["title"] and c["tabs"]==previous["tabs"] and c["signature"]==previous["signature"] and c["focused"]]
        if len(candidates)!=1:
            return None,{"ok":False,"error":"Target or active tab changed, or element is not focused; no text sent","inspection":fresh}
        if not self.foreground_matches(owner,deadline,permitted):
            return None,{"ok":False,"error":"Foreground changed during preflight; no text sent","inspection":fresh}
        return candidates[0],None

    def execute(self, operation, args, deadline, permitted, *, headed=None):
        acquired = self.lock.acquire(timeout=max(0, deadline - time.monotonic()))
        if not acquired:
            return {"ok": False, "error": "Native engine busy; do not automatically retry input"}
        try:
            self.check(deadline, permitted)
            if headed is not None and bool(headed) != self.headed:
                self.close()  # Invalidate old refs when changing the interaction policy.
                self.headed = bool(headed)
            if operation == "native_status":
                return bounded(self.call("desktop_status", {}, deadline, permitted))
            if operation == "native_windows":
                return bounded(self.windows(deadline, permitted))
            if operation == "native_snapshot":
                return bounded(self.snapshot(args, deadline, permitted))
            if operation not in ("native_click", "native_type", "native_focus", "native_select", "native_select_all"):
                return {"ok": False, "error": "Unsupported native operation"}
            ref = args.get("ref_id", "")
            if not isinstance(ref, str) or not REF.fullmatch(ref):
                return {"ok": False, "error": "Invalid qualified ref"}
            owner = self.refs.get(ref)
            if not owner:
                return {"ok": False, "error": "Unknown or superseded ref; take a new native snapshot"}
            expected = args.get("window_id", "")
            if expected and expected != owner:
                return {"ok": False, "error": "Ref does not belong to requested window"}
            ms = min(2200, max(100, int((deadline - time.monotonic()) * 1000) - 100))
            call_args = {"ref_id": ref, "timeout_ms": ms}
            if operation == "native_type":
                content = args.get("text", "")
                if not isinstance(content, str) or not 1 <= len(content) <= 16000 or any(ord(c) < 32 and c not in '\n\r\t' for c in content):
                    return {"ok": False, "error": "Expected 1-16000 characters of literal text"}
                current,error=self.type_preflight(owner,ref,deadline,permitted)
                if error: return bounded(error)
                call_args["ref_id"]=current
                call_args["timeout_ms"]=min(2200,max(100,int((deadline-time.monotonic())*1000)-100))
                call_args["text"] = content
            tool = {"native_click":"desktop_click", "native_type":"desktop_type",
                    "native_focus":"desktop_focus", "native_select":"desktop_select",
                    "native_select_all":"desktop_press"}[operation]
            if operation in ("native_focus", "native_select", "native_select_all"):
                if not self.foreground_matches(owner,deadline,permitted):
                    return {"ok":False,"error":"Target window is not foreground"}
                self.start(deadline,permitted)
                if tool not in self.names:
                    return {"ok":False,"error":"Installed native engine does not expose "+tool}
                previous=self.contexts.get(ref)
                if not previous:
                    return {"ok":False,"error":"Take a fresh snapshot"}
                fresh=self.snapshot({"window_id":owner,"interactive_only":True},deadline,permitted)
                candidates=[r for r,c in self.contexts.items() if c["window"]==owner and c["title"]==previous["title"] and c["tabs"]==previous["tabs"] and c["signature"]==previous["signature"]]
                if not fresh.get("ok") or len(candidates)!=1 or not self.foreground_matches(owner,deadline,permitted):
                    return {"ok":False,"error":"Target changed before selection","inspection":fresh}
                call_args["ref_id"]=candidates[0]
                if operation == "native_select":
                    value=args.get("value","")
                    if not isinstance(value,str) or not 1<=len(value)<=500 or any(ord(c)<32 for c in value):
                        return {"ok":False,"error":"Supply the observed option name or value"}
                    call_args["value"]=value
                elif operation == "native_select_all":
                    current=self.contexts[candidates[0]]
                    if not current["focused"] or current["signature"][0] not in ("textfield","textarea","edit"):
                        return {"ok":False,"error":"Focus the observed editable field first"}
                    # Only this fixed shortcut is exposed; never accept arbitrary key combos.
                    call_args={"combo":"ctrl+a","window_id":owner}
            if operation == "native_type" and ("\n" in content or "\r" in content or "\t" in content):
                self.start(deadline, permitted)
                if "desktop_set_value" not in self.names:
                    return {"ok": False, "error": "Native semantic text replacement is unavailable"}
                tool = "desktop_set_value"
                props = self.schemas.get(tool, {}).get("properties", {})
                if "value" in props:
                    call_args["value"] = call_args.pop("text")
                elif "text" not in props:
                    return {"ok": False, "error": "Unsupported semantic text schema"}
            action = self.call(tool, call_args, deadline, permitted)
            # Invalidate refs from the affected window regardless of the action's success.
            self.refs.clear(); self.contexts.clear()
            result = {"ok": bool(action.get("ok")), "action": action}
            if not action.get("ok"):
                result["next"]="Input failed or uncertain; inspect before retrying."
            if args.get("inspect_after", True):
                try:
                    self.check(deadline, permitted)
                    post = self.snapshot({"window_id": owner, "interactive_only": True}, deadline, permitted)
                    result["inspection"] = post
                    if not post.get("ok"):
                        result["next"] = "Inspection failed. Observe again before additional input."
                except Exception:
                    result["next"] = "Inspection deadline or permission reached. Observe again before additional input."
            return bounded(result)
        except (TimeoutError, PermissionError, EOFError, OSError, RuntimeError) as exc:
            self.close()
            return {"ok": False, "error": str(exc)[:240], "next": "Inspect before retrying; an already dispatched action may have occurred"}
        finally:
            self.lock.release()


def _is_hub(window):
    return str(window.get("title", "")).startswith("Desktop Agent Hub |")


def nodes(node):
    if not isinstance(node,dict): return
    if node.get("protected"): return
    yield node
    for child in node.get("children",[]): yield from nodes(child)

def selected_tabs(tree):
    return tuple((n.get("name"),n.get("role")) for n in nodes(tree) if n.get("role")=="tab" and "selected" in (n.get("states") or []))

def signature(node):
    # Compare visible identity and observed value; no guessed or synthesized reference.
    return (node.get("role"),node.get("name"),node.get("value"))


def collect_refs(node, refs, window_id):
    if not isinstance(node, dict):
        return
    role = str(node.get("role", "")).lower()
    states = [str(x).lower() for x in (node.get("states") or [])]
    protected = ("password" in role or "password" in states or "protected" in states
                 or node.get("is_password") is True or node.get("protected") is True)
    if protected:
        node.pop("value", None)
        node.pop("text", None)
        node.pop("ref_id", None)
        node["protected"] = True
        return
    ref = node.get("ref_id")
    if isinstance(ref, str) and REF.fullmatch(ref):
        refs[ref] = window_id
    for child in node.get("children", []):
        collect_refs(child, refs, window_id)


def bounded(result):
    if len(json.dumps(result, ensure_ascii=True).encode("utf-8")) > MAX_REPLY:
        # Never turn an executed mutation into an apparent failure that invites retry.
        if result.get("ok") and "action" in result:
            return {"ok": True, "action": {"ok": True}, "next": "Action completed; inspection too large. Request a more focused snapshot."}
        return {"ok": False, "error": "Native JSON response too large; request interactive elements or a smaller window"}
    return result


_engine = Engine()
atexit.register(_engine.close)


def execute(operation, args, deadline, permitted, *, headed=False):
    return _engine.execute(operation, args, deadline, permitted, headed=headed)
