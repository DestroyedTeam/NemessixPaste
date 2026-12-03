# NemessixPaste Cross-Platform Clipboard Forensic Probe

Standardized clipboard inspection scripts emitting `nemessixpaste.clipboard-probe.v1` JSON across macOS, Windows, and Linux so empirical app captures (WeChat, QQ/NTQQ, Feishu/Lark, WeCom, DingTalk, Discord, Telegram, Slack, browsers, Word/WPS, Apple Notes, Typora/Obsidian, VS Code) share one schema.

## Usage

### macOS (`NSPasteboard`)

```bash
swift scripts/clipboard-probe/probe_macos.swift \
  --label wechat-mixed-mac \
  --out /tmp/wechat-mixed-mac.json \
  --dump-dir /tmp/wechat-mixed-mac-raw
```

### Windows (Win32 `EnumClipboardFormats`)

```powershell
powershell -ExecutionPolicy Bypass -File scripts\clipboard-probe\probe_windows.ps1 `
  -Label wechat-mixed-win `
  -Out C:\Temp\wechat-mixed-win.json `
  -DumpDir C:\Temp\wechat-mixed-win-raw
```

### Linux (X11 `xclip` / Wayland `wl-paste`)

```bash
python3 scripts/clipboard-probe/probe_linux.py \
  --label wechat-mixed-linux \
  --out /tmp/wechat-mixed-linux.json \
  --dump-dir /tmp/wechat-mixed-linux-raw
```

Add `--skip-unknown-custom` on Wayland when testing Qt apps whose custom `QWaylandDataOffer` targets block on read.
