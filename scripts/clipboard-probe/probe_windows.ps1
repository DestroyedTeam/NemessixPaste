<#
.SYNOPSIS
Unified Windows Win32 Clipboard forensic probe for NemessixPaste.
Enumerates all standard and custom registered Win32 clipboard formats
(including WeChat_RichEdit_Format, QQ_Unicode_RichEdit_Format, HTML Format,
Rich Text Format, PNG, CF_DIB, CF_HDROP, CF_UNICODETEXT) into the standardized
nemessixpaste.clipboard-probe.v1 JSON schema.
#>
param(
    [string]$Label = "capture",
    [string]$Out = "",
    [string]$DumpDir = "",
    [int]$PreviewLimit = 4096
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

Add-Type -TypeDefinition @"
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Text;

public static class NemessixWin32ClipProbe {
    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool OpenClipboard(IntPtr hWndNewOwner);

    [DllImport("user32.dll", SetLastError = true)]
    public static extern bool CloseClipboard();

    [DllImport("user32.dll", SetLastError = true)]
    public static extern uint EnumClipboardFormats(uint format);

    [DllImport("user32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    public static extern int GetClipboardFormatName(uint format, StringBuilder lpszFormatName, int cchMaxCount);

    [DllImport("user32.dll", SetLastError = true)]
    public static extern IntPtr GetClipboardData(uint uFormat);

    [DllImport("user32.dll")]
    public static extern uint GetClipboardSequenceNumber();

    [DllImport("kernel32.dll", SetLastError = true)]
    public static extern IntPtr GlobalLock(IntPtr hMem);

    [DllImport("kernel32.dll", SetLastError = true)]
    public static extern bool GlobalUnlock(IntPtr hMem);

    [DllImport("kernel32.dll", SetLastError = true)]
    public static extern UIntPtr GlobalSize(IntPtr hMem);

    [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
    public static extern uint DragQueryFile(IntPtr hDrop, uint iFile, StringBuilder lpszFile, uint cch);

    public static string StandardFormatName(uint fmt) {
        switch (fmt) {
            case 1: return "CF_TEXT";
            case 2: return "CF_BITMAP";
            case 3: return "CF_METAFILEPICT";
            case 7: return "CF_OEMTEXT";
            case 8: return "CF_DIB";
            case 13: return "CF_UNICODETEXT";
            case 14: return "CF_ENHMETAFILE";
            case 15: return "CF_HDROP";
            case 16: return "CF_LOCALE";
            case 17: return "CF_DIBV5";
            default:
                var sb = new StringBuilder(256);
                int len = GetClipboardFormatName(fmt, sb, sb.Capacity);
                return len > 0 ? sb.ToString() : ("CF_UNKNOWN_" + fmt);
        }
    }

    public static byte[] ReadGlobalBytes(uint fmt) {
        if (fmt == 2 || fmt == 14 || fmt == 3) return new byte[0]; // GDI handle, not HGLOBAL
        IntPtr h = GetClipboardData(fmt);
        if (h == IntPtr.Zero) return new byte[0];
        ulong sz = GlobalSize(h).ToUInt64();
        if (sz == 0 || sz > 64UL * 1024UL * 1024UL) return new byte[0];
        IntPtr ptr = GlobalLock(h);
        if (ptr == IntPtr.Zero) return new byte[0];
        try {
            byte[] buf = new byte[(int)sz];
            Marshal.Copy(ptr, buf, 0, (int)sz);
            return buf;
        } finally {
            GlobalUnlock(h);
        }
    }

    public static string[] ReadDropFiles() {
        IntPtr hDrop = GetClipboardData(15);
        if (hDrop == IntPtr.Zero) return new string[0];
        uint count = DragQueryFile(hDrop, 0xFFFFFFFF, null, 0);
        var list = new List<string>();
        for (uint i = 0; i < count; i++) {
            uint chars = DragQueryFile(hDrop, i, null, 0);
            var sb = new StringBuilder((int)chars + 1);
            DragQueryFile(hDrop, i, sb, (uint)sb.Capacity);
            list.Add(sb.ToString());
        }
        return list.ToArray();
    }
}
"@

function Get-Fnv1aHex([byte[]]$Bytes) {
    [UInt64]$hash = 14695981039346656037
    foreach ($b in $Bytes) {
        $hash = $hash -bxor [UInt64]$b
        $hash = ([UInt64](($hash * [decimal]1099511628211) % [decimal]18446744073709551616))
    }
    return $hash.ToString("x16")
}

function Sanitize-Name([string]$Name) {
    return ($Name -replace '[^A-Za-z0-9._-]', '_')
}

if ($DumpDir -ne "" -and !(Test-Path $DumpDir)) {
    New-Item -ItemType Directory -Path $DumpDir -Force | Out-Null
}

$opened = $false
for ($attempt = 0; $attempt -lt 10; $attempt++) {
    if ([NemessixWin32ClipProbe]::OpenClipboard([IntPtr]::Zero)) {
        $opened = $true
        break
    }
    Start-Sleep -Milliseconds 30
}
if (-not $opened) {
    throw "Failed to open Win32 clipboard"
}

$formats = New-Object System.Collections.ArrayList
$topTypes = New-Object System.Collections.ArrayList
$seq = [NemessixWin32ClipProbe]::GetClipboardSequenceNumber()

try {
    [uint32]$fmt = 0
    while (($fmt = [NemessixWin32ClipProbe]::EnumClipboardFormats($fmt)) -ne 0) {
        $name = [NemessixWin32ClipProbe]::StandardFormatName($fmt)
        [void]$topTypes.Add($name)
        $bytes = [NemessixWin32ClipProbe]::ReadGlobalBytes($fmt)
        $magicLen = [Math]::Min(16, $bytes.Length)
        $magicHex = if ($magicLen -gt 0) { ([BitConverter]::ToString($bytes, 0, $magicLen) -replace '-', '').ToLowerInvariant() } else { "" }

        $preview = $null
        if ($fmt -eq 15) {
            $dropFiles = [NemessixWin32ClipProbe]::ReadDropFiles()
            $preview = ($dropFiles -join "`n")
        } elseif ($fmt -eq 13) {
            $take = [Math]::Min($bytes.Length, $PreviewLimit * 2)
            $preview = [System.Text.Encoding]::Unicode.GetString($bytes, 0, $take).TrimEnd([char]0)
        } elseif ($name -match 'HTML|RTF|Rich|Text|WeChat|QQ|XML|URI|Uniform|FileName|Web|JSON|Markdown|Lark|Feishu|DingTalk') {
            $take = [Math]::Min($bytes.Length, $PreviewLimit)
            if ($take -gt 0) {
                $nullCount = 0
                for ($i = 1; $i -lt [Math]::Min($take, 64); $i += 2) {
                    if ($bytes[$i] -eq 0) { $nullCount++ }
                }
                if ($nullCount -gt 12) {
                    $preview = [System.Text.Encoding]::Unicode.GetString($bytes, 0, $take).TrimEnd([char]0)
                } else {
                    $preview = [System.Text.Encoding]::UTF8.GetString($bytes, 0, $take).TrimEnd([char]0)
                }
            }
        }

        $rawFile = $null
        if ($DumpDir -ne "" -and $bytes.Length -gt 0) {
            $fname = "fmt$($fmt)_$(Sanitize-Name $name).bin"
            [System.IO.File]::WriteAllBytes((Join-Path $DumpDir $fname), $bytes)
            $rawFile = $fname
        }

        [void]$formats.Add([ordered]@{
            formatId     = $fmt
            type         = $name
            byteLength   = $bytes.Length
            sha256Prefix = if ($bytes.Length -gt 0) { [System.BitConverter]::ToString([System.Security.Cryptography.SHA256]::Create().ComputeHash($bytes)).Replace('-', '').ToLowerInvariant().Substring(0, 16) } else { "" }
            magicHex     = $magicHex
            utf8Preview  = $preview
            rawFile      = $rawFile
        })
    }
} finally {
    [void][NemessixWin32ClipProbe]::CloseClipboard()
}

$report = [ordered]@{
    schema        = "nemessixpaste.clipboard-probe.v1"
    os            = "windows"
    label         = $Label
    capturedAtUtc = (Get-Date).ToUniversalTime().ToString("yyyy-MM-ddTHH:mm:ssZ")
    changeCount   = $seq
    frontmostApp  = $null
    topLevelTypes = @($topTypes)
    itemCount     = 1
    items         = @(
        [ordered]@{
            index   = 0
            types   = @($topTypes)
            formats = @($formats)
        }
    )
}

$json = $report | ConvertTo-Json -Depth 8
if ($Out -ne "") {
    [System.IO.File]::WriteAllText($Out, $json + "`n", [System.Text.UTF8Encoding]::new($false))
} else {
    Write-Output $json
}
