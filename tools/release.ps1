# Publishes a new Clipflow version to GitHub Releases; installed apps pick it up on next start.
# Usage:  .\tools\release.ps1 -Version 0.2.0 -Notes "Что нового: ..."
# Needs: GitHub CLI (gh) logged in, and clipflow.updateRepo set in gradle.properties.
param(
    [Parameter(Mandatory = $true)][string]$Version,
    [string]$Notes = ""
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'

if ($Version -notmatch '^\d+\.\d+\.\d+$') { throw "Version must look like 1.2.3" }
$repoLine = Select-String -Path gradle.properties -Pattern '^clipflow\.updateRepo=(.+)$'
if (-not $repoLine) { throw "Set clipflow.updateRepo=owner/name in gradle.properties" }
$repo = $repoLine.Matches[0].Groups[1].Value.Trim()

# Bump versionName and versionCode (1.2.3 -> 10203).
$parts = $Version.Split('.') | ForEach-Object { [int]$_ }
$code = $parts[0] * 10000 + $parts[1] * 100 + $parts[2]
[Environment]::CurrentDirectory = $root
$gradle = Join-Path $root 'app\build.gradle.kts'
$text = [IO.File]::ReadAllText($gradle)
$text = $text -replace 'versionCode = \d+', "versionCode = $code"
$text = $text -replace 'versionName = "[^"]*"', "versionName = `"$Version`""
[IO.File]::WriteAllText($gradle, $text)

& .\gradlew.bat assembleRelease --console=plain -q
if ($LASTEXITCODE -ne 0) { throw "Build failed" }
$apk = "Clipflow-$Version.apk"
Copy-Item app\build\outputs\apk\release\app-release.apk $apk -Force

# git prints warnings to stderr; judge git/gh by exit code only.
$ErrorActionPreference = 'Continue'
git add -A
git commit -m "Clipflow $Version" | Out-Null
git push origin HEAD
if ($LASTEXITCODE -ne 0) { throw "git push failed" }

if (-not $Notes) { $Notes = "Clipflow $Version" }
gh release create "v$Version" $apk --repo $repo --title "Clipflow $Version" --notes $Notes
if ($LASTEXITCODE -ne 0) { throw "gh release failed" }
Write-Host "Released v$Version to https://github.com/$repo/releases" -ForegroundColor Green
