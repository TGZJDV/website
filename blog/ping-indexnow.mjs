// ============================================================
//  IndexNow 推送（Bing / Yandex 支持，Google 不参与）
//
//  用途：文章发布后立刻告诉搜索引擎「这个 URL 更新了」，通常几分钟内收录，
//        不用等爬虫自己来（Google 仍然靠 sitemap，见 README）。
//
//  用法：
//    node ping-indexnow.mjs              # 推送 sitemap 里的全部 URL
//    node ping-indexnow.mjs /posts/xxx/  # 只推指定路径（可传多个）
//
//  key 文件：public/<key>.txt（内容就是 key 本身），构建时会拷到站点根，
//  搜索引擎会去 https://tgzjdv.cn/<key>.txt 校验。**这个文件不能删**。
// ============================================================
import fs from 'node:fs';
import path from 'node:path';

const HERE = path.dirname(new URL(import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, '$1'));
const HOST = 'tgzjdv.cn';
const ORIGIN = `https://${HOST}`;

// key 从 public/ 下的 32 位 hex 文件名自动识别，避免两处维护
function findKey() {
  const pub = path.join(HERE, 'public');
  const f = fs.readdirSync(pub).find((n) => /^[0-9a-f]{32}\.txt$/.test(n));
  if (!f) throw new Error('public/ 下找不到 IndexNow key 文件（32 位 hex 的 .txt）');
  return f.replace(/\.txt$/, '');
}

function urlsFromSitemap() {
  const sm = path.join(HERE, 'dist', 'sitemap.xml');
  if (!fs.existsSync(sm)) throw new Error('dist/sitemap.xml 不存在，请先 npm run build');
  const xml = fs.readFileSync(sm, 'utf8');
  return [...xml.matchAll(/<loc>([^<]+)<\/loc>/g)].map((m) => m[1]);
}

const key = findKey();
const args = process.argv.slice(2);
const urlList = args.length
  ? args.map((p) => (p.startsWith('http') ? p : `${ORIGIN}${p.startsWith('/') ? '' : '/'}${p}`))
  : urlsFromSitemap();

if (urlList.length === 0) {
  console.log('没有要推送的 URL');
  process.exit(0);
}

const payload = {
  host: HOST,
  key,
  keyLocation: `${ORIGIN}/${key}.txt`,
  urlList,
};

console.log(`推送 ${urlList.length} 个 URL 到 IndexNow（key=${key}）`);
console.log(urlList.map((u) => `  - ${u}`).join('\n'));

// 官方端点（会自动分发到 Bing / Yandex 等参与的搜索引擎）
const endpoints = ['https://api.indexnow.org/indexnow', 'https://www.bing.com/indexnow'];

for (const ep of endpoints) {
  try {
    const res = await fetch(ep, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json; charset=utf-8' },
      body: JSON.stringify(payload),
    });
    // 200/202 = 已接受；400 = 请求格式问题；403 = key 校验失败；422 = URL 不属于该 host
    console.log(`\n${ep} → HTTP ${res.status} ${res.status === 200 || res.status === 202 ? '✅ 已接受' : '⚠️ ' + (await res.text()).slice(0, 200)}`);
  } catch (e) {
    console.log(`\n${ep} → 请求失败：${e.message}`);
  }
}

console.log('\n提示：IndexNow 不覆盖 Google。Google 收录靠 sitemap + 手动「请求编入索引」。');
