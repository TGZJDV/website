// ============================================================
//  博客静态生成器（零框架，只有 marked 一个依赖）
//
//  用法：
//    npm run build     → 生成 dist/（可直接 `wrangler pages deploy dist` 部署）
//    npm run dev       → 生成后监听 posts/ 变化自动重建（简易 watch）
//
//  文章：posts/*.md，开头用 front matter：
//    ---
//    title: 标题
//    date: 2026-12-12
//    tags: 音乐, Cloudflare
//    summary: 列表页显示的一句话摘要（不写则自动取正文前 120 字）
//    draft: true        # 写了 draft 就不会出现在站点里
//    ---
// ============================================================
import fs from 'node:fs';
import path from 'node:path';
import { marked } from 'marked';

const ROOT = path.dirname(new URL(import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, '$1'));
const POSTS_DIR = path.join(ROOT, 'posts');
const PUBLIC_DIR = path.join(ROOT, 'public');
const DIST = path.join(ROOT, 'dist');

const SITE = {
  url: 'https://tgzjdv.cn',
  title: 'TGZJDV 的博客',
  desc: '音乐、代码与折腾记录。这里放我做的项目、踩过的坑，和一些想法。',
  author: 'TGZJDV',
  music: 'https://music.tgzjdv.cn',
  github: 'https://github.com/TGZJDV',
};

// ---------- 工具 ----------
const esc = (s = '') =>
  String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

const fmtDate = (d) => {
  const dd = typeof d === 'string' ? new Date(d) : d;
  if (Number.isNaN(dd.getTime())) return '';
  return `${dd.getFullYear()}-${String(dd.getMonth() + 1).padStart(2, '0')}-${String(dd.getDate()).padStart(2, '0')}`;
};

function parseFrontMatter(raw) {
  const m = raw.match(/^---\r?\n([\s\S]*?)\r?\n---\r?\n?/);
  if (!m) return { data: {}, body: raw };
  const data = {};
  for (const line of m[1].split(/\r?\n/)) {
    const i = line.indexOf(':');
    if (i < 0) continue;
    const k = line.slice(0, i).trim();
    let v = line.slice(i + 1).trim();
    if (/^tags$/i.test(k)) {
      data.tags = v.split(/[,，]/).map((s) => s.trim()).filter(Boolean);
    } else {
      data[k] = v;
    }
  }
  return { data, body: raw.slice(m[0].length) };
}

const stripMd = (s) =>
  s
    .replace(/```[\s\S]*?```/g, '')
    .replace(/!\[[^\]]*\]\([^)]*\)/g, '')
    .replace(/\[([^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/[#>*_`~-]/g, '')
    .replace(/\s+/g, ' ')
    .trim();

const readingMinutes = (md) => Math.max(1, Math.round(stripMd(md).length / 400));

// ---------- 样式（深色 + 圆角 + 主色，和音乐站统一）----------
const CSS = `
:root{
  --bg:#0a0e13; --bg2:#0f151d; --card:#131b25; --line:#1f2a36;
  --text:#e6edf5; --muted:#8b9bb0; --primary:#0ea5e9; --primary-dim:#0b7bab;
  --radius:16px; --max:760px;
}
*{box-sizing:border-box}
html{-webkit-text-size-adjust:100%}
body{
  margin:0; background:
    radial-gradient(900px 500px at 15% -10%, rgba(14,165,233,.13), transparent 60%),
    radial-gradient(700px 400px at 100% 0%, rgba(139,92,246,.10), transparent 55%),
    var(--bg);
  color:var(--text);
  font:16px/1.75 -apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC","Hiragino Sans GB","Microsoft YaHei",sans-serif;
  min-height:100vh; display:flex; flex-direction:column;
}
a{color:var(--primary); text-decoration:none}
a:hover{text-decoration:underline}
.wrap{width:100%; max-width:var(--max); margin:0 auto; padding:0 20px}
header.site{padding:28px 0 18px; border-bottom:1px solid var(--line); margin-bottom:34px}
header.site .wrap{display:flex; align-items:center; justify-content:space-between; gap:16px; flex-wrap:wrap}
.brand{display:flex; align-items:center; gap:12px; font-weight:700; font-size:18px; color:var(--text)}
.brand:hover{text-decoration:none}
.logo{width:34px;height:34px;border-radius:10px;background:linear-gradient(135deg,var(--primary),#7c3aed);display:grid;place-items:center;color:#fff;font-size:16px;flex:0 0 auto}
nav.site{display:flex; gap:18px; font-size:14px; color:var(--muted)}
nav.site a{color:var(--muted)}
nav.site a:hover{color:var(--primary); text-decoration:none}
main{flex:1 0 auto; padding-bottom:60px}
h1,h2,h3{line-height:1.35; letter-spacing:.2px}
h1{font-size:28px; margin:0 0 8px}
h2{font-size:21px; margin:36px 0 12px}
h3{font-size:17px; margin:26px 0 10px}
p{margin:0 0 16px}
.muted{color:var(--muted)}
.hero{padding:8px 0 26px}
.hero p{font-size:15px; color:var(--muted); margin:0}
.card{
  display:block; padding:20px 22px; margin:0 0 14px;
  background:linear-gradient(180deg,rgba(255,255,255,.045),rgba(255,255,255,.015));
  border:1px solid var(--line); border-radius:var(--radius);
  transition:border-color .18s ease, transform .18s ease;
}
.card:hover{border-color:rgba(14,165,233,.45); transform:translateY(-1px); text-decoration:none}
.card .t{font-size:18px; font-weight:650; color:var(--text); margin-bottom:6px}
.card .s{font-size:14px; color:var(--muted); margin-bottom:10px}
.meta{font-size:12.5px; color:var(--muted); display:flex; gap:12px; flex-wrap:wrap; align-items:center}
.chip{display:inline-block; padding:2px 9px; border-radius:999px; border:1px solid var(--line); font-size:12px; color:var(--muted); background:rgba(255,255,255,.03)}
.chip:hover{border-color:var(--primary); color:var(--primary); text-decoration:none}
article.post{padding-top:6px}
article.post .title{margin-bottom:10px}
.prose{font-size:16.5px}
.prose img{max-width:100%; height:auto; border-radius:12px; border:1px solid var(--line)}
.prose blockquote{margin:18px 0; padding:10px 16px; border-left:3px solid var(--primary); background:rgba(14,165,233,.07); border-radius:0 10px 10px 0; color:var(--muted)}
.prose code{background:#0d141c; border:1px solid var(--line); padding:1px 6px; border-radius:6px; font-size:.9em; font-family:ui-monospace,SFMono-Regular,Consolas,monospace}
.prose pre{background:#0b1118; border:1px solid var(--line); padding:14px 16px; border-radius:12px; overflow:auto}
.prose pre code{background:none; border:none; padding:0; font-size:13.5px; line-height:1.65}
.prose table{width:100%; border-collapse:collapse; margin:18px 0; font-size:14.5px}
.prose th,.prose td{border:1px solid var(--line); padding:8px 12px; text-align:left}
.prose th{background:rgba(255,255,255,.04)}
.prose hr{border:none; border-top:1px solid var(--line); margin:28px 0}
.prose ul,.prose ol{padding-left:22px}
.pager{display:flex; justify-content:space-between; gap:16px; margin-top:40px; padding-top:20px; border-top:1px solid var(--line); font-size:14px}
footer.site{border-top:1px solid var(--line); padding:22px 0 30px; color:var(--muted); font-size:13px}
footer.site .wrap{display:flex; justify-content:space-between; gap:14px; flex-wrap:wrap}
.nf{min-height:46vh; display:grid; place-items:center; text-align:center}
.nf .code{font-size:64px; font-weight:800; background:linear-gradient(135deg,var(--primary),#7c3aed); -webkit-background-clip:text; background-clip:text; color:transparent}
@media (max-width:520px){
  h1{font-size:24px}
  .card{padding:16px 16px}
  header.site{padding:20px 0 14px; margin-bottom:26px}
}
`;

// ---------- 模板 ----------
function layout({ title, desc, canonical, body, isHome = false }) {
  const fullTitle = isHome ? `${SITE.title} · ${SITE.author}` : `${title} · ${SITE.title}`;
  const d = desc || SITE.desc;
  return `<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${esc(fullTitle)}</title>
<meta name="description" content="${esc(d)}">
<meta name="author" content="${esc(SITE.author)}">
<meta name="theme-color" content="#0a0e13">
<link rel="canonical" href="${esc(canonical)}">
<link rel="alternate" type="application/rss+xml" title="${esc(SITE.title)}" href="/rss.xml">
<link rel="icon" href="/favicon.svg" type="image/svg+xml">
<meta property="og:type" content="${isHome ? 'website' : 'article'}">
<meta property="og:site_name" content="${esc(SITE.title)}">
<meta property="og:title" content="${esc(fullTitle)}">
<meta property="og:description" content="${esc(d)}">
<meta property="og:url" content="${esc(canonical)}">
<meta name="twitter:card" content="summary_large_image">
<meta name="twitter:title" content="${esc(fullTitle)}">
<meta name="twitter:description" content="${esc(d)}">
<style>${CSS}</style>
</head>
<body>
<header class="site"><div class="wrap">
  <a class="brand" href="/"><span class="logo">♫</span><span>${esc(SITE.title)}</span></a>
  <nav class="site">
    <a href="/">文章</a>
    <a href="/about/">关于</a>
    <a href="${SITE.music}" target="_blank" rel="noopener">音乐站</a>
    <a href="/rss.xml">RSS</a>
  </nav>
</div></header>
<main><div class="wrap">
${body}
</div></main>
<footer class="site"><div class="wrap">
  <span>© ${new Date().getFullYear()} ${esc(SITE.author)} · <a href="${SITE.github}" target="_blank" rel="noopener">GitHub</a></span>
  <span>用 Markdown 写作，Cloudflare Pages 托管</span>
</div></footer>
</body>
</html>`;
}

const postCard = (p) => `<a class="card" href="/posts/${p.slug}/">
  <div class="t">${esc(p.title)}</div>
  <div class="s">${esc(p.summary)}</div>
  <div class="meta">
    <span>${fmtDate(p.date)}</span>
    <span>·</span>
    <span>${p.minutes} 分钟</span>
    ${p.tags.map((t) => `<span class="chip">${esc(t)}</span>`).join('')}
  </div>
</a>`;

// ---------- 读取文章 ----------
function loadPosts() {
  if (!fs.existsSync(POSTS_DIR)) return [];
  return fs
    .readdirSync(POSTS_DIR)
    .filter((f) => f.endsWith('.md'))
    .map((f) => {
      const raw = fs.readFileSync(path.join(POSTS_DIR, f), 'utf8');
      const { data, body } = parseFrontMatter(raw);
      const slug = (data.slug || f.replace(/\.md$/, '')).trim();
      const summary = (data.summary || stripMd(body).slice(0, 120)).trim();
      return {
        slug,
        title: data.title || slug,
        date: data.date || fmtDate(new Date(fs.statSync(path.join(POSTS_DIR, f)).mtime)),
        tags: data.tags || [],
        summary,
        draft: String(data.draft || '').toLowerCase() === 'true',
        html: marked.parse(body),
        source: raw,
        minutes: readingMinutes(body),
      };
    })
    .filter((p) => !p.draft)
    .sort((a, b) => (a.date < b.date ? 1 : -1));
}

// ---------- 写出 ----------
function write(rel, content) {
  const p = path.join(DIST, rel);
  fs.mkdirSync(path.dirname(p), { recursive: true });
  fs.writeFileSync(p, content, 'utf8');
}

function build() {
  fs.rmSync(DIST, { recursive: true, force: true });
  fs.mkdirSync(DIST, { recursive: true });

  const posts = loadPosts();
  const byTag = new Map();
  for (const p of posts) for (const t of p.tags) {
    if (!byTag.has(t)) byTag.set(t, []);
    byTag.get(t).push(p);
  }

  // 首页
  write(
    'index.html',
    layout({
      canonical: `${SITE.url}/`,
      isHome: true,
      body: `<section class="hero">
  <h1>${esc(SITE.title)}</h1>
  <p>${esc(SITE.desc)}</p>
</section>
${posts.length ? posts.map(postCard).join('\n') : '<p class="muted">还没有文章。</p>'}`,
    })
  );

  // 文章页
  for (let i = 0; i < posts.length; i++) {
    const p = posts[i];
    const prev = posts[i + 1];
    const next = posts[i - 1];
    const jsonLd = {
      '@context': 'https://schema.org',
      '@type': 'BlogPosting',
      headline: p.title,
      datePublished: p.date,
      dateModified: p.date,
      author: { '@type': 'Person', name: SITE.author },
      publisher: { '@type': 'Person', name: SITE.author },
      mainEntityOfPage: { '@type': 'WebPage', '@id': `${SITE.url}/posts/${p.slug}/` },
      description: p.summary,
      keywords: p.tags.join(', '),
    };
    write(
      `posts/${p.slug}/index.html`,
      layout({
        title: p.title,
        desc: p.summary,
        canonical: `${SITE.url}/posts/${p.slug}/`,
        body: `<article class="post">
  <h1 class="title">${esc(p.title)}</h1>
  <div class="meta" style="margin-bottom:22px">
    <span>${fmtDate(p.date)}</span><span>·</span><span>${p.minutes} 分钟阅读</span>
    ${p.tags.map((t) => `<a class="chip" href="/tags/${encodeURIComponent(t)}/">${esc(t)}</a>`).join('')}
  </div>
  <div class="prose">${p.html}</div>
  <div class="pager">
    <span>${prev ? `<a href="/posts/${prev.slug}/">← ${esc(prev.title)}</a>` : ''}</span>
    <span>${next ? `<a href="/posts/${next.slug}/">${esc(next.title)} →</a>` : ''}</span>
  </div>
</article>
<script type="application/ld+json">${JSON.stringify(jsonLd)}</script>`,
      })
    );
  }

  // 标签页
  for (const [tag, list] of byTag) {
    write(
      `tags/${encodeURIComponent(tag)}/index.html`,
      layout({
        title: `标签：${tag}`,
        desc: `${SITE.title} 中标签为「${tag}」的文章`,
        canonical: `${SITE.url}/tags/${encodeURIComponent(tag)}/`,
        body: `<h1>标签：${esc(tag)}</h1><div class="meta" style="margin-bottom:20px">共 ${list.length} 篇</div>
${list.map(postCard).join('\n')}`,
      })
    );
  }

  // 关于页
  const aboutMd = path.join(ROOT, 'about.md');
  const aboutHtml = fs.existsSync(aboutMd)
    ? marked.parse(fs.readFileSync(aboutMd, 'utf8'))
    : `<p>我是 TGZJDV，平时写点代码、折腾点音乐相关的东西。</p>
<p>主要项目：<a href="${SITE.music}" target="_blank" rel="noopener">TGZJDV's Music</a> —— 自建的音乐库，含网页版、Android 客户端和 Windows 桌面端。</p>`;
  write(
    'about/index.html',
    layout({
      title: '关于',
      desc: `关于 ${SITE.author}`,
      canonical: `${SITE.url}/about/`,
      body: `<h1>关于</h1><div class="prose">${aboutHtml}</div>`,
    })
  );

  // 404
  write(
    '404.html',
    layout({
      title: '404',
      canonical: `${SITE.url}/404`,
      body: `<div class="nf"><div><div class="code">404</div><p class="muted">这个页面不存在。</p><p><a href="/">回到首页</a></p></div></div>`,
    })
  );

  // RSS
  const rss = `<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0"><channel>
<title>${esc(SITE.title)}</title>
<link>${SITE.url}/</link>
<description>${esc(SITE.desc)}</description>
<language>zh-CN</language>
<lastBuildDate>${new Date().toUTCString()}</lastBuildDate>
${posts
  .map(
    (p) => `<item>
  <title>${esc(p.title)}</title>
  <link>${SITE.url}/posts/${p.slug}/</link>
  <guid isPermaLink="true">${SITE.url}/posts/${p.slug}/</guid>
  <pubDate>${new Date(p.date).toUTCString()}</pubDate>
  <description>${esc(p.summary)}</description>
</item>`
  )
  .join('\n')}
</channel></rss>`;
  write('rss.xml', rss);

  // sitemap
  const urls = [
    { loc: `${SITE.url}/`, pri: '1.0' },
    { loc: `${SITE.url}/about/`, pri: '0.5' },
    ...posts.map((p) => ({ loc: `${SITE.url}/posts/${p.slug}/`, pri: '0.8', lastmod: p.date })),
    ...[...byTag.keys()].map((t) => ({ loc: `${SITE.url}/tags/${encodeURIComponent(t)}/`, pri: '0.4' })),
  ];
  write(
    'sitemap.xml',
    `<?xml version="1.0" encoding="UTF-8"?>
<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
${urls
  .map(
    (u) =>
      `  <url><loc>${u.loc}</loc>${u.lastmod ? `<lastmod>${u.lastmod}</lastmod>` : ''}<priority>${u.pri}</priority></url>`
  )
  .join('\n')}
</urlset>`
  );

  // robots
  write(
    'robots.txt',
    `User-agent: *
Allow: /

Sitemap: ${SITE.url}/sitemap.xml
`
  );

  // 静态文件（favicon / BingSiteAuth.xml 等）
  if (fs.existsSync(PUBLIC_DIR)) {
    for (const f of fs.readdirSync(PUBLIC_DIR)) {
      fs.cpSync(path.join(PUBLIC_DIR, f), path.join(DIST, f), { recursive: true });
    }
  }

  console.log(`✅ 生成完成：${posts.length} 篇文章，${byTag.size} 个标签 → ${DIST}`);
}

build();

if (process.argv.includes('--watch')) {
  console.log('👀 监听 posts/ 变化…（Ctrl+C 退出）');
  let timer = null;
  for (const dir of [POSTS_DIR, PUBLIC_DIR]) {
    if (!fs.existsSync(dir)) continue;
    fs.watch(dir, () => {
      clearTimeout(timer);
      timer = setTimeout(() => {
        try {
          build();
        } catch (e) {
          console.error('构建失败：', e.message);
        }
      }, 200);
    });
  }
}
