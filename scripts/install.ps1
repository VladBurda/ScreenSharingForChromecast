# Installs Chromecast Screen Share into .venv and creates Start menu and desktop shortcuts.
# Run from the repository folder:
#   powershell -ExecutionPolicy Bypass -File scripts\install.ps1
param([switch]$NoShortcuts)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$venv = Join-Path $root ".venv"

$launcher = @("py", "python") | Where-Object { Get-Command $_ -ErrorAction SilentlyContinue } |
    Select-Object -First 1
if (-not $launcher) { throw "Python 3.11 or newer is required: https://www.python.org/downloads/" }
& $launcher -c "import sys; sys.exit(sys.version_info < (3, 11))"
if ($LASTEXITCODE) { throw "Python 3.11 or newer is required: https://www.python.org/downloads/" }

if (-not (Test-Path $venv)) {
    & $launcher -m venv $venv
    if ($LASTEXITCODE) { throw "Could not create the virtual environment." }
}
$python = Join-Path $venv "Scripts\python.exe"
& $python -m pip install --quiet --upgrade $root
if ($LASTEXITCODE) { throw "Installation of the Python packages failed." }

$icon = Join-Path $venv "chromecast-share.ico"
& $python -c "import sys; from chromecast_share.tray import draw_icon; from chromecast_share.session import State; draw_icon(State.LIVE, 256).save(sys.argv[1])" $icon
if ($LASTEXITCODE) { throw "Could not create the icon." }

if (-not $NoShortcuts) {
    # Versions before 0.2 were called MiBoxCast; their shortcuts no longer work.
    if (Test-Path (Join-Path $venv "Scripts\miboxcast.exe")) {
        & $python -m pip uninstall --quiet --yes miboxcast
    }
    foreach ($folder in "Programs", "Desktop") {
        Remove-Item (Join-Path ([Environment]::GetFolderPath($folder)) "MiBoxCast.lnk") -ErrorAction SilentlyContinue
    }
    $shell = New-Object -ComObject WScript.Shell
    foreach ($folder in "Programs", "Desktop") {
        $path = Join-Path ([Environment]::GetFolderPath($folder)) "Chromecast Screen Share.lnk"
        $link = $shell.CreateShortcut($path)
        $link.TargetPath = Join-Path $venv "Scripts\chromecast-share-tray.exe"
        $link.WorkingDirectory = $root
        $link.IconLocation = $icon
        $link.Description = "Share the screen to the TV box"
        $link.Save()
    }
}
Write-Host "Done. Start Chromecast Screen Share from the desktop, or pin it to the taskbar."
