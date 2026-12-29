# Installs MiBoxCast into .venv and creates Start menu and desktop shortcuts.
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

$icon = Join-Path $venv "miboxcast.ico"
& $python -c "import sys; from miboxcast.tray import draw_icon; from miboxcast.session import State; draw_icon(State.LIVE, 256).save(sys.argv[1])" $icon
if ($LASTEXITCODE) { throw "Could not create the icon." }

if (-not $NoShortcuts) {
    $shell = New-Object -ComObject WScript.Shell
    foreach ($folder in "Programs", "Desktop") {
        $path = Join-Path ([Environment]::GetFolderPath($folder)) "MiBoxCast.lnk"
        $link = $shell.CreateShortcut($path)
        $link.TargetPath = Join-Path $venv "Scripts\miboxcast-tray.exe"
        $link.WorkingDirectory = $root
        $link.IconLocation = $icon
        $link.Description = "Share the screen to the TV box"
        $link.Save()
    }
}
Write-Host "Done. Start MiBoxCast from the desktop, or pin it to the taskbar."
