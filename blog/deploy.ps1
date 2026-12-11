# ============================================================
#  博客一键发布：构建 → 部署到 Cloudflare Pages → IndexNow 推送
#
#  用法：
#    cd G:\website\blog
#    .\deploy.ps1
#    .\deploy.ps1 -SkipPing      # 只部署不推送
#
#  说明：IndexNow 只覆盖 Bing / Yandex；Google 靠 sitemap（已在 GSC 提交），
#        发新文章后可在 GSC「网址检查」里手动请求编入索引。
# ============================================================
param(
  [switch]$SkipPing
)

$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot

Write-Host '==> 1/3 构建' -ForegroundColor Cyan
Push-Location $here
try {
  npm run build
  if ($LASTEXITCODE -ne 0) { throw '构建失败' }
} finally {
  Pop-Location
}

Write-Host "`n==> 2/3 部署到 Cloudflare Pages" -ForegroundColor Cyan
$wrangler = Join-Path (Split-Path $here -Parent) 'api\node_modules\.bin\wrangler.cmd'
if (-not (Test-Path $wrangler)) { throw "找不到 wrangler：$wrangler" }
& $wrangler pages deploy (Join-Path $here 'dist') --project-name tgzjdv-blog --branch main --commit-dirty=true
if ($LASTEXITCODE -ne 0) { throw '部署失败' }

if (-not $SkipPing) {
  Write-Host "`n==> 3/3 IndexNow 推送（Bing / Yandex）" -ForegroundColor Cyan
  Push-Location $here
  try {
    node ping-indexnow.mjs
  } finally {
    Pop-Location
  }
} else {
  Write-Host "`n==> 3/3 已跳过 IndexNow 推送" -ForegroundColor Yellow
}

Write-Host "`n✅ 完成：https://tgzjdv.cn/" -ForegroundColor Green
