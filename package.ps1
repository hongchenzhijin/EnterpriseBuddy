# Builds dist\EnterpriseBuddy-windows.zip: the app with its own copy of Java, so people only need to double-click run.bat.
# Needs JDK 21 and Maven. GitHub runs this for every release (.github\workflows\release.yml).
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot
$App = "dist\EnterpriseBuddy"
if (Test-Path dist) { Remove-Item dist -Recurse -Force }
New-Item -ItemType Directory $App | Out-Null

mvn -q -B -DskipTests package
if ($LASTEXITCODE) { exit 1 }

# Only files that are in git, so no keys, accounts or chats from this computer.
git archive --format=zip -o dist\files.zip HEAD .env.example agent_rules.md README.md run.bat baseline data demo docs web
if ($LASTEXITCODE) { exit 1 }
Expand-Archive dist\files.zip $App
Copy-Item target\enterprise-buddy.jar $App

$Jdk = if ((mvn -version) -join "`n" -match "runtime: (.+)") { $Matches[1].Trim() }  # the JDK that Maven uses
& "$Jdk\bin\jlink.exe" --add-modules "java.se,jdk.httpserver,jdk.crypto.ec,jdk.unsupported,jdk.charsets,jdk.zipfs" --strip-debug --no-man-pages --no-header-files --compress zip-6 --output "$App\runtime"
if ($LASTEXITCODE) { exit 1 }

Compress-Archive $App dist\EnterpriseBuddy-windows.zip
Write-Host "Made dist\EnterpriseBuddy-windows.zip"
