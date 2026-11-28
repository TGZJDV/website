// ============================================================
// 联网导入音源：GDStudio 主源 + Meting 镜像兜底
//   · GDStudio: https://music-api.gdstudio.xyz/api.php
//   · Meting  : https://api.injahow.cn/meting/（只支持 type=url/song/pic/lyric，不支持 search）
//
// 实测事实：
//   · GDStudio 搜索：?types=search&source=netease&name=<kw>&count=20&pages=1
//     → 200 JSON 数组 [{ id, name, artist:[...], album, pic_id, url_id, lyric_id, source }]
//       id / url_id / lyric_id 都是数字字符串（网易云 song id）
//   · GDStudio 取音源：?types=url&source=netease&id=<url_id>&br=320
//     → { url, br, size }；VIP / 无版权歌曲返回 url:"" br:0 size:0
//     ⚠️ 会随机间歇性 503（同参数几十秒内时好时坏），所以必须重试 + 多参数回落
//   · Meting 取音源：?server=netease&type=url&id=<id> → 302，Location 即真实 mp3 直链
//
// 可靠性设计：
//   · fetchAudioUrl 返回三态：ok / unavailable（上游明确无音源）/ error（服务故障）；
//   · 尝试链：GD br=320 → GD 不带 br → GD br=128 → Meting，每步 200~300ms 退避，最多 2 轮；
//   · 单次尝试 2s 超时，整体预算约 9.5s；拿到直链后若缺 size，HEAD 一次取 Content-Length；
//   · 搜索：GDStudio 优先（预算 6s），失败**兜底到网易云官方搜索**（neteaseSearch，
//     song id 与 GD 的 url_id 同值，可直接喂给 GD/Meting 取音源）；
//   · 模块级短缓存（Workers 单实例内存）：音源 url 4 分钟、搜索结果 5 分钟。
// ============================================================
import { neteaseSearch, neteaseSongDetail } from './netease';

const GD_BASE = 'https://music-api.gdstudio.xyz/api.php';
const METING_BASE = 'https://api.injahow.cn/meting/';
const DEFAULT_TIMEOUT_MS = 12000;
const AUDIO_TIMEOUT_MS = 15000;
/** 单个音频上限 100MB（与现有上传上限一致） */
export const MAX_AUDIO_BYTES = 100 * 1024 * 1024;

/** 音源取址：单次尝试超时 / 整体预算 / 重试退避 */
const URL_ATTEMPT_TIMEOUT_MS = 2000;
const URL_TOTAL_BUDGET_MS = 9500;
const SEARCH_ATTEMPT_TIMEOUT_MS = 4000;
/** GDStudio 搜索阶段预算（失败后立即回退网易云官方搜索，不要等太久） */
// 实测 GDStudio 搜索 503 率 70~90%，白等 6s 只会让用户觉得卡；2.5s 内拿不到就直接走网易云兜底
const SEARCH_GD_BUDGET_MS = 2500;
const RETRY_BACKOFF_MS = 250;

/** 短缓存 TTL */
const URL_CACHE_TTL_MS = 4 * 60 * 1000;
const SEARCH_CACHE_TTL_MS = 5 * 60 * 1000;
const MAX_CACHE_ENTRIES = 500;

const BROWSER_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36';

/** 音源服务不可达 / 超时 / 返回异常（路由层统一转 502） */
export class MusicSourceUnavailableError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'MusicSourceUnavailableError';
  }
}

/** 搜索候选（契约字段：sourceId/title/artist/album/durationMs/coverUrl） */
export type ImportCandidate = {
  sourceId: number;
  title: string;
  artist: string;
  album: string | null;
  durationMs: number | null;
  coverUrl: string | null;
};

/** 搜索来源：GDStudio 主源 / 网易云官方兜底 */
export type SearchProvider = 'gdstudio' | 'netease';

/** 搜索结果（带 provider，供接口透传给客户端） */
export type MusicSearchResult = {
  provider: SearchProvider;
  candidates: ImportCandidate[];
};

/**
 * 音源取址结果（三态，**不要**再把服务故障伪装成「无音源」）：
 *   ok          —— 拿到直链
 *   unavailable —— 上游明确表示没有音源（VIP / 无版权）
 *   error       —— 超时 / 503 / 解析失败等服务故障（可重试）
 */
export type AudioUrlResult =
  | { status: 'ok'; url: string; br: number | null; sizeBytes: number | null }
  | { status: 'unavailable' }
  | { status: 'error'; reason: string };

/** 音频下载结果（不抛异常） */
export type AudioDownloadResult =
  | { ok: true; bytes: Uint8Array }
  | { ok: false; reason: 'too_large' | 'failed' };

// ---------- JSON 取值小工具（外部数据不可信） ----------

function asRecord(value: unknown): Record<string, unknown> | null {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null;
}

function asString(value: unknown): string | null {
  if (typeof value !== 'string') return null;
  const v = value.trim();
  return v ? v : null;
}

function asNumber(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

/** 数字字符串或数字 → 正整数 */
function asPositiveInt(value: unknown): number | null {
  const n = typeof value === 'string' ? Number(value) : typeof value === 'number' ? value : NaN;
  return Number.isFinite(n) && n > 0 ? Math.trunc(n) : null;
}

function artistNames(value: unknown): string {
  if (!Array.isArray(value)) return '';
  return value
    .map((item) => asString(item))
    .filter((name): name is string => name !== null)
    .join(' / ');
}

/** 带超时的 JSON GET；任何异常统一抛 MusicSourceUnavailableError */
async function fetchGdJson(url: string, timeoutMs = DEFAULT_TIMEOUT_MS): Promise<unknown> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      headers: { 'User-Agent': BROWSER_UA, Accept: 'application/json, text/plain, */*' },
      signal: controller.signal,
      redirect: 'follow',
    });
    if (!res.ok) throw new MusicSourceUnavailableError(`音源服务返回 HTTP ${res.status}`);
    return await res.json();
  } catch (err) {
    if (err instanceof MusicSourceUnavailableError) throw err;
    const reason = err instanceof Error ? err.message : String(err);
    throw new MusicSourceUnavailableError(`音源服务请求失败：${reason}`);
  } finally {
    clearTimeout(timer);
  }
}

// ---------- 短缓存（模块级，Workers 单实例内存即可） ----------

type CacheEntry<T> = { value: T; expiresAt: number };

const urlCache = new Map<string, CacheEntry<AudioUrlResult>>();
const searchCache = new Map<string, CacheEntry<MusicSearchResult>>();

function cacheGet<T>(cache: Map<string, CacheEntry<T>>, key: string): T | null {
  const entry = cache.get(key);
  if (!entry) return null;
  if (entry.expiresAt <= Date.now()) {
    cache.delete(key);
    return null;
  }
  return entry.value;
}

function cacheSet<T>(cache: Map<string, CacheEntry<T>>, key: string, value: T, ttlMs: number): void {
  if (cache.size >= MAX_CACHE_ENTRIES) {
    // 简单淘汰：按插入顺序删掉最早的一批，避免内存无限增长
    const dropCount = Math.ceil(MAX_CACHE_ENTRIES / 5);
    let removed = 0;
    for (const existingKey of cache.keys()) {
      cache.delete(existingKey);
      if (++removed >= dropCount) break;
    }
  }
  cache.set(key, { value, expiresAt: Date.now() + ttlMs });
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, Math.max(0, ms)));
}

/** 带超时的 fetch（超时只管到响应头，body 由调用方读取） */
async function fetchWithTimeout(
  url: string,
  init: RequestInit,
  timeoutMs: number
): Promise<Response> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), Math.max(200, timeoutMs));
  try {
    return await fetch(url, { ...init, signal: controller.signal });
  } finally {
    clearTimeout(timer);
  }
}

// ---------- 单次取音源尝试 ----------

type AudioAttempt =
  | { kind: 'ok'; url: string; br: number | null; sizeBytes: number | null }
  | { kind: 'unavailable' }
  | { kind: 'error'; reason: string };

/**
 * HEAD 取 Content-Length（3s 超时）。
 * Meting 兜底拿到的直链没有 size，用它补上，避免客户端显示「未知大小」；
 * 失败只是一次网络问题，不判 error（保持 null）。
 */
async function headContentLength(url: string, timeoutMs = 3000): Promise<number | null> {
  try {
    const res = await fetchWithTimeout(
      url,
      { method: 'HEAD', headers: { 'User-Agent': BROWSER_UA, Accept: '*/*' }, redirect: 'follow' },
      timeoutMs
    );
    if (!res.ok) return null;
    const length = Number(res.headers.get('content-length') || 0);
    return Number.isFinite(length) && length > 0 ? length : null;
  } catch {
    return null;
  }
}

/** GDStudio 单次尝试（url 为空 = 上游明确无音源；503/超时 = 服务故障） */
async function tryGdAudioUrl(
  sourceId: number,
  source: string,
  br: number | null,
  timeoutMs: number
): Promise<AudioAttempt> {
  const brPart = br !== null ? `&br=${br}` : '';
  const url = `${GD_BASE}?types=url&source=${encodeURIComponent(source)}&id=${sourceId}${brPart}`;
  try {
    const res = await fetchWithTimeout(
      url,
      {
        headers: { 'User-Agent': BROWSER_UA, Accept: 'application/json, text/plain, */*' },
        redirect: 'follow',
      },
      timeoutMs
    );
    if (!res.ok) return { kind: 'error', reason: `GDStudio HTTP ${res.status}` };
    const data: unknown = await res.json().catch(() => null);
    const record = Array.isArray(data) ? asRecord(data[0]) : asRecord(data);
    if (!record) return { kind: 'error', reason: 'GDStudio 返回内容无法解析' };
    const rawUrl = asString(record.url);
    // 上游**明确**返回空 url：VIP / 无版权（不能当服务故障）
    if (!rawUrl || !/^https?:\/\//i.test(rawUrl)) return { kind: 'unavailable' };
    const parsedBr = asNumber(record.br);
    const parsedSize = asNumber(record.size);
    return {
      kind: 'ok',
      url: rawUrl,
      br: parsedBr !== null && parsedBr > 0 ? parsedBr : br,
      sizeBytes: parsedSize !== null && parsedSize > 0 ? parsedSize : null,
    };
  } catch (err) {
    return { kind: 'error', reason: err instanceof Error ? err.message : String(err) };
  }
}

/** Meting 镜像兜底：302 → Location 即真实 mp3 直链 */
async function tryMetingAudioUrl(
  sourceId: number,
  source: string,
  timeoutMs: number
): Promise<AudioAttempt> {
  const metingUrl = `${METING_BASE}?server=${encodeURIComponent(source)}&type=url&id=${sourceId}`;
  try {
    // 先试 redirect:'manual' 读 Location（某些运行时会返回 opaque-redirect，读不到再走 HEAD）
    const res = await fetchWithTimeout(
      metingUrl,
      { headers: { 'User-Agent': BROWSER_UA, Accept: '*/*' }, redirect: 'manual' },
      timeoutMs
    );
    const location = res.headers.get('location');
    if (location && /^https?:\/\//i.test(location)) {
      return { kind: 'ok', url: location, br: null, sizeBytes: null };
    }
    if (res.status === 200) {
      const contentType = (res.headers.get('content-type') || '').toLowerCase();
      if (contentType.startsWith('audio/') || contentType.includes('octet-stream')) {
        return { kind: 'ok', url: metingUrl, br: null, sizeBytes: null };
      }
      return { kind: 'error', reason: 'Meting 返回非音频内容' };
    }
    if (res.status === 404 || res.status === 403) return { kind: 'unavailable' };

    // 兜底：HEAD 跟随重定向后 response.url 就是最终直链
    const head = await fetchWithTimeout(
      metingUrl,
      { method: 'HEAD', headers: { 'User-Agent': BROWSER_UA, Accept: '*/*' }, redirect: 'follow' },
      timeoutMs
    );
    if (head.ok) {
      const finalUrl = head.url && /^https?:\/\//i.test(head.url) ? head.url : metingUrl;
      return { kind: 'ok', url: finalUrl, br: null, sizeBytes: null };
    }
    if (head.status === 404 || head.status === 403) return { kind: 'unavailable' };
    return { kind: 'error', reason: `Meting HTTP ${head.status}` };
  } catch (err) {
    return { kind: 'error', reason: err instanceof Error ? err.message : String(err) };
  }
}

/** GDStudio 原始搜索结果 → 契约候选（含批量补齐封面/时长） */
async function mapGdSearchItems(
  data: unknown,
  count: number,
  source: string
): Promise<ImportCandidate[]> {
  const items = Array.isArray(data) ? data : [];
  const candidates: ImportCandidate[] = [];
  for (const raw of items.slice(0, count)) {
    const item = asRecord(raw);
    if (!item) continue;
    // url_id 是取音源用的 id；没有就退回 id
    const sourceId = asPositiveInt(item.url_id) ?? asPositiveInt(item.id);
    if (sourceId === null) continue; // 非数字 id（joox 等）直接跳过
    candidates.push({
      sourceId,
      title: asString(item.name) ?? '',
      artist: artistNames(item.artist),
      album: asString(item.album),
      durationMs: null,
      coverUrl: null,
    });
  }
  if (candidates.length === 0) return candidates;

  // 尽力补齐封面 + 时长（网易云详情；失败静默降级）
  if (source === 'netease') {
    try {
      const details = await neteaseSongDetail(
        candidates.map((c) => c.sourceId),
        8000
      );
      const byId = new Map(details.map((d) => [d.sourceId, d]));
      for (const candidate of candidates) {
        const detail = byId.get(candidate.sourceId);
        if (!detail) continue;
        candidate.coverUrl = detail.coverUrl;
        if (!candidate.album) candidate.album = detail.album;
        candidate.durationMs = detail.durationMs;
      }
    } catch (err) {
      console.error('导入候选封面/时长补齐失败（忽略）:', err);
    }
  }
  return candidates;
}

/**
 * 搜索（目前只支持网易云：sourceId 必须是数字，joox 等的 id 是字符串无法满足契约）。
 *
 * 两段式：
 *   1) GDStudio（预算 6s，含重试）—— 高峰期 503 率 70~90%，可能一直失败；
 *   2) 兜底网易云官方搜索 neteaseSearch（CF 出口明文可用）——
 *      它返回的 song id 与 GDStudio 的 url_id 同值，可直接喂给 GD/Meting 取音源。
 * 两路都失败才抛 MusicSourceUnavailableError（路由层 502「服务繁忙」）。
 */
export async function searchMusicSource(
  keyword: string,
  count = 20,
  page = 1,
  source = 'netease'
): Promise<MusicSearchResult> {
  const kw = keyword.trim();
  if (!kw) return { provider: 'gdstudio', candidates: [] };

  const pageNum = Math.max(1, Math.trunc(page));
  const cacheKey = `search:${source}:${kw.toLowerCase()}:${pageNum}:${count}`;
  const cached = cacheGet(searchCache, cacheKey);
  if (cached) {
    return {
      provider: cached.provider,
      candidates: cached.candidates.map((item) => ({ ...item })),
    };
  }

  // 1) GDStudio 主源（预算 6s；搜索接口高峰期同样会连续 503）
  const gdUrl =
    `${GD_BASE}?types=search&source=${encodeURIComponent(source)}` +
    `&name=${encodeURIComponent(kw)}&count=${count}&pages=${pageNum}`;
  const gdDeadline = Date.now() + SEARCH_GD_BUDGET_MS;
  let data: unknown = null;
  let gdError = '';
  for (let attempt = 0; attempt < 8; attempt++) {
    if (Date.now() >= gdDeadline) break;
    try {
      data = await fetchGdJson(gdUrl, Math.min(SEARCH_ATTEMPT_TIMEOUT_MS, gdDeadline - Date.now()));
      break;
    } catch (err) {
      gdError = err instanceof Error ? err.message : String(err);
      console.error(`GDStudio 搜索第 ${attempt + 1} 次失败:`, gdError);
      if (Date.now() + RETRY_BACKOFF_MS < gdDeadline) {
        await sleep(Math.min(500, RETRY_BACKOFF_MS * (attempt + 1)));
      }
    }
  }

  if (data !== null) {
    const candidates = await mapGdSearchItems(data, count, source);
    const result: MusicSearchResult = { provider: 'gdstudio', candidates };
    cacheSet(searchCache, cacheKey, result, SEARCH_CACHE_TTL_MS);
    return { provider: result.provider, candidates: candidates.map((item) => ({ ...item })) };
  }

  // 2) 兜底：网易云官方搜索
  console.error('GDStudio 搜索失败，回退网易云官方搜索:', gdError);
  try {
    const neteaseCandidates = await neteaseSearch(kw, Math.min(20, count));
    const candidates: ImportCandidate[] = neteaseCandidates.map((item) => ({
      sourceId: item.sourceId,
      title: item.title,
      artist: item.artist,
      album: item.album,
      durationMs: item.durationMs,
      coverUrl: item.coverUrl,
    }));
    const result: MusicSearchResult = { provider: 'netease', candidates };
    cacheSet(searchCache, cacheKey, result, SEARCH_CACHE_TTL_MS);
    return { provider: 'netease', candidates: candidates.map((item) => ({ ...item })) };
  } catch (err) {
    console.error('网易云官方搜索兜底也失败:', err);
    throw new MusicSourceUnavailableError(
      err instanceof Error ? err.message : gdError || '音源搜索失败'
    );
  }
}

/**
 * 取音源地址（**三态**，成功/明确无音源写 4 分钟短缓存，服务故障不缓存）。
 *
 * 尝试链（每步之间 200~300ms 退避，最多 2 轮，整体预算约 9.5s）：
 *   a) GDStudio br=320 → b) GDStudio 不带 br → c) GDStudio br=128 → d) Meting 镜像
 *
 * 判定：
 *   · GD 三种参数都没报错、且都明确返回空 url → unavailable（真·VIP/无版权）
 *   · GD 有超时/503/解析失败 → error（服务故障，可重试）
 *   · GD 全空（无故障）但拿到了 Meting 的明确 404/403 → unavailable
 */
export async function fetchAudioUrl(sourceId: number, source = 'netease'): Promise<AudioUrlResult> {
  const cacheKey = `url:${source}:${sourceId}`;
  const cached = cacheGet(urlCache, cacheKey);
  if (cached) return cached;

  const deadline = Date.now() + URL_TOTAL_BUDGET_MS;
  const gdBitrates: Array<number | null> = [320, null, 128];
  let gdExplicitUnavailable = 0;
  let gdErrors = 0;
  let metingExplicitUnavailable = 0;
  let metingErrors = 0;
  let lastError = '';

  const timeoutForAttempt = (): number => Math.min(URL_ATTEMPT_TIMEOUT_MS, deadline - Date.now());

  const acceptOk = async (
    attempt: Extract<AudioAttempt, { kind: 'ok' }>
  ): Promise<AudioUrlResult> => {
    // size 缺失（Meting 兜底常见）→ HEAD 一次取 Content-Length
    let sizeBytes = attempt.sizeBytes;
    if (sizeBytes === null) sizeBytes = await headContentLength(attempt.url, 3000);
    const result: AudioUrlResult = {
      status: 'ok',
      url: attempt.url,
      br: attempt.br,
      sizeBytes,
    };
    cacheSet(urlCache, cacheKey, result, URL_CACHE_TTL_MS);
    return result;
  };

  for (let round = 0; round < 2; round++) {
    // a) b) c) GDStudio 三种参数组合
    for (const br of gdBitrates) {
      if (Date.now() >= deadline) break;
      const attempt = await tryGdAudioUrl(sourceId, source, br, timeoutForAttempt());
      if (attempt.kind === 'ok') return acceptOk(attempt);
      if (attempt.kind === 'unavailable') gdExplicitUnavailable += 1;
      else {
        gdErrors += 1;
        lastError = attempt.reason;
      }
      await sleep(RETRY_BACKOFF_MS);
    }

    // d) Meting 镜像兜底
    if (Date.now() < deadline) {
      const attempt = await tryMetingAudioUrl(sourceId, source, timeoutForAttempt());
      if (attempt.kind === 'ok') return acceptOk(attempt);
      if (attempt.kind === 'unavailable') metingExplicitUnavailable += 1;
      else {
        metingErrors += 1;
        lastError = attempt.reason;
      }
      await sleep(RETRY_BACKOFF_MS);
    }
  }

  let result: AudioUrlResult;
  if (gdErrors === 0 && gdExplicitUnavailable > 0) {
    // 主源（GDStudio）明确说没有音源，且没有任何服务故障 → 真·VIP/无版权
    result = { status: 'unavailable' };
  } else if (gdErrors > 0) {
    // 主源出现超时/503/解析失败 → 服务故障（宁可让客户端重试，也不要谎报无版权）
    result = { status: 'error', reason: lastError || '主源服务异常' };
  } else if (metingExplicitUnavailable > 0) {
    result = { status: 'unavailable' };
  } else {
    result = {
      status: 'error',
      reason:
        lastError ||
        (metingErrors > 0 ? '备用源服务异常' : '多次尝试后仍未取到音源'),
    };
  }

  if (result.status === 'unavailable') {
    cacheSet(urlCache, cacheKey, result, URL_CACHE_TTL_MS);
  }
  return result;
}

/**
 * 下载音频到内存（流式累计，超限立刻中止）。
 * 失败 / 超限用结果对象返回，方便路由层给 413 / 502 文案。
 */
export async function downloadAudio(
  url: string,
  maxBytes = MAX_AUDIO_BYTES
): Promise<AudioDownloadResult> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), AUDIO_TIMEOUT_MS);
  try {
    const res = await fetch(url, {
      headers: { 'User-Agent': BROWSER_UA, Accept: '*/*' },
      signal: controller.signal,
      redirect: 'follow',
    });
    if (!res.ok && res.status !== 206) return { ok: false, reason: 'failed' };

    const contentLength = Number(res.headers.get('content-length') || 0);
    if (contentLength > maxBytes) return { ok: false, reason: 'too_large' };

    const reader = res.body?.getReader();
    if (!reader) {
      const buf = new Uint8Array(await res.arrayBuffer());
      if (buf.length > maxBytes) return { ok: false, reason: 'too_large' };
      if (buf.length === 0) return { ok: false, reason: 'failed' };
      return { ok: true, bytes: buf };
    }

    const chunks: Uint8Array[] = [];
    let total = 0;
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (!value || value.length === 0) continue;
      if (total + value.length > maxBytes) {
        await reader.cancel().catch(() => {});
        return { ok: false, reason: 'too_large' };
      }
      chunks.push(value);
      total += value.length;
    }
    if (total === 0) return { ok: false, reason: 'failed' };

    const bytes = new Uint8Array(total);
    let offset = 0;
    for (const chunk of chunks) {
      bytes.set(chunk, offset);
      offset += chunk.length;
    }
    return { ok: true, bytes };
  } catch {
    return { ok: false, reason: 'failed' };
  } finally {
    clearTimeout(timer);
  }
}

// ---------- MP3 时长估算（纯手写，不引入依赖） ----------

const MPEG1_L3_BITRATES = [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320];
const MPEG2_L3_BITRATES = [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160];
const MPEG1_RATES = [44100, 48000, 32000];
const MPEG2_RATES = [22050, 24000, 16000];
const MPEG25_RATES = [11025, 12000, 8000];

function syncSafeInt(b: Uint8Array, off: number): number {
  return (
    ((b[off] & 0x7f) << 21) |
    ((b[off + 1] & 0x7f) << 14) |
    ((b[off + 2] & 0x7f) << 7) |
    (b[off + 3] & 0x7f)
  );
}

/**
 * 估算 MP3 时长（秒）。思路：
 *   · 跳过 ID3v2 标签，找第一个 MPEG Layer III 帧头；
 *   · 若有 Xing/Info 头且带 frame 数（VBR），按帧数算；
 *   · 否则按 CBR 估算：字节数 * 8 / 比特率。
 * 不是 MP3 或解析失败返回 0（调用方回退到 0）。
 */
export function estimateMp3DurationSec(bytes: Uint8Array): number {
  if (!bytes || bytes.length < 4) return 0;

  let start = 0;
  if (bytes[0] === 0x49 && bytes[1] === 0x44 && bytes[2] === 0x33) {
    // "ID3"
    const tagSize = syncSafeInt(bytes, 6);
    if (tagSize > 0 && 10 + tagSize < bytes.length) start = 10 + tagSize;
  }

  // 在前 64KB 内找帧同步（允许标签后残留填充字节）
  let framePos = -1;
  const scanEnd = Math.min(bytes.length - 4, start + 64 * 1024);
  for (let i = start; i <= scanEnd; i++) {
    if (bytes[i] === 0xff && (bytes[i + 1] & 0xe0) === 0xe0) {
      framePos = i;
      break;
    }
  }
  if (framePos < 0) return 0;

  const b1 = bytes[framePos + 1];
  const b2 = bytes[framePos + 2];
  const versionBits = (b1 >> 3) & 0x03; // 0=MPEG2.5 2=MPEG2 3=MPEG1
  const layerBits = (b1 >> 1) & 0x03; // 1=Layer III
  if (versionBits === 1 || layerBits !== 1) return 0;

  const mpeg1 = versionBits === 3;
  const bitrateIndex = (b2 >> 4) & 0x0f;
  const rateIndex = (b2 >> 2) & 0x03;
  const bitrates = mpeg1 ? MPEG1_L3_BITRATES : MPEG2_L3_BITRATES;
  const sampleRates = mpeg1 ? MPEG1_RATES : versionBits === 2 ? MPEG2_RATES : MPEG25_RATES;
  const bitrateKbps = bitrates[bitrateIndex] ?? 0;
  const sampleRate = sampleRates[rateIndex] ?? 0;
  if (!bitrateKbps || !sampleRate) return 0;

  const samplesPerFrame = mpeg1 ? 1152 : 576;
  const sideInfoSize = mpeg1 ? 32 : 17;

  // Xing / Info 头（VBR 时带总帧数）
  const xingPos = framePos + 4 + sideInfoSize;
  if (xingPos + 12 <= bytes.length) {
    const tag =
      String.fromCharCode(bytes[xingPos], bytes[xingPos + 1], bytes[xingPos + 2], bytes[xingPos + 3]);
    if (tag === 'Xing' || tag === 'Info') {
      const flags =
        ((bytes[xingPos + 4] << 24) |
          (bytes[xingPos + 5] << 16) |
          (bytes[xingPos + 6] << 8) |
          bytes[xingPos + 7]) >>>
        0;
      if (flags & 0x01) {
        const frames =
          (((bytes[xingPos + 8] << 24) |
            (bytes[xingPos + 9] << 16) |
            (bytes[xingPos + 10] << 8) |
            bytes[xingPos + 11]) >>>
            0);
        if (frames > 0) {
          const seconds = (frames * samplesPerFrame) / sampleRate;
          if (Number.isFinite(seconds) && seconds > 0 && seconds < 6 * 3600) return Math.round(seconds);
        }
      }
    }
  }

  // CBR 估算（扣掉尾部 ID3v1 的 128 字节）
  let audioBytes = bytes.length - framePos;
  if (
    audioBytes > 128 &&
    bytes[bytes.length - 128] === 0x54 &&
    bytes[bytes.length - 127] === 0x41 &&
    bytes[bytes.length - 126] === 0x47
  ) {
    audioBytes -= 128;
  }
  const seconds = (audioBytes * 8) / (bitrateKbps * 1000);
  if (!Number.isFinite(seconds) || seconds <= 0 || seconds > 6 * 3600) return 0;
  return Math.round(seconds);
}
