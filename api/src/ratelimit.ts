// ============================================================
//  简易限流（基于 D1 的固定窗口计数器）
//
//  为什么不用 KV：D1 已经在用，少一个绑定；写入频率也不高（只有受保护路由才计）
//  为什么固定窗口：实现简单、成本低；精确性对"防爆破/防刷"足够
//
//  失败策略：**限流自身出错时放行**（fail-open）——避免限流表出问题把整个站点打死。
// ============================================================
import type { Env } from './types';

export interface RateLimitResult {
  allowed: boolean;
  remaining: number;
  retryAfterSec: number;
}

/**
 * 记一次访问并判断是否超限。
 * @param key 计数维度（如 `ip:1.2.3.4:login`）
 * @param limit 窗口内允许次数
 * @param windowSec 窗口长度（秒）
 */
export async function hitRateLimit(
  env: Env,
  key: string,
  limit: number,
  windowSec: number
): Promise<RateLimitResult> {
  const now = Math.floor(Date.now() / 1000);
  const bucketStart = now - (now % windowSec);
  const rowKey = `${key}:${windowSec}:${bucketStart}`;

  try {
    const row = await env.DB.prepare(
      `INSERT INTO rate_limits (key, count, window_start) VALUES (?, 1, ?)
       ON CONFLICT(key) DO UPDATE SET count = count + 1
       RETURNING count`
    )
      .bind(rowKey, bucketStart)
      .first<{ count: number }>();

    const count = Number(row?.count ?? 1);
    // 顺手清理一天前的旧桶（概率触发，避免每次都写）
    if (Math.random() < 0.02) {
      env.DB.prepare('DELETE FROM rate_limits WHERE window_start < ?')
        .bind(now - 86400)
        .run()
        .catch(() => {});
    }
    return {
      allowed: count <= limit,
      remaining: Math.max(0, limit - count),
      retryAfterSec: Math.max(1, bucketStart + windowSec - now),
    };
  } catch (e) {
    console.error('rate limit unavailable, fail-open:', e);
    return { allowed: true, remaining: limit, retryAfterSec: 0 };
  }
}

/** 取客户端 IP（Cloudflare 环境下 CF-Connecting-IP 最可靠） */
export function clientIp(c: { req: { header: (name: string) => string | undefined } }): string {
  return (
    c.req.header('cf-connecting-ip') ||
    c.req.header('x-forwarded-for')?.split(',')[0]?.trim() ||
    'unknown'
  );
}
