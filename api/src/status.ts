// ============================================================
//  自建状态页：探活 + 历史存储 + 页面渲染
//
//  探的三条线（这次 OSS 欠费停机说明「API 活着但存储挂了」也必须能监控到）：
//    1. API      https://api.tgzjdv.cn/api/health
//    2. 前端      https://music.tgzjdv.cn/
//    3. OSS 存储  签名 URL HEAD（能取到对象才算健康）
//
//  cron 每 5 分钟跑一次（wrangler.toml 的 [triggers]），结果写 D1.status_checks。
// ============================================================
import type { Env } from './types';
import { s3 } from './storage';

export interface StatusTarget {
  key: string;
  label: string;
}

const TARGETS: StatusTarget[] = [
  { key: 'api', label: '动态 API' },
  { key: 'web', label: '前端站点' },
  { key: 'oss', label: '对象存储（OSS）' },
];

/** 探一次并记录；不抛异常（探活失败本身就是结果） */
export async function runChecks(env: Env): Promise<void> {
  const now = Math.floor(Date.now() / 1000);

  // OSS：拿一个真实 key 做 HEAD（优先封面，其次音频）
  let ossKey: string | null = null;
  try {
    const row = await env.DB.prepare(
      'SELECT cover_key, audio_key FROM songs ORDER BY id DESC LIMIT 1'
    ).first<{ cover_key: string | null; audio_key: string | null }>();
    ossKey = row?.cover_key || row?.audio_key || null;
  } catch {
    ossKey = null;
  }

  const results = await Promise.all([
    // API 健康不看自己的 HTTP（Worker 请求自己的域名会被拦/误报），直接查 D1：
    // D1 能查通 ≈ API 的数据库依赖正常。
    (async (): Promise<{ key: string; ok: boolean; latency: number }> => {
      const started = Date.now()
      try {
        await env.DB.prepare('SELECT 1 AS ok').first()
        return { key: 'api', ok: true, latency: Date.now() - started }
      } catch {
        return { key: 'api', ok: false, latency: Date.now() - started }
      }
    })(),
    probe('web', 'https://music.tgzjdv.cn/', (res) => res.ok),
    (async (): Promise<{ key: string; ok: boolean; latency: number }> => {
      if (!ossKey) return { key: 'oss', ok: false, latency: 0 };
      const started = Date.now();
      try {
        const url = await s3(env).getSignedUrl(ossKey, 300);
        const res = await fetch(url, { method: 'HEAD' });
        return { key: 'oss', ok: res.ok, latency: Date.now() - started };
      } catch {
        return { key: 'oss', ok: false, latency: Date.now() - started };
      }
    })(),
  ]);

  const stmt = env.DB.prepare(
    'INSERT INTO status_checks (target, ok, latency_ms, checked_at) VALUES (?, ?, ?, ?)'
  );
  await env.DB.batch(
    results.map((r) => stmt.bind(r.key, r.ok ? 1 : 0, r.latency, now))
  );

  // 只保留 40 天历史
  await env.DB.prepare('DELETE FROM status_checks WHERE checked_at < ?')
    .bind(now - 40 * 86400)
    .run()
    .catch(() => {});
}

async function probe(
  key: string,
  url: string,
  okWhen: (res: Response) => boolean
): Promise<{ key: string; ok: boolean; latency: number }> {
  const started = Date.now();
  try {
    const res = await fetch(url, { method: 'GET', cf: { cacheTtl: 0 } });
    return { key, ok: okWhen(res), latency: Date.now() - started };
  } catch {
    return { key, ok: false, latency: Date.now() - started };
  }
}

/** 聚合最近 N 天：每天一个桶（可用率 = 成功次数 / 总次数） */
export async function buildStatus(env: Env, days = 30): Promise<unknown> {
  const since = Math.floor(Date.now() / 1000) - days * 86400;
  const rows = await env.DB.prepare(
    `SELECT target, ok, latency_ms, checked_at FROM status_checks WHERE checked_at >= ? ORDER BY checked_at ASC`
  )
    .bind(since)
    .all<{ target: string; ok: number; latency_ms: number; checked_at: number }>();

  const list = rows.results ?? [];
  const now = Math.floor(Date.now() / 1000);

  return {
    updatedAt: now,
    days,
    targets: TARGETS.map((t) => {
      const items = list.filter((r) => r.target === t.key);
      const total = items.length;
      const okCount = items.filter((r) => r.ok === 1).length;
      const last = items[items.length - 1];
      // 每天一个桶，从最早到最新
      const buckets: Array<{ day: number; total: number; ok: number }> = [];
      for (let d = days - 1; d >= 0; d--) {
        const start = now - (d + 1) * 86400;
        const end = now - d * 86400;
        const dayItems = items.filter((r) => r.checked_at >= start && r.checked_at < end);
        buckets.push({
          day: end,
          total: dayItems.length,
          ok: dayItems.filter((r) => r.ok === 1).length,
        });
      }
      return {
        key: t.key,
        label: t.label,
        up: last ? last.ok === 1 : null,
        lastLatency: last?.latency_ms ?? null,
        lastCheckedAt: last?.checked_at ?? null,
        uptime: total === 0 ? null : okCount / total,
        checks: total,
        buckets,
      };
    }),
  };
}

/** 状态页 HTML（无外部依赖，单文件） */
export function renderStatusPage(): string {
  return `<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>服务状态 · TGZJDV's Music</title>
<style>
  :root { color-scheme: light dark; }
  * { box-sizing: border-box; }
  body { margin:0; font: 15px/1.6 system-ui,-apple-system,"Noto Sans SC",sans-serif; background:#f6f7f9; color:#111; }
  @media (prefers-color-scheme: dark){ body{ background:#0f1115; color:#e8e8e8 } .card{ background:#171a21 !important } }
  .wrap { max-width: 760px; margin: 0 auto; padding: 28px 18px 60px; }
  h1 { font-size: 20px; margin: 0 0 4px; }
  .sub { color:#7a7f87; font-size: 13px; }
  .card { background:#fff; border-radius: 16px; padding: 18px; margin-top: 18px; box-shadow: 0 1px 3px rgba(0,0,0,.06); }
  .row { display:flex; align-items:center; justify-content:space-between; gap:12px; margin-bottom: 10px; }
  .name { font-weight: 600; }
  .pill { font-size: 12px; padding: 3px 10px; border-radius: 999px; }
  .up { background:#e7f7ee; color:#0b8043; }
  .down { background:#fdecec; color:#c5221f; }
  .unknown { background:#eef0f3; color:#7a7f87; }
  .bars { display:flex; gap:2px; height: 34px; align-items:flex-end; }
  .bar { flex:1; border-radius:3px; min-height:6px; }
  .meta { display:flex; justify-content:space-between; margin-top:8px; font-size:12px; color:#7a7f87; }
  .foot { margin-top: 24px; font-size: 12px; color:#7a7f87; text-align:center; }
</style>
</head>
<body>
<div class="wrap">
  <h1>服务状态</h1>
  <div class="sub" id="hint">加载中…</div>
  <div id="cards"></div>
  <div class="foot">自建状态页 · 每 5 分钟探测一次 · 数据来自 Cloudflare Worker + D1</div>
</div>
<script>
const BUCKET_COLORS = { ok:'#16a34a', partial:'#f59e0b', down:'#dc2626', empty:'#d7dae0' };
function pill(state){
  if (state === true) return '<span class="pill up">● 运营</span>';
  if (state === false) return '<span class="pill down">● 故障</span>';
  return '<span class="pill unknown">● 未知</span>';
}
function fmtTime(ts){
  if (!ts) return '—';
  const d = new Date(ts*1000);
  return d.toLocaleString('zh-CN', { hour12:false });
}
fetch('/api/status').then(r=>r.json()).then(data=>{
  document.getElementById('hint').textContent =
    '最后更新于 ' + fmtTime(data.updatedAt) + '（每 5 分钟更新）';
  const cards = data.targets.map(t=>{
    const bars = t.buckets.map(b=>{
      const r = b.total === 0 ? 'empty' : (b.ok === b.total ? 'ok' : (b.ok === 0 ? 'down' : 'partial'));
      const h = b.total === 0 ? 6 : Math.max(10, Math.round(34 * (b.ok / b.total)));
      return '<div class="bar" title="' + (b.total? Math.round(100*b.ok/b.total)+'% 可用' : '无数据')
        + '" style="height:' + h + 'px;background:' + BUCKET_COLORS[r] + '"></div>';
    }).join('');
    const uptime = t.uptime == null ? '—' : (t.uptime*100).toFixed(3) + '%';
    return '<div class="card">'
      + '<div class="row"><span class="name">' + t.label + '</span>' + pill(t.up) + '</div>'
      + '<div class="bars">' + bars + '</div>'
      + '<div class="meta"><span>' + data.days + ' 天前</span><span>可用率 ' + uptime
      + ' · 延迟 ' + (t.lastLatency==null?'—':t.lastLatency+' ms') + '</span><span>现今</span></div>'
      + '</div>';
  }).join('');
  document.getElementById('cards').innerHTML = cards;
}).catch(e=>{
  document.getElementById('hint').textContent = '状态数据加载失败：' + e;
});
</script>
</body>
</html>`;
}
