# Windows client (v0.19)

Run from source on Windows with Python 3.13:

```powershell
py -m pip install -r requirements.txt
py main.py
```

For native accessibility, install the upstream Agent Desktop engine (the tested version is 1.4.0). On a build machine with Node/npm, use `npm install -g agent-desktop@1.4.0`. The client prefers the native Windows executable. The build script requires a standalone native executable, not a Node launcher.

## Single-file EXE

Run `build_exe.bat`. PyInstaller embeds Python, Qt, crypto and the native Agent Desktop executable. It builds in a temporary staging directory and runs an offline smoke test with restricted PATH and temporary app-data directories. A successful build writes `dist/standalone-test.json` and prints the final EXE path. If the previous EXE is running, the new one receives a unique filename.

End users should not need Python, Node.js or npm installed. The v0.19 build passed the restricted-PATH smoke test on Windows; a clean Windows VM test remains recommended. The binary is unsigned. Review upstream Apache-2.0 engine attribution and bundled-library redistribution obligations before publishing.

## Setup

Enter your own server URL and API key. Configuration is stored separately in `%LOCALAPPDATA%/DesktopAgentHub/config.ini`. The first run uses example placeholders and all remote permissions off. Remembered keys use Windows DPAPI. Saved permissions are tied to the exact endpoint and device credential; use the switches to revoke them. Closing settings hides the app to the tray, and Quit exits it.

Use only a private trusted gateway and an authenticated TLS endpoint. File access is broad under the logged-in account; disable it when not needed. Keep config.ini private.

## Tests

`py -m unittest test_file_actions test_native_actions`

The build also runs the packaged application's `--self-test` mode (Qt rendering, encryption, websocket imports, and bundled engine status).
