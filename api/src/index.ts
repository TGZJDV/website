// ============================================================
//  Workers 入口：Hono 应用
//
//  安全基线（2026-12 加固）：
//   ① CORS 白名单（不再 cors() 全开）
//   ② 按路由分级的 IP 限流（登录/发码/注册/评论/上传/默认）
//   ③ 基础安全响应头
//
//  限流失败策略是 fail-open：限流表异常时放行，避免把整站打死。
// ============================================================
import { Hono } from 'hono';
import { cors } from 'hono/cors';
import type { Env } from './types';
import authRoutes from './routes/auth';
import userRoutes from './routes/users';
import songRoutes from './routes/songs';
import playlistRoutes from './routes/playlists';
import commentRoutes from './routes/comments';
import adminRoutes from './routes/admin';
import importRoutes from './routes/import';
import downloadRoutes from './routes/download';
import { hitRateLimit, clientIp } from './ratelimit';
import { authRequired, requireAdmin } from './auth';
import { s3 } from './storage';
import { runChecks, buildStatus, renderStatusPage, buildMetrics, subscribe, unsubscribe } from './status';
import { runBackupBatch, backupOverview } from './backup';

const app = new Hono<{ Bindings: Env }>();

/** 允许的前端来源（可用环境变量 ALLOWED_ORIGINS 追加，逗号分隔） */
const DEFAULT_ORIGINS = [
  'https://music.tgzjdv.cn',
  'https://tgzjdv.cn',
  'https://www.tgzjdv.cn',
  'https://music.famousmusic.asia',
  'http://localhost:5173',
  'http://127.0.0.1:5173',
];

function allowedOrigins(env: Env): string[] {
  const raw = (env as unknown as { ALLOWED_ORIGINS?: string }).ALLOWED_ORIGINS;
  if (!raw) return DEFAULT_ORIGINS;
  const extra = String(raw)
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean);
  return [...new Set([...DEFAULT_ORIGINS, ...extra])];
}

// ① CORS：只回显白名单内的 Origin
app.use('*', async (c, next) => {
  const origins = allowedOrigins(c.env);
  return cors({
    // 不在白名单的 Origin 直接不返回 CORS 头（浏览器会拦掉，且不泄露白名单内容）
    origin: (origin) => (origin && origins.includes(origin) ? origin : ''),
    allowMethods: ['GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'OPTIONS'],
    allowHeaders: ['Content-Type', 'Authorization'],
    maxAge: 86400,
  })(c, next);
});

// ③ 基础安全头
app.use('*', async (c, next) => {
  await next();
  c.header('X-Content-Type-Options', 'nosniff');
  c.header('Referrer-Policy', 'strict-origin-when-cross-origin');
  c.header('X-Frame-Options', 'DENY');
});

/**
 * ② 分级限流：按 method + path 命中第一条规则生效。
 * 数字含义 = 每 IP 每窗口允许的次数。
 */
const RATE_RULES: Array<{
  name: string;
  method?: string;
  test: (path: string) => boolean;
  limit: number;
  windowSec: number;
}> = [
  { name: 'login', method: 'POST', test: (p) => p === '/api/auth/login' || p === '/api/auth/reset-password', limit: 10, windowSec: 60 },
  { name: 'sendcode', method: 'POST', test: (p) => p === '/api/auth/send-code', limit: 5, windowSec: 600 },
  { name: 'register', method: 'POST', test: (p) => p === '/api/auth/register', limit: 5, windowSec: 3600 },
  { name: 'comment', test: (p) => p.startsWith('/api/comments'), limit: 60, windowSec: 60 },
  { name: 'upload', method: 'POST', test: (p) => p.startsWith('/api/songs/presign') || p.startsWith('/api/songs/complete') || p === '/api/songs', limit: 60, windowSec: 3600 },
  { name: 'admin-import', test: (p) => p.startsWith('/api/admin/import'), limit: 30, windowSec: 600 },
  { name: 'admin', test: (p) => p.startsWith('/api/admin'), limit: 600, windowSec: 60 },
  { name: 'api', test: () => true, limit: 2000, windowSec: 60 },
];

app.use('/api/*', async (c, next) => {
  const path = c.req.path;
  const method = c.req.method;
  const rule = RATE_RULES.find((r) => (!r.method || r.method === method) && r.test(path));
  if (!rule) return next();

  const key = `ip:${clientIp(c)}:${rule.name}`;
  const result = await hitRateLimit(c.env, key, rule.limit, rule.windowSec);
  if (!result.allowed) {
    c.header('Retry-After', String(result.retryAfterSec));
    return c.json({ error: '操作过于频繁，请稍后再试', retryAfter: result.retryAfterSec }, 429);
  }
  return next();
});

// 健康检查
app.get('/api/health', (c) => c.json({ ok: true, time: new Date().toISOString() }));

// 挂载路由
app.route('/api/auth', authRoutes);
app.route('/api/users', userRoutes);
app.route('/api/songs', songRoutes);
app.route('/api/playlists', playlistRoutes);
app.route('/api/comments', commentRoutes);
app.route('/api/admin', adminRoutes);
app.route('/api/admin/import', importRoutes);
app.route('/api/download', downloadRoutes);

// ---------- 备份（OSS → B2 增量） ----------
// 手动触发一批（管理员）
app.post('/api/admin/backup/run', authRequired, requireAdmin, async (c) => {
  const r = await runBackupBatch(c.env)
  return c.json({ success: true, ...r })
})

// 备份概览
app.get('/api/admin/backup/status', authRequired, requireAdmin, async (c) => {
  return c.json(await backupOverview(c.env))
})

// OSS 用量统计（给状态页/备份决策用）
app.get('/api/admin/storage-stats', authRequired, requireAdmin, async (c) => {
  const store = s3(c.env)
  let objects = 0
  let bytes = 0
  for (const prefix of ['songs/', 'covers/', 'lyrics/']) {
    let token: string | undefined
    for (let page = 0; page < 30; page++) {
      const res = await store.listPage(prefix, token)
      objects += res.objects.length
      bytes += res.objects.reduce((sum, o) => sum + o.size, 0)
      if (!res.nextToken) break
      token = res.nextToken
    }
  }
  return c.json({ objects, bytes, gb: +(bytes / 1073741824).toFixed(3) })
})


// 404
app.notFound((c) => c.json({ error: '接口不存在' }, 404));

// 错误处理
app.onError((err, c) => {
  console.error('API error:', err);
  return c.json({ error: '服务器内部错误' }, 500);
});

// 状态页：数据 + 页面（status.tgzjdv.cn 走路由到本 Worker）
app.get('/api/status', async (c) => {
  const data: any = await buildStatus(c.env, 30)
  // 库里还没有数据（首次部署/cron 未到点）→ 立刻补一次，页面不至于空着
  if (data.targets.every((x: any) => x.checks === 0)) {
    c.executionCtx.waitUntil(runChecks(c.env))
  }
  const metrics = await buildMetrics(c.env)
  return c.json({ ...(data as object), metrics }, 200, { 'Cache-Control': 'public, max-age=60' })
})

app.get('/status', (c) =>
  c.html(renderStatusPage(), 200, { 'Cache-Control': 'public, max-age=120' })
)

// 状态通知订阅 / 取消订阅
app.post('/api/status/subscribe', async (c) => {
  const body = await c.req.json().catch(() => ({}))
  const email = String((body as { email?: string }).email || '')
  // 每人每小时最多 5 次（防刷邮件额度）
  const limit = await hitRateLimit(c.env, `ip:${clientIp(c)}:subscribe`, 5, 3600)
  if (!limit.allowed) return c.json({ error: '操作过于频繁，请稍后再试' }, 429)
  const res = await subscribe(c.env, email)
  if (!res.ok) return c.json({ error: res.error || '订阅失败' }, 400)
  return c.json({ success: true, message: '订阅成功，故障时会邮件通知你' })
})

app.get('/api/status/unsubscribe', async (c) => {
  const ok = await unsubscribe(c.env, String(c.req.query('token') || ''))
  return c.html(
    `<html lang="zh-CN"><meta charset="utf-8"><body style="font:16px/1.8 system-ui,sans-serif;padding:48px;text-align:center">` +
      (ok
        ? '<h2>已取消订阅</h2><p style="color:#666">你不会再收到状态通知。</p>'
        : '<h2>链接无效</h2><p style="color:#666">可能已经取消过，或链接不完整。</p>') +
      '<p><a href="https://status.tgzjdv.cn/">返回状态页</a></p></body></html>'
  )
})
// 首页也给状态页（当访问 status.tgzjdv.cn 根路径时）
app.get('/', (c) =>
  c.html(renderStatusPage(), 200, { 'Cache-Control': 'public, max-age=120' })
)

export default {
  fetch: app.fetch,
  // cron：每 5 分钟探活一次（见 wrangler.toml [triggers]）
  async scheduled(_event: ScheduledEvent, env: Env, ctx: ExecutionContext) {
    ctx.waitUntil(runChecks(env))
    // 每 5 分钟推进一批备份（B2 未配置时内部会抛错，忽略即可）
    ctx.waitUntil(runBackupBatch(env).catch((e) => {
      console.error('[backup] batch failed:', e instanceof Error ? e.message : e)
    }))
  },
}
