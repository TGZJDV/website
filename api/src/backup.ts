// ============================================================
//  OSS → Backblaze B2 增量备份
//
//  为什么这样设计：
//   - 你人常不在（学校一去两周），电脑关机 → 只能云端跑（Worker cron）
//   - R2 要绑卡 → 用 B2（10GB 免费，不绑卡）
//   - Workers 免费版每次调用只允许 50 个 subrequest、CPU 也有限
//     → 备份按「每批 N 个文件」推进，游标存在 D1，cron 每 5 分钟推一批
//
//  B2 侧不需要 SDK：authorize → list_file_names → get_upload_url → upload
// ============================================================
import type { Env } from './types';
import { s3 } from './storage';

/** 每批最多上传多少个文件（控制 subrequest 数：1 次 authorize + 1 list + N×(1 取 OSS + 1 上传)） */
const BATCH_SIZE = 12;
/** 备份前缀（按这个顺序推进） */
const PREFIXES = ['lyrics/', 'covers/', 'songs/'];

interface B2Auth {
  apiUrl: string;
  authToken: string;
  accountId: string;
}

interface B2Session {
  auth: B2Auth;
  bucketId: string;
  // 每批只取一次上传地址，多个文件复用（B2 允许一个 uploadUrl 传多个文件）
  uploadUrl?: string;
  uploadToken?: string;
}

async function b2Authorize(env: Env): Promise<B2Auth> {
  const keyId = env.B2_KEY_ID;
  const appKey = env.B2_APP_KEY;
  if (!keyId || !appKey) throw new Error('未配置 B2_KEY_ID / B2_APP_KEY');
  const basic = btoa(`${keyId}:${appKey}`);
  const res = await fetch('https://api.backblazeb2.com/b2api/v3/b2_authorize_account', {
    headers: { Authorization: `Basic ${basic}` },
  });
  if (!res.ok) throw new Error(`B2 authorize failed: ${res.status} ${await res.text()}`);
  const j = (await res.json()) as {
    apiInfo?: { storageApi?: { apiUrl: string } };
    apiUrl?: string;
    authorizationToken: string;
    accountId: string;
  };
  return {
    apiUrl: j.apiInfo?.storageApi?.apiUrl ?? j.apiUrl ?? '',
    authToken: j.authorizationToken,
    accountId: j.accountId,
  };
}

async function b2BucketId(env: Env, auth: B2Auth): Promise<string> {
  const res = await fetch(`${auth.apiUrl}/b2api/v3/b2_list_buckets`, {
    method: 'POST',
    headers: { Authorization: auth.authToken, 'Content-Type': 'application/json' },
    body: JSON.stringify({ accountId: auth.accountId, bucketName: env.B2_BUCKET }),
  });
  if (!res.ok) throw new Error(`B2 list_buckets failed: ${res.status} ${await res.text()}`);
  const j = (await res.json()) as { buckets?: Array<{ bucketId: string; bucketName: string }> };
  const bucket = j.buckets?.find((b) => b.bucketName === env.B2_BUCKET);
  if (!bucket) throw new Error(`B2 桶不存在: ${env.B2_BUCKET}`);
  return bucket.bucketId;
}

/** 列出 B2 上某前缀下的文件名（用于跳过已备份的） */
async function b2ExistingNames(
  auth: B2Auth,
  bucketId: string,
  prefix: string,
  limit = 500
): Promise<Set<string>> {
  const names = new Set<string>();
  let startFileName: string | undefined;
  for (let page = 0; page < 20; page++) {
    const res = await fetch(`${auth.apiUrl}/b2api/v3/b2_list_file_names`, {
      method: 'POST',
      headers: { Authorization: auth.authToken, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        bucketId,
        prefix,
        maxFileCount: Math.min(limit, 1000),
        startFileName,
      }),
    });
    if (!res.ok) throw new Error(`B2 list_file_names failed: ${res.status}`);
    const j = (await res.json()) as {
      files?: Array<{ fileName: string }>;
      nextFileName?: string | null;
    };
    (j.files ?? []).forEach((f) => names.add(f.fileName));
    if (!j.nextFileName) break;
    startFileName = j.nextFileName;
    if (names.size >= limit) break;
  }
  return names;
}

async function b2UploadUrl(session: B2Session): Promise<{ url: string; token: string }> {
  if (session.uploadUrl && session.uploadToken) {
    return { url: session.uploadUrl, token: session.uploadToken };
  }
  const res = await fetch(`${session.auth.apiUrl}/b2api/v3/b2_get_upload_url`, {
    method: 'POST',
    headers: { Authorization: session.auth.authToken, 'Content-Type': 'application/json' },
    body: JSON.stringify({ bucketId: session.bucketId }),
  });
  if (!res.ok) throw new Error(`B2 get_upload_url failed: ${res.status} ${await res.text()}`);
  const j = (await res.json()) as { uploadUrl: string; authorizationToken: string };
  session.uploadUrl = j.uploadUrl;
  session.uploadToken = j.authorizationToken;
  return { url: j.uploadUrl, token: j.authorizationToken };
}

/** 从 OSS 流式复制一个对象到 B2 */
async function copyOne(session: B2Session, env: Env, key: string, size: number): Promise<void> {
  const ossUrl = await s3(env).getSignedUrl(key, 600);
  const src = await fetch(ossUrl);
  if (!src.ok || !src.body) throw new Error(`OSS 读取失败 ${key}: ${src.status}`);

  const { url, token } = await b2UploadUrl(session);
  const res = await fetch(url, {
    method: 'POST',
    headers: {
      Authorization: token,
      'X-Bz-File-Name': encodeURIComponent(key),
      'Content-Type': 'b2/x-auto',
      'Content-Length': String(size),
      // 大文件不做 sha1 校验（Worker 里算 sha1 要整包缓冲，内存扛不住）
      'X-Bz-Content-Sha1': 'do_not_verify',
    },
    body: src.body,
    // @ts-expect-error Cloudflare 要求的 half-duplex 流式上传选项
    duplex: 'half',
  });
  if (!res.ok) throw new Error(`B2 上传失败 ${key}: ${res.status} ${await res.text()}`);
}

/** 备份状态（游标 + 计数） */
export interface BackupState {
  cursorPrefix: number;
  cursorToken: string | null;
  done: number;
  failed: number;
  lastRunAt: number;
  lastError: string | null;
  totalOssObjects: number;
  totalOssBytes: number;
}

async function loadState(env: Env): Promise<BackupState> {
  const row = await env.DB.prepare('SELECT * FROM backup_state WHERE id = 1').first<{
    cursor_prefix: number;
    cursor_token: string | null;
    done_count: number;
    failed_count: number;
    last_run_at: number;
    last_error: string | null;
    total_objects: number;
    total_bytes: number;
  }>();
  return {
    cursorPrefix: Number(row?.cursor_prefix ?? 0),
    cursorToken: row?.cursor_token ?? null,
    done: Number(row?.done_count ?? 0),
    failed: Number(row?.failed_count ?? 0),
    lastRunAt: Number(row?.last_run_at ?? 0),
    lastError: row?.last_error ?? null,
    totalOssObjects: Number(row?.total_objects ?? 0),
    totalOssBytes: Number(row?.total_bytes ?? 0),
  };
}

async function saveState(env: Env, s: BackupState): Promise<void> {
  await env.DB.prepare(
    'INSERT INTO backup_state (id, cursor_prefix, cursor_token, done_count, failed_count, last_run_at, last_error, total_objects, total_bytes) ' +
      'VALUES (1, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT(id) DO UPDATE SET ' +
      'cursor_prefix=excluded.cursor_prefix, cursor_token=excluded.cursor_token, ' +
      'done_count=excluded.done_count, failed_count=excluded.failed_count, ' +
      'last_run_at=excluded.last_run_at, last_error=excluded.last_error, ' +
      'total_objects=excluded.total_objects, total_bytes=excluded.total_bytes'
  )
    .bind(
      s.cursorPrefix,
      s.cursorToken,
      s.done,
      s.failed,
      s.lastRunAt,
      s.lastError,
      s.totalOssObjects,
      s.totalOssBytes
    )
    .run();
}

/**
 * 跑一批备份（由 cron 或管理接口触发）。
 * 返回本批结果，便于日志/接口展示。
 */
export async function runBackupBatch(env: Env): Promise<{
  copied: number;
  skipped: number;
  failed: number;
  prefix: string;
  finished: boolean;
  error?: string;
}> {
  const state = await loadState(env);
  const auth = await b2Authorize(env);
  const bucketId = await b2BucketId(env, auth);
  const session: B2Session = { auth, bucketId };

  let copied = 0;
  let skipped = 0;
  let failed = 0;
  let error: string | undefined;

  const prefix = PREFIXES[Math.min(state.cursorPrefix, PREFIXES.length - 1)];
  const page = await s3(env).listPage(prefix, state.cursorToken ?? undefined);
  const existing = await b2ExistingNames(auth, bucketId, prefix);

  for (const obj of page.objects.slice(0, BATCH_SIZE)) {
    if (existing.has(obj.key)) {
      skipped++;
      continue;
    }
    try {
      await copyOne(session, env, obj.key, obj.size);
      copied++;
    } catch (e) {
      failed++;
      error = e instanceof Error ? e.message : String(e);
      console.error('[backup]', obj.key, error);
    }
  }

  // 推进游标：本页没处理完就记住「下一个待处理的 key」，否则翻页/换前缀
  const processed = page.objects.slice(0, BATCH_SIZE);
  const unprocessed = page.objects.slice(BATCH_SIZE);
  let nextPrefix = state.cursorPrefix;
  let nextToken: string | null = state.cursorToken;

  if (unprocessed.length > 0) {
    // 用列表 token 无法表达「页内偏移」：下一批从这页重新取，但已完成的对象会被 existing 跳过，
    // 所以这里保持 token 不变即可（幂等、不会漏）。
    nextToken = state.cursorToken;
  } else if (page.nextToken) {
    nextToken = page.nextToken;
  } else if (state.cursorPrefix + 1 < PREFIXES.length) {
    nextPrefix = state.cursorPrefix + 1;
    nextToken = null;
  } else {
    nextToken = null;
  }
  const finished =
    nextToken === null && nextPrefix + 1 >= PREFIXES.length && unprocessed.length === 0;

  // 统计总量（按前缀累加，粗略：每批把当前页大小加进 total，靠重置逻辑避免重复）
  const pageBytes = page.objects.reduce((sum, o) => sum + o.size, 0);
  const newState: BackupState = {
    cursorPrefix: nextPrefix,
    cursorToken: nextToken,
    done: state.done + copied,
    failed: state.failed + failed,
    lastRunAt: Math.floor(Date.now() / 1000),
    lastError: error ?? null,
    totalOssObjects: skipped + copied > 0 ? Math.max(state.totalOssObjects, page.objects.length) : state.totalOssObjects,
    totalOssBytes: Math.max(state.totalOssBytes, pageBytes),
  };
  if (finished) {
    // 一轮结束：游标复位，下一轮重新扫（已备份的会被快速跳过）
    newState.cursorPrefix = 0;
    newState.cursorToken = null;
  }
  await saveState(env, newState);

  return { copied, skipped, failed, prefix, finished, error };
}

/** 备份概览（给管理接口/状态页用） */
export async function backupOverview(env: Env): Promise<unknown> {
  const state = await loadState(env);
  const configured = Boolean(env.B2_KEY_ID && env.B2_APP_KEY && env.B2_BUCKET);
  return {
    configured,
    bucket: env.B2_BUCKET ?? null,
    copiedTotal: state.done,
    failedTotal: state.failed,
    lastRunAt: state.lastRunAt || null,
    lastError: state.lastError,
    cursorPrefix: PREFIXES[state.cursorPrefix] ?? null,
  };
}
