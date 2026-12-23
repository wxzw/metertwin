$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot

Push-Location "$root\web-ui"
npm ci
npm run build
Pop-Location

$staticDir = "$root\core-engine\src\main\resources\static"
if (Test-Path $staticDir) { Remove-Item $staticDir -Recurse -Force }
New-Item -ItemType Directory -Path $staticDir | Out-Null
Copy-Item "$root\web-ui\dist\*" $staticDir -Recurse -Force

mvn -f "$root\core-engine\pom.xml" clean package -DskipTests
Write-Host "Built single Web Jar: $root\core-engine\target\metertwin-core.jar"
