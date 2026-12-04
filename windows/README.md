# Windows client (v0.21)

Run from source on Windows with Python 3.13:

```powershell
py -m pip install -r requirements.txt
py main.py
```

For native accessibility, install the upstream Agent Desktop engine (the tested version is 1.4.0). On a build machine with Node/npm, use `npm install -g agent-desktop@1.4.0`. The client prefers the native Windows executable. The build script requires a standalone native executable, not a Node launcher.

## Single-file EXE

Run `build_exe.bat`. PyInstaller embeds Python, Qt, crypto and the native Agent Desktop executable. It builds in a temporary staging directory and runs an offline smoke test with restricted PATH and temporary app-data directories. A successful build writes `dist/standalone-test.json` and prints the final EXE path. If the previous EXE is running, the new one receives a unique filename.

End users should not need Python, Node.js or npm installed. The v0.19 build passed the restricted-PATH smoke test on Windows; v0.20 must be rebuilt and verified on Windows before distribution. A clean Windows VM test remains recommended. The binary is unsigned. Review upstream Apache-2.0 engine attribution and bundled-library redistribution obligations before publishing.

## Setup

Enter your own server URL and API key. Configuration is stored separately in `%LOCALAPPDATA%/DesktopAgentHub/config.ini`. The first run uses example placeholders and all remote permissions off. Remembered keys use Windows DPAPI. Saved permissions are tied to the exact endpoint and device credential; use the switches to revoke them. Closing settings hides the app to the tray, and Quit exits it.

Use only a private trusted gateway and an authenticated TLS endpoint. File access is broad under the logged-in account; disable it when not needed. Keep config.ini private.

## Tests

`py -m unittest test_file_actions test_native_actions`

The build also runs the packaged application's `--self-test` mode (Qt rendering, encryption, websocket imports, and bundled engine status).

## Full CMD access (v0.20)

In Permissions, enable **Full CMD access** and explicitly accept the warning. This is separate from desktop and file access, and is off until the user grants it. It is stored for the current server and device credential, and can be revoked using the switch. Disconnecting or changing the endpoint/key revokes active command authorization as appropriate. Turning off remote desktop control also disables terminal access.

This permission is powerful: it allows the trusted private gateway to execute CMD commands under the Windows account running the client, including running programs and modifying or deleting data accessible to that account. It does not automatically request elevation. It is not a sandbox or a per-command approval system. Do not grant access to an untrusted gateway or user.

The server exposes `agent_terminal` to open a visible CMD or PowerShell window and `agent_command` to run a noninteractive CMD command line and return stdout, stderr, exit code, duration and timeout status. Full CMD syntax is supported; requests are bounded by the current ten-second transport deadline and output limits. The working directory defaults to the current user's home directory. A command can have side effects even if it times out. The implementation uses a Windows Job Object to stop attached subprocesses on completion or revocation; it is not a guarantee of undoing actions or stopping processes outside that job. Do not automatically retry uncertain commands.

The new terminal implementation has passed source syntax and command-validation tests, but real Windows command execution is pending the v0.20 build and local permission grant.

## Automated releases

Changes merged into `main` under `windows/` trigger the Windows release workflow. The build must pass the standalone smoke test before GitHub publishes `DesktopAgentHub.exe`, its SHA-256 checksum and the test report. Check the [Actions](https://github.com/persamplex/desktop-agent-mcp/actions) page for build progress and [Releases](https://github.com/persamplex/desktop-agent-mcp/releases) for completed builds. A local `git pull` by itself does not trigger GitHub Actions.


Start a task with agent_task_start before using remote control tools. The island displays the task label between actions and returns to idle after agent_task_end. The hub renews the lease when a command is accepted.
