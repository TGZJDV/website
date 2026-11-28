<#
.SYNOPSIS
    TGZJDV's Music · Windows 桌面端打包脚本
    —— self-contained 发布 + 按「文件」切分成多个 zip 分卷，供 Cloudflare Pages 托管。

.DESCRIPTION
    为什么要分卷：Cloudflare Pages 单个文件上限 25MiB，而 Windows 客户端是
    self-contained 发布（.NET 8 + Windows App SDK 运行时随包），解压后约 250MB，
    压成 zip 也远大于 25MiB。所以按「文件归属」切成若干卷：
    用户把所有分卷下载后解压到同一个目录（覆盖合并），就是一个可运行的 win-x64 目录。

    产物（默认输出到 frontend/public/downloads/）：
        FamousMusic-<版本>-win-x64-part1.zip
        FamousMusic-<版本>-win-x64-part2.zip
        ...
    下载页配置：release.file = part1；release.extraFiles = [part2, part3, ...]；
    installNote = 「把所有分卷下载后解压到同一个目录，再运行 FamousMusic.exe」。

    脚本只做打包，不部署、不改前端代码；默认每个分卷目标 24MiB（留 1MiB 余量）。

.PARAMETER Version
    版本号，默认从 desktop/installer.iss 的 #define MyAppVersion 读取。

.PARAMETER OutputDir
    分卷 zip 输出目录，默认 <repo>/frontend/public/downloads。

.PARAMETER MaxVolumeMB
    每个分卷的目标上限（MiB），默认 24。调小会让分卷更多但更安全。

.PARAMETER SkipPublish
    跳过 dotnet publish，直接复用已有的 publish 输出（调试脚本时有用）。

.PARAMETER KeepPdb
    保留 .pdb 调试符号（默认剔除，显著减小体积）。

.PARAMETER KeepStaging
    打包后保留 staging 目录（默认删掉）。

.EXAMPLE
    cd G:\website\desktop
    .\publish.ps1

.EXAMPLE
    .\publish.ps1 -Version 1.0.1 -MaxVolumeMB 20 -SkipPublish
#>
#Requires -Version 7.0
[CmdletBinding()]
param(
    [string]$Version = '',
    [string]$OutputDir = '',
    [int]$MaxVolumeMB = 24,
    [switch]$SkipPublish,
    [switch]$KeepPdb,
    [switch]$KeepStaging
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

Add-Type -AssemblyName System.IO.Compression | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction SilentlyContinue | Out-Null

$desktopDir = Split-Path -Parent $PSCommandPath
$repoRoot = Split-Path -Parent $desktopDir
$project = Join-Path $desktopDir 'FamousMusic.Desktop.csproj'

if (-not (Test-Path $project)) {
    throw "找不到工程文件：$project（请把本脚本放在 desktop/ 目录下运行）"
}

# ---------- 版本号：默认取 installer.iss，保证和安装包一致 ----------
if (-not $Version) {
    $iss = Join-Path $desktopDir 'installer.iss'
    if (Test-Path $iss) {
        $match = Select-String -Path $iss -Pattern '#define\s+MyAppVersion\s+"([^"]+)"' | Select-Object -First 1
        if ($match) { $Version = $match.Matches[0].Groups[1].Value }
    }
    if (-not $Version) { $Version = '1.0.0' }
}

if (-not $OutputDir) { $OutputDir = Join-Path $repoRoot 'frontend\public\downloads' }

$publishDir = Join-Path $desktopDir 'bin\Release\net8.0-windows10.0.19041.0\win-x64\publish'
$stagingDir = Join-Path $desktopDir ('_publish_staging\' + $Version)
$maxBytes = [int64]$MaxVolumeMB * 1MB

function Write-Step([string]$text) { Write-Host "`n==> $text" -ForegroundColor Cyan }
function Get-Sha256([string]$path) { (Get-FileHash -Algorithm SHA256 -Path $path).Hash.ToLowerInvariant() }
function Format-MB([int64]$bytes) { '{0:N2} MB' -f ($bytes / 1MB) }

Write-Host "TGZJDV's Music · Windows 打包" -ForegroundColor Green
Write-Host "  版本      : $Version"
Write-Host "  输出目录  : $OutputDir"
Write-Host "  分卷上限  : $MaxVolumeMB MiB / 卷"
Write-Host "  发布目录  : $publishDir"

# ---------- 1) dotnet publish（self-contained） ----------
if (-not $SkipPublish) {
    Write-Step "dotnet publish -c Release -r win-x64 --self-contained true"
    Push-Location $desktopDir
    try {
        & dotnet publish $project -c Release -r win-x64 --self-contained true --nologo
        if ($LASTEXITCODE -ne 0) { throw "dotnet publish 失败（退出码 $LASTEXITCODE）" }
    }
    finally { Pop-Location }
}
else {
    Write-Step "跳过 dotnet publish（-SkipPublish）"
}

$exePath = Join-Path $publishDir 'FamousMusic.exe'
if (-not (Test-Path $exePath)) {
    throw "找不到发布输出：$exePath`n先执行 dotnet publish -c Release -r win-x64 --self-contained true，或去掉 -SkipPublish。"
}

# ---------- 2) 复制到干净的 staging 目录 ----------
Write-Step "整理发布文件（staging）"
if (Test-Path $stagingDir) { Remove-Item -LiteralPath $stagingDir -Recurse -Force }
New-Item -ItemType Directory -Path $stagingDir -Force | Out-Null
Copy-Item -Path (Join-Path $publishDir '*') -Destination $stagingDir -Recurse -Force

$pdbFiles = @(Get-ChildItem -Path $stagingDir -Recurse -File -Filter *.pdb)
if (-not $KeepPdb -and $pdbFiles.Count -gt 0) {
    $pdbFiles | Remove-Item -Force
    Write-Host "  已剔除 $($pdbFiles.Count) 个 .pdb（加 -KeepPdb 可保留）"
}

$sourceFiles = @(Get-ChildItem -Path $stagingDir -Recurse -File)
if ($sourceFiles.Count -eq 0) { throw "staging 目录是空的：$stagingDir" }
$sourceBytes = ($sourceFiles | Measure-Object -Property Length -Sum).Sum
Write-Host "  文件数 $($sourceFiles.Count) 个，未压缩合计 $(Format-MB $sourceBytes)"

# ---------- 3) 估算每个文件的压缩后大小（决定分卷怎么切） ----------
Write-Step "估算分卷（先按 deflate 压一遍量体积）"
$measureDir = Join-Path ([IO.Path]::GetTempPath()) ('fm_measure_' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $measureDir -Force | Out-Null
$measureZip = Join-Path $measureDir 'measure.zip'

$compressed = @{}
try {
    [IO.Compression.ZipFile]::CreateFromDirectory(
        $stagingDir, $measureZip,
        [IO.Compression.CompressionLevel]::Optimal, $false)

    $archive = [IO.Compression.ZipFile]::OpenRead($measureZip)
    try {
        foreach ($entry in $archive.Entries) {
            if ([string]::IsNullOrEmpty($entry.Name)) { continue }  # 目录项
            $rel = $entry.FullName -replace '\\', '/'
            $compressed[$rel] = [int64]$entry.CompressedLength
        }
    }
    finally { $archive.Dispose() }
}
finally {
    if (Test-Path $measureDir) { Remove-Item -LiteralPath $measureDir -Recurse -Force -ErrorAction SilentlyContinue }
}

# 剩余没量到的（理论上不该有）按原始大小 * 0.6 估
foreach ($file in $sourceFiles) {
    $rel = [IO.Path]::GetRelativePath($stagingDir, $file.FullName) -replace '\\', '/'
    if (-not $compressed.ContainsKey($rel)) {
        $compressed[$rel] = [int64]($file.Length * 0.6)
    }
}

$entries = @()
foreach ($key in $compressed.Keys) {
    $entries += [pscustomobject]@{ Rel = $key; Size = [int64]$compressed[$key] }
}
$entries = @($entries | Sort-Object -Property Size -Descending)

$totalCompressed = ($entries | Measure-Object -Property Size -Sum).Sum
Write-Host "  压缩后合计约 $(Format-MB $totalCompressed)"

# 每个 zip 条目有固定开销（本地头 + 中央目录 + 名字），估 1.5KB/条目 + 8KB/卷
$perEntryOverhead = 1.5KB
$perVolumeOverhead = 8KB

function New-VolumeLayout {
    param(
        [object[]]$Items,
        [int64]$Budget
    )
    # First-Fit Decreasing：大文件优先，尽量填满前面的卷
    $volumes = [System.Collections.Generic.List[object]]::new()
    foreach ($item in $Items) {
        $need = [int64]$item.Size + [int64]$perEntryOverhead
        $placed = $false
        foreach ($volume in $volumes) {
            if (($volume.Bytes + $need) -le $Budget) {
                $volume.Items.Add($item)
                $volume.Bytes += $need
                $placed = $true
                break
            }
        }
        if (-not $placed) {
            $newVolume = [pscustomobject]@{
                Items = [System.Collections.Generic.List[object]]::new()
                Bytes = [int64]$perVolumeOverhead
            }
            $newVolume.Items.Add($item)
            $newVolume.Bytes += $need
            $volumes.Add($newVolume)
        }
    }
    return $volumes
}

# 预算先留 4% 安全余量（deflate 二次压缩的微小偏差 + zip 结构开销）
$budget = [int64][math]::Floor($maxBytes * 0.96) - $perVolumeOverhead
$volumes = @(New-VolumeLayout -Items $entries -Budget $budget)
if ($volumes.Count -eq 0) { throw "分卷失败：没有文件可打包" }
Write-Host ("  分配结果：{0} 卷（预算 {1}）" -f $volumes.Count, (Format-MB $budget))

# ---------- 4) 写出分卷 zip ----------
Write-Step "写出分卷 zip"
if (-not (Test-Path $OutputDir)) { New-Item -ItemType Directory -Path $OutputDir -Force | Out-Null }

$pattern = "FamousMusic-$Version-win-x64-part*.zip"
Get-ChildItem -Path $OutputDir -Filter $pattern -File -ErrorAction SilentlyContinue | Remove-Item -Force

$manifest = @()
$partIndex = 0
foreach ($volume in $volumes) {
    if ($volume.Items.Count -eq 0) { continue }
    $partIndex++
    $name = "FamousMusic-$Version-win-x64-part$partIndex.zip"
    $zipPath = Join-Path $OutputDir $name
    if (Test-Path $zipPath) { Remove-Item -LiteralPath $zipPath -Force }

    $archive = [IO.Compression.ZipFile]::Open($zipPath, [IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($item in ($volume.Items | Sort-Object -Property Rel)) {
            $src = Join-Path $stagingDir ($item.Rel -replace '/', '\')
            [IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
                $archive, $src, $item.Rel,
                [IO.Compression.CompressionLevel]::Optimal) | Out-Null
        }
    }
    finally { $archive.Dispose() }

    $size = (Get-Item -LiteralPath $zipPath).Length
    if ($size -gt $maxBytes) {
        throw "分卷 $name 实际大小 $(Format-MB $size) 超过上限 $MaxVolumeMB MiB。请把 -MaxVolumeMB 调小（例如 20）后重跑。"
    }

    $manifest += [pscustomobject]@{
        Name    = $name
        Files   = $volume.Items.Count
        Size    = $size
        Sha256  = (Get-Sha256 $zipPath)
    }
    Write-Host ("  {0}  {1} 个文件  {2}" -f $name, $volume.Items.Count, (Format-MB $size))
}

# ---------- 5) 汇总 + 校验信息 ----------
Write-Step "打包完成"
$totalZip = ($manifest | Measure-Object -Property Size -Sum).Sum

$manifest | ForEach-Object {
    [pscustomobject]@{
        '分卷'     = $_.Name
        '文件数'   = $_.Files
        '大小'     = (Format-MB $_.Size)
        'SHA256'   = $_.Sha256
    }
} | Format-Table -AutoSize -Wrap | Out-String | Write-Host

Write-Host "合计：$($manifest.Count) 卷，$(Format-MB $totalZip)" -ForegroundColor Green
Write-Host "输出目录：$OutputDir"

Write-Host "`n分卷清单（复制到下载页配置）：" -ForegroundColor Yellow
Write-Host ("  file      = '{0}'" -f $manifest[0].Name)
if ($manifest.Count -gt 1) {
    $extra = ($manifest | Select-Object -Skip 1 | ForEach-Object { "'$($_.Name)'" }) -join ', '
    Write-Host ("  extraFiles= [{0}]" -f $extra)
}
Write-Host "  installNote = '把所有分卷下载后解压到同一个目录（覆盖合并），再运行 FamousMusic.exe'"
Write-Host "`nSHA256：" -ForegroundColor Yellow
foreach ($item in $manifest) { Write-Host ("  {0}  {1}" -f $item.Sha256, $item.Name) }

if ($manifest.Count -gt 2) {
    Write-Host "`n注意：自包含发布（.NET 8 + Windows App SDK 运行时）体积较大，" -ForegroundColor DarkYellow
    Write-Host "      在「单文件 25MiB」的 Cloudflare Pages 限制下必然超过 2 卷。" -ForegroundColor DarkYellow
    Write-Host "      当前按 $MaxVolumeMB MiB/卷自动切成 $($manifest.Count) 卷；下载页已支持多卷（extraFiles）。" -ForegroundColor DarkYellow
}

if (-not $KeepStaging) {
    Remove-Item -LiteralPath $stagingDir -Recurse -Force -ErrorAction SilentlyContinue
    Write-Host "`n已清理 staging：$stagingDir" -ForegroundColor DarkGray
}

Write-Host "`n下一步：把 zip 传到 frontend/public/downloads 后由前端 /downloads/<文件名> 同源托管（本脚本不部署）。" -ForegroundColor DarkGray
