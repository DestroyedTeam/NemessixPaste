---
outline: deep
---

# Command-Line Interface

NemessixPaste ships with a command-line client that talks to the NemessixPaste application running on the same machine — the desktop app, or the [headless daemon](#headless-daemon-linux-servers) on a server without a graphical session. Use it to copy, paste, search, and manage your pasteboard history from the terminal and from shell scripts.

The CLI is a thin client: every command goes through the local NemessixPaste application (over a Unix domain socket), so the terminal always sees the same history, tags, and devices as the UI, and text copied from the CLI syncs to your other devices like any other paste.

## Installation

The CLI binary is bundled with every desktop package. What differs per platform is how it gets on your `PATH`:

| Platform | Terminal command | PATH setup |
|---|---|---|
| macOS | `nemessixpaste` | On first launch the app offers to install the command; you can also install or repair it any time from **Extensions → Command Line** in the app. This creates a `/usr/local/bin/nemessixpaste` symlink. |
| Windows (installer; Store publishing is not configured) | `nemessixpaste-cli` | Automatic. The package registers a `nemessixpaste-cli` execution alias (`nemessixpaste` is reserved for launching the GUI). |
| Linux (deb) | `nemessixpaste` | Automatic. The package installs a `/usr/bin/nemessixpaste` symlink. |
| Linux (tarball) | `nemessixpaste` | Manual: link `<install-dir>/lib/app/bin/nemessixpaste-cli` into your `PATH`, e.g. `sudo ln -s <install-dir>/lib/app/bin/nemessixpaste-cli /usr/local/bin/nemessixpaste`. |
| Windows (zip) | `nemessixpaste-cli` | Manual: add the extracted `app\bin\` directory to your `PATH`. |
| Linux (AppImage) | — | The binary is bundled at `bin/nemessixpaste-cli` inside the image, but the mount path changes on every run, so a stable symlink is not possible. Prefer the deb or tarball if you want the CLI. |

The examples below use `nemessixpaste`; on Windows substitute `nemessixpaste-cli`.

## Commands

| Command | Description |
|---|---|
| `status` | Show whether the app is running, plus version, device and paste counts. Never auto-starts the app. |
| `paste [id]` | Show the most recent paste, or a specific paste by ID. Image pastes render inline in terminals that support it (iTerm2, WezTerm, Kitty, Ghostty) and always list their stored file paths. |
| `history [query]` | List recent paste history, or search it when query words are given. Filters mirror the search window: `--type` (repeat for several), `--tag`, `--sort newest\|oldest`, plus `--limit` and `--format`. |
| `pick [query]` | Full-screen interactive picker: type to fuzzy-filter, ↑/↓ to select, Enter copies the selected paste (any type) via NemessixPaste. Ctrl-E edits it in `$EDITOR`; Ctrl-T/Ctrl-G open a type/tag selector bar where ←/→ choose a value live; Ctrl-S toggles the sort order; Tab toggles a preview panel (image pastes render their first image inline, size-capped, on iTerm2/WezTerm/Kitty/Ghostty); `?` shows help; Esc cancels (exit code 130). |
| `copy [text]` | Copy text via NemessixPaste: stores it in history and syncs it to your devices; the system clipboard is set when the desktop app (not the headless daemon) is running. Reads stdin when piped. |
| `edit [id]` | Open the most recent paste (or a specific paste by ID) in `$VISUAL`/`$EDITOR` and update it in place: the paste keeps its ID, type, and tags. HTML/RTF edit their source markup and stay HTML/RTF, links edit the URL, colors edit the `#RRGGBBAA` value. Saving without changes updates nothing. Like editing inside the app, the change is not re-synced to devices that already received the original. |
| `delete <id>` | Delete a paste by ID. |
| `devices` | List paired devices and their connection state. |
| `pair` | Pair with a nearby device by entering the code it displays (see [Pairing from the terminal](#pairing-from-the-terminal)). |
| `token` | Show this device's 6-digit pairing code while another device is pairing with it — the acceptor-side counterpart of `pair`, needed when this machine runs the headless daemon. `--wait` blocks until a pairing request arrives (`--timeout` seconds, default 600). |
| `config` | View configuration; `config set <key> <value>` changes it. |
| `tags` | Manage paste tags (`create`, `delete`). |
| `version` | Show the CLI version. |
| `watch` | Stream new pastes as they arrive — including entries synced from other devices — one per line, until interrupted. Filters: `--type` (repeat for several), `--tag`; `--format line\|json\|id`. |

The most common commands have single-letter aliases: `c` = `copy`, `p` = `paste`, `h` = `history`.

Global options:

- `--json` — machine-readable JSON output for any command.
- `--start` / `--no-start` — when the app is not running, launch it without asking / never launch it. The default is to ask on an interactive terminal, and to fail fast with exit code 3 otherwise (a script is never blocked waiting for input).

Run `nemessixpaste --help` or `nemessixpaste <command> --help` for the full reference.

## Piping and scripting

The CLI is built to compose with other tools. Prompts and progress messages go to stderr, so stdout stays clean for pipes.

Copy from a pipe — when input is piped and no command is given, the CLI behaves as `copy`, so the command name can be dropped entirely:

```sh
git log -1 --format=%H | nemessixpaste
cat notes.md | nemessixpaste
history | grep test | nemessixpaste copy   # the explicit form works the same
```

Print only the paste content (no decoration), for piping onward. `--raw` reproduces the content exactly as stored — HTML/RTF pastes print their source markup; `--summary` prints the plain-text rendering instead:

```sh
nemessixpaste paste --raw | pbcopy
nemessixpaste paste --raw --no-newline > snippet.html
nemessixpaste paste --summary            # HTML/RTF converted to plain text
```

For an image paste, `--raw` dumps the stored image bytes, so a screenshot copied on any device can be piped straight into a file or another tool. This works for single-image pastes; a paste containing several images fails with the list of stored file paths instead:

```sh
nemessixpaste paste --raw > screenshot.png
nemessixpaste paste --raw | magick - -resize 50% small.png
```

On Windows, redirect through cmd — `cmd /c "nemessixpaste-cli paste --raw > shot.png"` — or use PowerShell 7.4+. Windows PowerShell 5.1's `>` re-encodes native command output as UTF-16 text and corrupts binary data.

List and bulk-process history:

```sh
# One paste ID per line — combine with xargs
nemessixpaste history --format id | xargs -n1 nemessixpaste delete

# Search with filters — query words need no quotes
nemessixpaste history TODO --type text --sort oldest

# JSON output — combine with jq
nemessixpaste history TODO --format json | jq '.items[].preview'
```

React to new pastes as they arrive — `watch` streams every new entry (a copy on this machine, a `nemessixpaste copy`, or an entry synced from another device) and runs until interrupted. Existing history is not replayed; the stream starts at "now". The default output is one sanitized line per paste (its text content; for links, the URL). It is a live feed, not a durable queue — events that arrive while the CLI is not running are not delivered later:

```sh
# Download every video link copied on any of your devices
nemessixpaste watch --type link | xargs -n1 yt-dlp

# Full metadata as one JSON object per line
nemessixpaste watch --format json | jq '.preview'

# Exact bytes: take IDs from the stream and fetch each paste raw
nemessixpaste watch --format id | while read -r id; do
  nemessixpaste paste "$id" --raw > "paste-$id.txt"
done
```

### Exit codes

Scripts can rely on:

| Code | Meaning |
|---|---|
| 0 | Success |
| 1 | Error (request failed, paste not found, ...) |
| 2 | Usage error (unknown option, missing argument, ...) |
| 3 | NemessixPaste is not running (or still starting) |

For example, `nemessixpaste status` (which never auto-starts the app) makes a convenient health check:

```sh
if ! nemessixpaste status > /dev/null; then
  echo "NemessixPaste is not ready"
fi
```

## Pairing from the terminal

`nemessixpaste pair` pairs this machine with another NemessixPaste device without touching the UI — the flow every other sync feature builds on:

1. The command lists nearby unpaired devices discovered on the local network (plus devices that are already known but not yet trusted). Pick one by number, or skip the list with `--target <app-instance-id>`.
2. The target device displays a 6-digit code — in the app UI on desktop and mobile, or via `nemessixpaste token` when the target runs the headless daemon. Confirm on that device if it asks.
3. Type the code in the terminal (input is hidden). On success the two devices trust each other and start syncing.

Pairing is a human confirmation by design, so `pair` requires an interactive terminal — piping input into it is a usage error. You get up to 5 code attempts per session; on normal exit the CLI cancels an in-progress session, and a session orphaned by an interrupt (Ctrl-C) is reclaimed by a server-side timeout.

If the device list comes up empty, make sure NemessixPaste is running on the other device, both machines are on the same network, and multicast/mDNS traffic is not blocked by a firewall.

### Pairing with a headless daemon

When the device being paired *with* has no screen — it runs the headless daemon — its pairing code is shown by `nemessixpaste token` on that machine instead of a dialog:

```sh
# On the daemon machine (e.g. over SSH), before or during pairing:
nemessixpaste token --wait

# On the other machine, start pairing as usual (terminal or app UI),
# then type the code the daemon machine printed.
nemessixpaste pair
```

The code goes to stdout on its own line (`CODE=$(nemessixpaste token)` works in scripts); all explanatory text goes to stderr. Without `--wait` the command reports the code only if a pairing attempt is already in progress, and exits with code 1 otherwise.

## Headless daemon (Linux servers)

NemessixPaste also runs on machines without a graphical session — a Linux server over SSH, for example. It is the same application started in headless mode (`--headless`): full sync engine, paste history database, and CLI endpoint, but no window and no system-clipboard access. `nemessixpaste copy` on such a machine adds the content straight to history and syncs it to your paired devices; `nemessixpaste paste --raw` fetches what you copied elsewhere.

Headless mode is auto-detected: on a machine with no `DISPLAY`/`WAYLAND_DISPLAY` the app enters it even without the flag.

### Getting started

There are two mutually exclusive ways to run the daemon: let the CLI launch it on demand (this section), or have systemd supervise it ([next section](#running-as-a-systemd-user-service)). Pick one — if you want the daemon supervised and started at boot, skip the CLI launch and set up the systemd unit directly.

For the on-demand path: install the deb (or unpack the tarball) as described in [Installation](#installation), then run any command that needs the daemon (`status` is the one exception — it never auto-starts):

```sh
nemessixpaste history
```

When the daemon is not running, the CLI offers to start it (or use `--start` to skip the question; scripts get exit code 3 instead of a prompt). Then pair with your other devices:

```sh
nemessixpaste pair
```

The GUI and the daemon are one peer: they share the same data directory and single-instance lock, so exactly one of them runs per user at a time.

### Running as a systemd user service

For a server you want the daemon supervised and started at boot. The daemon is per-user (its data and socket live in your home directory), so use a systemd **user** unit, not a system one.

If a CLI-launched (unmanaged) daemon is already running, stop it **before** enabling the unit — the two are the same single-instance daemon, so each systemd start attempt would otherwise die against the instance lock and `Restart=on-failure` would keep retrying:

```sh
kill "$(cat ~/.local/share/.nemessixpaste/nemessixpaste.pid)"   # graceful shutdown (SIGTERM)
```

Create `~/.config/systemd/user/nemessixpaste.service`:

```ini
[Unit]
Description=NemessixPaste headless daemon

[Service]
# deb install path; for a tarball use <install-dir>/bin/NemessixPaste
ExecStart=/usr/lib/nemessixpaste/bin/NemessixPaste --headless
Restart=on-failure

[Install]
WantedBy=default.target
```

Enable it, and allow it to run while you are not logged in:

```sh
systemctl --user daemon-reload
systemctl --user enable --now nemessixpaste
sudo loginctl enable-linger "$USER"   # start at boot, keep running after logout
```

There is deliberately no `daemon start/stop` CLI subcommand: `systemctl --user stop nemessixpaste` (or plain SIGTERM) shuts the daemon down gracefully, and `nemessixpaste status` reports whether it is running.

Once systemd owns the daemon, keep it that way: if the unit is stopped and a CLI command offers to start NemessixPaste, decline (or run with `--no-start`) and use `systemctl --user start nemessixpaste` instead, so the daemon stays supervised.

### macOS (launchd)

A headless macOS machine is rare, but the equivalent is a LaunchAgent. Only use this on a Mac where the desktop app never runs: the app and the daemon are one peer sharing a single-instance lock, so with the GUI running launchd would keep restarting the daemon into that lock. Create `~/Library/LaunchAgents/com.destroyedteam.nemessixpaste.daemon.plist`:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>com.destroyedteam.nemessixpaste.daemon</string>
  <key>ProgramArguments</key>
  <array>
    <string>/Applications/NemessixPaste.app/Contents/MacOS/NemessixPaste</string>
    <string>--headless</string>
  </array>
  <key>RunAtLoad</key><true/>
  <key>KeepAlive</key><true/>
</dict>
</plist>
```

Then `launchctl load ~/Library/LaunchAgents/com.destroyedteam.nemessixpaste.daemon.plist`.

### Troubleshooting

- `nemessixpaste status` shows whether the daemon is up; exit code 3 means not running.
- Logs are written to `~/.local/share/.nemessixpaste/logs/` (on macOS: `~/Library/Application Support/NemessixPaste/logs/`).
- A second instance refuses to start with an error on stderr and a non-zero exit — that includes trying to start the daemon while the desktop app is running (the GUI and the daemon are one peer per user).
- Device discovery needs mDNS/multicast on the local network; if `nemessixpaste pair` finds nothing, check the firewall and that both machines share a network segment.

## Shell completion

The CLI can generate completion scripts for bash, zsh, and fish:

```sh
# bash (~/.bashrc)
source <(nemessixpaste --generate-completion bash)

# zsh (~/.zshrc)
source <(nemessixpaste --generate-completion zsh)

# fish
nemessixpaste --generate-completion fish > ~/.config/fish/completions/nemessixpaste.fish
```

## Colors

Human-readable output uses a few colors (paste types, device states, app status). Colors are automatically disabled when output is not a terminal, and the [`NO_COLOR`](https://no-color.org) environment variable is respected.

## Development

To test the CLI against a development app instance without packaging a release build:

```sh
# Terminal 1: start the dev app (its user-data dir is app/.user)
./gradlew app:run

# Terminal 2: run the debug CLI against it
./gradlew :cli:run --args="history -n 5"
```

The `:cli:run` task links the host's debug executable and points it at `app/.user`, so the CLI discovers the dev instance's `cli-endpoint.json` instead of the installed app's. An explicit `NEMESSIXPASTE_USER_DATA_DIR` in your environment wins over the default, and the same variable also works when invoking a built CLI binary directly — useful for testing with a real TTY (colors, full terminal width). The Gradle helper still uses the legacy `CROSSPASTE_USER_DATA_DIR` spelling internally; the CLI accepts it only as a compatibility fallback:

```sh
NEMESSIXPASTE_USER_DATA_DIR=app/.user cli/build/bin/macosArm64/debugExecutable/nemessixpaste-cli.kexe history
```

A PATH-installed CLI also finds a dev instance on its own: the dev app writes a `cli-endpoint.dev.json` pointer into the installed app's default user-data directory, and the CLI falls back to it whenever the installed app is not live (a one-line note on stderr tells you a dev instance answered). A live installed app always wins; use `NEMESSIXPASTE_USER_DATA_DIR` to force the dev instance while both are running.

Output through Gradle is not a TTY, so the CLI cannot detect your window size and falls back to 79 columns. Pass the width explicitly via `COLUMNS` (the CLI honors it whenever stdout is not interactive):

```sh
COLUMNS=$(tput cols) ./gradlew :cli:run --args="history"
```

When the override is set, the CLI never offers to auto-launch the app (that would start the installed one); start the target instance yourself.
