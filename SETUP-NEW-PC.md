# Redmine for Claude Desktop: Quick Setup (Windows)

Use Redmine from Claude Desktop. Takes about 5 minutes.

## You need
1. **Claude Desktop** installed and signed in.
2. **Java 21 or newer.** Check with `java -version` in PowerShell. If missing, install JDK 21 from https://adoptium.net/ and tick **Add to PATH**.
3. **Your own Redmine API key.** Redmine → **My account** → right side **API access key** → **Show** → copy. Never use someone else's key.
4. Two files from the project owner: `redmine-mcp-server-1.0.0.jar` and `setup.ps1`.
5. Company network or VPN, so you can open Redmine.

## Setup (3 steps)

**1. Put both files in one permanent folder**, for example `C:\tools\redmine-mcp`. Don't move them later.

**2. Open PowerShell in that folder and run:**
```powershell
powershell -ExecutionPolicy Bypass -File .\setup.ps1
```
Paste your API key when asked (it stays hidden). The script checks Java, tests your key, and configures Claude Desktop for you.

**3. Fully quit Claude Desktop** (system tray icon → **Quit**), then open it again.

## Use it

Open a new chat in Claude Desktop and ask, for example:
- "List my Redmine projects."
- "Show open issues in project `<name>`."
- "Show issue #1234 with its comments."

## Allow editing (optional)

By default it is **read-only**. To let Claude create or change issues, run the script again with `-EnableWrite`:
```powershell
powershell -ExecutionPolicy Bypass -File .\setup.ps1 -EnableWrite
```
Claude always shows a preview and asks you before any change. In Claude Desktop's approval popup, **do not choose "Always allow"** for the write tools.

## Problems?

| Problem | Fix |
|---|---|
| "Java not found" or "Java 21 required" | Install JDK 21, open a **new** PowerShell, run again. Or add `-JavaPath "C:\path\to\jdk-21\bin\java.exe"`. |
| "Could not validate the key" | Check VPN, and that the key is yours and copied fully. Ask a Redmine admin to enable **Administration → Settings → API → Enable REST web service**. |
| `redmine` not shown in Claude | You must fully quit Claude Desktop (tray icon → Quit) and reopen it. |
| "Access denied (403)" | Your Redmine user doesn't have permission for that project. |
| Changed your API key | Run `setup.ps1` again with the new key. |

Logs: Claude Desktop → Settings → Developer → open the logs folder → `mcp-server-redmine.log`.

Your key is saved only on your PC, in `C:\Users\<you>\AppData\Roaming\Claude\claude_desktop_config.json`. Keep it private.

---

## For the project owner

- Send teammates only the JAR, `setup.ps1` and this file. The JAR was rebuilt on 2026-11-18 with no API key inside. A JAR built before that contains the old key, so never share one.
- Rebuild after code changes: `.\mvnw.cmd clean package` produces `target\redmine-mcp-server-1.0.0.jar`.
- Reset your own Redmine API key, since the old one was in earlier JARs and source files. Then run `setup.ps1` on your PC.
- `setup.ps1` options: `-EnableWrite`, `-Rebuild`, `-JavaPath`, `-JarPath`, `-RedmineUrl`, `-ApiKey` (non-interactive), `-SkipValidation`.
