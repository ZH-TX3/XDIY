param(
    [string]$Message = "",
    [string]$OutputDir = "work\apks"
)

# 一键发布：版本号 +1 → 提交推送 → 打 tag → 等 CI 出 release APK → 下载到本地
# 用法：pwsh -File tools/release_apk.ps1 [-Message "feat: ..."] [-OutputDir "work\apks"]

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

function Assert-ExitCode([string]$Step) {
    if ($LASTEXITCODE -ne 0) {
        throw "$Step 失败（退出码 $LASTEXITCODE）"
    }
}

foreach ($cmd in @("git", "gh", "uv")) {
    if (-not (Get-Command $cmd -ErrorAction SilentlyContinue)) {
        throw "缺少命令: $cmd"
    }
}

& git rev-parse --is-inside-work-tree | Out-Null
Assert-ExitCode "检查 git 仓库"

$branch = (& git rev-parse --abbrev-ref HEAD).Trim()
Assert-ExitCode "读取当前分支"
if ($branch -eq "HEAD") {
    throw "当前处于 detached HEAD，无法自动发布"
}
if ($branch -notin @("main", "master")) {
    throw "CI 只在 main/master 触发，当前分支: $branch"
}

$origin = (& git remote get-url origin).Trim()
Assert-ExitCode "读取 origin"
if ($origin -notmatch 'github\.com[:/]([^/]+)/([^/]+?)(?:\.git)?$') {
    throw "无法从 origin 解析 GitHub 仓库: $origin"
}
$repo = "$($Matches[1])/$($Matches[2])"

& gh auth status | Out-Host
Assert-ExitCode "检查 gh 登录状态"
& gh repo view $repo --json nameWithOwner | Out-Null
Assert-ExitCode "访问仓库 $repo"

Write-Host "==> 版本号 +1"
& uv run tools/bump_version.py
Assert-ExitCode "bump_version.py"

$props = Get-Content -Raw -Encoding UTF8 (Join-Path $root "gradle.properties")
if ($props -notmatch '(?m)^avboxVersion=(.+?)\r?$') {
    throw "无法读取 gradle.properties 中的 avboxVersion"
}
$version = $Matches[1].Trim()

$gradle = Get-Content -Raw -Encoding UTF8 (Join-Path $root "app\build.gradle.kts")
if ($gradle -notmatch 'versionCode\s*=\s*(\d+)') {
    throw "无法读取 app/build.gradle.kts 中的 versionCode"
}
$code = $Matches[1]
$tag = "v$version"

& git rev-parse -q --verify "refs/tags/$tag" | Out-Null
if ($LASTEXITCODE -eq 0) {
    throw "本地已存在 tag: $tag"
}
$remoteTag = & git ls-remote --tags origin "refs/tags/$tag"
Assert-ExitCode "检查远端 tag"
if ($remoteTag) {
    throw "远端已存在 tag: $tag"
}

if (-not $Message) {
    $Message = "release: $tag"
}

Write-Host "==> 提交改动: $Message"
& git add -A
Assert-ExitCode "git add"
& git commit -m $Message
Assert-ExitCode "git commit"
$sha = (& git rev-parse HEAD).Trim()
Assert-ExitCode "读取 commit SHA"

Write-Host "==> 推送分支 $branch"
& git push origin $branch
Assert-ExitCode "git push $branch"

Write-Host "==> 打 tag 并推送: $tag"
& git tag -a $tag -m $Message
Assert-ExitCode "git tag $tag"
& git push origin "refs/tags/$tag"
Assert-ExitCode "git push tag $tag"

Write-Host "==> 等待 tag CI 启动..."
$run = $null
for ($i = 0; $i -lt 30; $i++) {
    $raw = & gh run list -R $repo --workflow ci.yml --event push --commit $sha --limit 20 --json databaseId,headBranch,headSha,status,conclusion,url
    Assert-ExitCode "gh run list"
    $runs = @($raw | ConvertFrom-Json)
    $run = $runs | Where-Object { $_.headBranch -eq $tag -and $_.headSha -eq $sha } | Select-Object -First 1
    if ($run) { break }
    Start-Sleep -Seconds 2
}
if (-not $run) {
    throw "未找到 tag $tag 对应的 CI run（commit $sha）"
}

Write-Host "==> 等待 CI 完成: $($run.url)"
& gh run watch $run.databaseId -R $repo --exit-status --compact
$watchExit = $LASTEXITCODE
$infoRaw = & gh run view $run.databaseId -R $repo --json status,conclusion,url
Assert-ExitCode "gh run view"
$info = $infoRaw | ConvertFrom-Json
if ($watchExit -ne 0 -or $info.conclusion -ne "success") {
    throw "CI 未通过（conclusion=$($info.conclusion)）：$($info.url)"
}

$downloadDir = Join-Path $root $OutputDir
New-Item -ItemType Directory -Force -Path $downloadDir | Out-Null
$asset = "XDIY-$version-vc$code.apk"
$apk = Join-Path $downloadDir $asset

Write-Host "==> 下载 release APK: $asset"
& gh release download $tag -R $repo --pattern $asset --dir $downloadDir --clobber
Assert-ExitCode "gh release download"
if (-not (Test-Path $apk) -or (Get-Item $apk).Length -eq 0) {
    throw "APK 下载失败或为空: $apk"
}

Write-Host ""
Write-Host "发布完成"
Write-Host "  commit : $sha"
Write-Host "  tag    : $tag"
Write-Host "  CI     : $($info.url)"
Write-Host "  APK    : $apk"
