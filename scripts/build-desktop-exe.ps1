$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot

& "$PSScriptRoot\build-web-jar.ps1"

$resDir = "$root\src-tauri\resources"
if (Test-Path $resDir) { Remove-Item $resDir -Recurse -Force }
New-Item -ItemType Directory -Path $resDir | Out-Null
Copy-Item "$root\core-engine\target\metertwin-core.jar" "$resDir\metertwin-core.jar" -Force

jlink --add-modules java.base,java.logging,java.naming,java.desktop,java.management,java.security.jgss,java.instrument,java.sql,java.xml,jdk.unsupported `
      --strip-debug --no-man-pages --no-header-files --compress=2 `
      --output "$resDir\jre"

Push-Location "$root\src-tauri"
cargo tauri build
Pop-Location
