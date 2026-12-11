# 博客（tgzjdv.cn）

根域 `tgzjdv.cn` 的个人博客，纯静态，Cloudflare Pages 托管。跟音乐站（`music.tgzjdv.cn`）是两个独立站点。

## 写文章

1. 在 `posts/` 下新建 `<slug>.md`（文件名就是 URL：`posts/nfc-song-tag.md` → `/posts/nfc-song-tag/`）
2. 开头写 front matter：

```markdown
---
title: 文章标题
date: 2026-12-12
tags: Android, NFC
summary: 列表页展示的一句话（不写则自动截取正文前 120 字）
draft: true   # 想先不发布就加上这行
---
```

3. 构建 + 部署：

```powershell
cd G:\website\blog
npm run build
cd ..
npx --prefix api wrangler pages deploy blog\dist --project-name tgzjdv-blog --branch main
```

或者本地预览时开监听：`npm run dev`（改 md 自动重建 dist）。

## 目录

```
blog/
├── build.mjs          # 静态生成器（唯一依赖：marked）
├── ping-indexnow.mjs  # IndexNow 推送（Bing / Yandex）
├── deploy.ps1         # 一键发布：构建 → 部署 → 推送
├── posts/*.md         # 文章
├── about.md           # 关于页正文（可选，没有则用内置文案）
├── public/            # 原样拷贝到站点根
│   ├── favicon.svg
│   ├── <32位hex>.txt  # IndexNow key 文件（内容=key，不能删）
│   └── BingSiteAuth.xml   # Bing 站长验证文件（必须留在根目录）
└── dist/              # 生成产物（不入库）
```

## 发布（推荐一键）

```powershell
cd G:\website\blog
.\deploy.ps1            # 构建 → 部署 → IndexNow 推送
.\deploy.ps1 -SkipPing  # 只部署
```

手动分步：

```powershell
npm run build
cd G:\website
api\node_modules\.bin\wrangler.cmd pages deploy blog\dist --project-name tgzjdv-blog --branch main
cd blog; npm run ping                 # 推全部 URL
cd blog; npm run ping /posts/xxx/     # 只推某一篇
```

## 搜索引擎收录

| 引擎 | 方式 | 状态 |
|---|---|---|
| **Google** | Search Console 提交 `sitemap.xml`（已提交）+ 「网址检查 → 请求编入索引」 | 靠 sitemap，**不支持** IndexNow |
| **Bing / Yandex** | **IndexNow**（`npm run ping`），HTTP 200/202 即已接受 | 已接入，新文章几分钟内抓取 |

> IndexNow key 文件在 `public/<32位hex>.txt`，构建时拷到站点根；
> 搜索引擎访问 `https://tgzjdv.cn/<key>.txt` 校验。**删了这个文件推送会 403**。

## 自动生成的 SEO 文件

构建时会生成，不用手写：

- `sitemap.xml`（首页 / 所有文章 / 所有标签 / 关于）
- `robots.txt`（带 Sitemap 指向）
- `rss.xml`
- 每篇文章的 `<title>` / description / canonical / OG / JSON-LD `BlogPosting`

## 域与 SEO 注意事项

- 站点主域：`https://tgzjdv.cn/`（canonical 以此为准），`www` 同样可访问
- 音乐站：`https://music.tgzjdv.cn/`（不同站点，互相加链接即可）
- Bing / Google 站长验证文件放在 `public/` 里就会被拷到根目录
- 想换主题色/样式，改 `build.mjs` 顶部的 `CSS` 常量
