# Zoo Mode

Zoo Mode is a standalone NeoForge client mod for Minecraft **26.4** that lets an AI operate a
normal, visible Minecraft client through a loopback HTTP control plane while local keyboard and
mouse input is isolated. It adds no gameplay content.

> **Version 0.1.0.** Zoo Mode is a development tool for local, visible clients; it is not a
> gameplay mod.

> **快速开始（中文）**：需要 Minecraft 26.4、NeoForge 26.4.0.25-beta 和 Java 25。在项目根目录运行
> `./gradlew runClient`（Windows：`gradlew.bat runClient`），进入世界并等待 `inputLocked=true`，
> 再通过 `run/zoo-mode/control.json` 中的地址和令牌调用 HTTP API。请先阅读下方的安全边界。

Base: Minecraft **26.4**, NeoForge **26.4.0.25-beta**, JDK **25**, Gradle **9.2.1**,
ModDevGradle **2.0.150**. Mod id `zoomode`, package `net.naive.zoomode`, version **0.1.0**,
license **AGPL-3.0-only**.

## What it does

- Runs a normal, visible Minecraft client that the player can watch.
- Starts a **loopback-only** HTTP server (`127.0.0.1`, default port 25567, bearer-token protected)
  and publishes the base URL, port, and token in `<gameDir>/zoo-mode/control.json`.
- Locks local input once a world has loaded: a transparent, non-pausing lock screen plus event
  guards consume local keyboard and mouse input. The lock releases when the world is left or the
  client shuts down.
- Lets the AI read status and health, submit vanilla commands, take Minecraft-native screenshots,
  and request a clean client quit through the HTTP API.
- Starts and stops the control server from the normal client lifecycle. The runtime closes the
  HTTP server on shutdown so its non-daemon dispatcher thread cannot keep the JVM alive.

There are **no separate teleport/look endpoints**; movement and look use ordinary vanilla commands.
The AI has the command permissions of the in-game player, so treat the ability to type any command
as a real capability, not a sandbox.

## Requirements

- Minecraft **26.4**
- NeoForge **26.4.0.25-beta**
- Java **25**
- Gradle **9.2.1** (the wrapper is included)

## Build

Java 25 is required. No machine-specific JDK path is pinned, so set `JAVA_HOME` to a JDK 25
installation before building:

```bash
export JAVA_HOME=/path/to/jdk-25
./gradlew build
```

On Windows:

```bat
set JAVA_HOME=C:\path\to\jdk-25
gradlew.bat build
```

`build` compiles the mod, runs the JUnit test suite, and produces
`build/libs/zoomode-0.1.0.jar`. The first build downloads NeoForge and decompiles Minecraft and may
take several minutes. The jar is a local build output and is not committed.

## Run

The supported launch path is the NeoForge development client:

```bash
./gradlew runClient
```

The development run sets the mode gate from the Gradle property `zooMode` (default `true`). This is
equivalent to the JVM property `-Dzoomode.enabled=true`. Another development client that loads the
built jar must set `-Dzoomode.enabled=true` itself. Zoo Mode has no config file.

- `-PzooPort=<n>` overrides the HTTP port for the run (`0` = ephemeral; read the actual port from
  the discovery file). The JVM property is `zoomode.http.port`; invalid values leave the mode off.
- QuickPlay opens `run/saves/zoo_smoke` by default when that folder exists; override with
  `-PzooWorld=<save-folder>`. A missing world falls back to the title screen. The input lock only
  engages after a world loads.

## Control plane

Discovery is written atomically to `<gameDir>/zoo-mode/control.json` as soon as the HTTP server
starts (before world entry). It contains `baseUrl`, `host`, `port`, `token`, `pid`, `startedAt`,
`gameDirectory`, `discoveryFile`, and the constants `schema=1`, `kind=zoo-mode-control`, and
`apiVersion=1`. The per-run bearer token is only in this file and is never logged.

Every endpoint requires `Authorization: Bearer <token>` (including `health`). The `Host` header
must name `127.0.0.1` or `localhost`.

| Method | Path | Purpose |
|---|---|---|
| GET | `/v1/health` | cached liveness and readiness; answers before world entry |
| GET | `/v1/status` | fresh status snapshot (world/player, mode, input lock/counters, tick/frame counters) |
| POST | `/v1/command` | `{"command":"..."}`; 202 means handed to Minecraft, not server-executed |
| POST | `/v1/screenshot` | optional `{"name":"..."}`; Minecraft-native PNG in `<gameDir>/screenshots/` |
| POST | `/v1/quit` | returns 200, then schedules a clean `Minecraft.stop()` |

Wait for **`ready=true` and `inputLocked=true`** (state `in_game`) before issuing the first command.
The lock is applied on the first client tick after the loading screen disappears; health can be
reachable earlier by design.

Use an HTTP client on the machine that runs the client. A Windows client's loopback listener is not
reachable directly from a WSL guest, so run the HTTP client on Windows in that setup. For example,
from Windows PowerShell:

```powershell
$discovery = Get-Content run/zoo-mode/control.json | ConvertFrom-Json
Invoke-RestMethod -Headers @{ Authorization = "Bearer $($discovery.token)" } "$($discovery.baseUrl)/v1/status"
```

## Safety boundaries

- **No OS input injection, ever.** No SendInput, AutoHotkey, SendKeys, xdotool, Java Robot, or
  synthetic OS mouse/keyboard events. Game actions use Minecraft's own command, screenshot, and
  shutdown APIs.
- **No OS screen capture or window automation.** Screenshots come from Minecraft's own render target.
- The window must stay **visible, non-minimized, and at unchanged resolution**. Headless, offscreen,
  hidden/minimized-window support, VMs/separate desktops, and resolution changes are out of scope.
  Correctness is the developer's responsibility; v0 may be fragile.
- The input lock never replaces loading or connection screens; it engages after the loading screen
  disappears. While locked, death, disconnect, and other non-lock screens are vetoed, so a player
  cannot use the death-respawn UI. Controller mods and direct-input mods are outside the v0 lock.
  Wait for `ready=true` and `inputLocked=true` before driving the client.
- Control is loopback-only. Do not add remote access, forwarded ports, or WSL mirrored networking.
- Leaving the world unlocks local input; the control server stays up but commands fail without a
  player or world. There is no unlock/join-world HTTP route.

## Project layout

```text
src/main/java/net/naive/zoomode/    Mod entry point and runtime
  client/                           Client lifecycle and runtime
  config/                           Configuration constants
  control/                          Transport-independent control types and HTTP server
  control/http/                     Loopback HTTP server
  control/minecraft/                Minecraft command/screenshot/quit adapter
  input/                            Input-lock screen and event guards
src/main/resources/META-INF/        Mod metadata
src/test/java/                      JUnit tests (transport-only; no client launch)
```

## Project information

| Item | Value |
|---|---|
| Mod id | `zoomode` |
| Version | `0.1.0` |
| Author | Slarper |
| Minecraft | `26.4` |
| NeoForge | `26.4.0.25-beta` |
| Java | `25` |
| Gradle | `9.2.1` |
| License | AGPL-3.0-only |

## License

Zoo Mode is licensed under the **GNU Affero General Public License v3.0 only**
(AGPL-3.0-only). See [LICENSE](LICENSE).

Copyright (C) 2026 Slarper.

Files derived from the NeoForged MDK template retain their MIT license; see
[TEMPLATE_LICENSE.txt](TEMPLATE_LICENSE.txt).

## Links

- Source: <https://github.com/Slarper/zoo-mode>
- Releases: <https://github.com/Slarper/zoo-mode/releases>
- Issues: <https://github.com/Slarper/zoo-mode/issues>
