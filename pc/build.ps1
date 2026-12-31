<#
  Builds windows\Wax.exe and, with -Installer, windows\Wax-setup.exe (that needs Node too). Needs Rust; the page comes from ..\web and ..\shaders (see build.rs).
  -Target: where the compiler keeps its files, outside the project if you like.
#>
param([string]$Target = "$PSScriptRoot\target", [int]$Jobs = 0, [switch]$Installer)
$ErrorActionPreference = 'Stop'
$env:CARGO_TARGET_DIR = $Target
# the names of your folders do not end up inside the program
$env:CARGO_ENCODED_RUSTFLAGS = (@("$env:USERPROFILE\.cargo=cargo", "$PSScriptRoot=pc", "$Target=target", "$env:USERPROFILE=home") | ForEach-Object { "--remap-path-prefix=$_" }) -join [char]0x1f
Push-Location $PSScriptRoot
try {
    $ErrorActionPreference = 'Continue'
    $more = if ($Jobs) { @('-j', $Jobs) } else { @() }
    & cargo build --release --features tauri/custom-protocol @more
    if ($LASTEXITCODE) { throw 'cargo' }
    if ($Installer) {
        & npx --yes '@tauri-apps/cli@2' bundle --bundles nsis
        if ($LASTEXITCODE) { throw 'installer' }
    }
} finally { Pop-Location }
New-Item -ItemType Directory -Force "$PSScriptRoot\..\windows" | Out-Null
Copy-Item "$Target\release\wax.exe" "$PSScriptRoot\..\windows\Wax.exe"
if ($Installer) { Get-ChildItem "$Target\release\bundle\nsis\*-setup.exe" | Sort-Object LastWriteTime | Select-Object -Last 1 | Copy-Item -Destination "$PSScriptRoot\..\windows\Wax-setup.exe" }
Write-Output "OK: windows\Wax.exe, $([math]::Round((Get-Item "$PSScriptRoot\..\windows\Wax.exe").Length / 1MB)) MB"
