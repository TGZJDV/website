// ============================================================
// 网易云音乐「联网标签」查询（服务端，纯 fetch，无第三方依赖）
//
// 用途：管理员标签工具二期 —— 搜网易云、拿候选、取详情封面。
// 已在实测中确认可用的两个接口（均需 Referer + 常规 UA）：
//   1) 搜索：GET /api/search/get/web?s=<kw>&type=1&limit=5&offset=0
//      → { result: { songCount, songs: [{ id, name, artists:[{name}],
//                                        album:{ id, name, picId }, duration }] } }
//   2) 详情：GET /api/song/detail?ids=[<id>,...]&id=<首个 id>
//      → { songs: [{ id, name, artists:[{name}], album:{ name, picUrl }, duration }] }
//      注意 ids 与 id **两个参数都要带**，只带一个会返回空；
//      ids 支持一次传多个（5 条候选可用一次请求补齐封面）。
//   3) 歌词：GET /api/song/lyric?id=<id>&lv=1&kv=1&tv=-1
//      → { lrc:{ lyric }, tlyric:{ lyric }, klyric:{...}, ... }（明文 JSON）
//
// 可靠性约定：
//   · 单次上游请求超时（默认 8s），超时/网络错误/非 2xx/JSON 解析失败
//     统一抛 NeteaseUnavailableError，由路由层转成 502 可读文案；
//   · 封面是「尽力而为」：封面获取失败只让对应 coverUrl 为 null，
//     绝不让整个搜索请求失败。
// ============================================================
import { sniffImageMime } from './id3';

const NETEASE_BASE = 'https://music.163.com';
const DEFAULT_TIMEOUT_MS = 8000;

/** 网易云接口要求的请求头（缺 Referer 会拿不到数据） */
const NETEASE_JSON_HEADERS: Record<string, string> = {
  Referer: 'https://music.163.com/',
  'User-Agent':
    'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36',
  Accept: 'application/json, text/plain, */*',
};

/** 封面 CDN 请求头（实测免 Referer 也可，但带上更稳） */
const NETEASE_IMAGE_HEADERS: Record<string, string> = {
  Referer: 'https://music.163.com/',
  'User-Agent': NETEASE_JSON_HEADERS['User-Agent'],
};

/** 上游不可达 / 超时 / 返回异常（路由层统一转 502） */
export class NeteaseUnavailableError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'NeteaseUnavailableError';
  }
}

/** 搜索候选（契约字段：sourceId/title/artist/album/durationMs/coverUrl） */
export type NeteaseCandidate = {
  sourceId: number;
  title: string;
  artist: string;
  album: string | null;
  durationMs: number | null;
  coverUrl: string | null;
};

/** 歌曲详情（应用标签用） */
export type NeteaseSongDetail = {
  sourceId: number;
  title: string;
  artist: string;
  album: string | null;
  durationMs: number | null;
  coverUrl: string | null;
};

/** 封面二进制 + MIME */
export type NeteaseCover = {
  bytes: Uint8Array;
  mime: string;
};

/** 歌词（plain LRC + 翻译 + 逐字 yrc） */
export type NeteaseLyric = {
  /** 逐行 LRC 原文 */
  lrc: string | null;
  /** 中英翻译 LRC 原文 */
  tlyric: string | null;
  /** 逐字歌词 yrc 原文（很多歌没有，为 null）；用 yrcToEnhancedLrc 转换 */
  yrc: string | null;
};

// ---------- JSON 取值小工具（上游字段是不可信外部数据） ----------

function asRecord(value: unknown): Record<string, unknown> | null {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null;
}

function asArray(value: unknown): unknown[] {
  return Array.isArray(value) ? value : [];
}

function asString(value: unknown): string | null {
  if (typeof value !== 'string') return null;
  const v = value.trim();
  return v ? v : null;
}

function asNumber(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null;
}

function asPositiveInt(value: unknown): number | null {
  const n = asNumber(value);
  return n !== null && n > 0 ? Math.trunc(n) : null;
}

/** artists 数组 → "歌手A / 歌手B" */
function artistNames(value: unknown): string {
  const names = asArray(value)
    .map((item) => asString(asRecord(item)?.name))
    .filter((name): name is string => name !== null);
  return names.join(' / ');
}

/** 带超时的 JSON GET；任何异常统一抛 NeteaseUnavailableError */
async function fetchNeteaseJson(url: string, timeoutMs = DEFAULT_TIMEOUT_MS): Promise<unknown> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      headers: NETEASE_JSON_HEADERS,
      signal: controller.signal,
      redirect: 'follow',
    });
    if (!res.ok) throw new NeteaseUnavailableError(`网易云返回 HTTP ${res.status}`);
    return await res.json();
  } catch (err) {
    if (err instanceof NeteaseUnavailableError) throw err;
    const reason = err instanceof Error ? err.message : String(err);
    throw new NeteaseUnavailableError(`网易云请求失败：${reason}`);
  } finally {
    clearTimeout(timer);
  }
}

/**
 * 批量取歌曲详情。
 * ids 支持多个（一次请求即可覆盖 search 的 5 条候选，减少上游请求数）。
 */
export async function neteaseSongDetail(
  ids: number[],
  timeoutMs = DEFAULT_TIMEOUT_MS
): Promise<NeteaseSongDetail[]> {
  const list = ids.filter((id) => Number.isFinite(id) && id > 0);
  if (list.length === 0) return [];

  const idsParam = encodeURIComponent(`[${list.join(',')}]`);
  // 两个参数都要带：ids 决定返回哪些歌，id 是网易云前端缓存键（缺一会返回空）
  const url = `${NETEASE_BASE}/api/song/detail?ids=${idsParam}&id=${list[0]}`;
  const data = await fetchNeteaseJson(url, timeoutMs);

  const songs = asArray(asRecord(data)?.songs);
  const details: NeteaseSongDetail[] = [];
  for (const raw of songs) {
    const song = asRecord(raw);
    if (!song) continue;
    const sourceId = asPositiveInt(song.id);
    if (sourceId === null) continue;
    const album = asRecord(song.album);
    details.push({
      sourceId,
      title: asString(song.name) ?? '',
      artist: artistNames(song.artists),
      album: asString(album?.name),
      durationMs: asNumber(song.duration),
      coverUrl: asString(album?.picUrl),
    });
  }
  return details;
}

/**
 * 搜索网易云歌曲，返回最多 limit 条候选。
 * 候选的封面通过一次批量详情请求补齐；详情失败/超时只让 coverUrl 为 null，
 * 不影响搜索本身（搜索接口本身不可用时才抛 NeteaseUnavailableError）。
 */
export async function neteaseSearch(
  keyword: string,
  limit = 5,
  enrichCover = true
): Promise<NeteaseCandidate[]> {
  const kw = keyword.trim();
  if (!kw) return [];

  // ⚠️ 必须用 /api/search/get（老端点）。
  // 换成 /api/search/get/web 时，网易云会对**境外 IP**（Cloudflare Worker 出口）
  // 返回加密密文 {"result":"<hex>"}，完全解析不出 JSON；老端点仍是明文。
  // 已实测：CF 出口 200 + 明文，约 450~900ms。
  const url = `${NETEASE_BASE}/api/search/get?s=${encodeURIComponent(kw)}&type=1&limit=${limit}&offset=0`;
  const data = await fetchNeteaseJson(url);
  const result = asRecord(asRecord(data)?.result);
  const songs = asArray(result?.songs);

  const candidates: NeteaseCandidate[] = [];
  for (const raw of songs.slice(0, limit)) {
    const song = asRecord(raw);
    if (!song) continue;
    const sourceId = asPositiveInt(song.id);
    if (sourceId === null) continue;
    const album = asRecord(song.album);
    candidates.push({
      sourceId,
      title: asString(song.name) ?? '',
      artist: artistNames(song.artists),
      album: asString(album?.name),
      durationMs: asNumber(song.duration),
      coverUrl: null,
    });
  }
  if (!enrichCover || candidates.length === 0) return candidates;

  // 尽力补齐封面（短超时，失败静默降级为 coverUrl:null）
  try {
    const details = await neteaseSongDetail(
      candidates.map((c) => c.sourceId),
      5000
    );
    const byId = new Map(details.map((d) => [d.sourceId, d]));
    for (const candidate of candidates) {
      const detail = byId.get(candidate.sourceId);
      if (!detail) continue;
      candidate.coverUrl = detail.coverUrl;
      if (!candidate.album) candidate.album = detail.album;
      if (candidate.durationMs === null) candidate.durationMs = detail.durationMs;
    }
  } catch (err) {
    console.error('网易云封面补齐失败（忽略）:', err);
  }
  return candidates;
}

// ---------- yrc（逐字歌词）→ Enhanced LRC ----------
// 格式真源：docs/client-contracts.md 第 1 节（三端共用，改动必须同步文档）。
// 原格式：`[行起始ms,行时长ms](首字起始ms,首字时长ms,?)文本(下一字起始,...)文本...`
// 输出：  `[mm:ss.xx]<mm:ss.xx>文本<mm:ss.xx>文本...`

/** 毫秒 → mm:ss.xx（毫秒截断到百分秒，分钟/秒补零） */
function formatLrcTime(ms: number): string {
  const total = Number.isFinite(ms) && ms > 0 ? Math.trunc(ms) : 0;
  const minutes = Math.floor(total / 60000);
  const seconds = Math.floor((total % 60000) / 1000);
  const hundredths = Math.floor((total % 1000) / 10);
  return `${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')}.${String(hundredths).padStart(2, '0')}`;
}

/** 判断 index 处是否是一个 yrc 片段组 `(start,dur,tag)` */
function isYrcFragmentGroupAt(text: string, index: number): boolean {
  return /^\(\d+\s*,\s*\d+(?:\s*,\s*-?\d+)?\)/.test(text.slice(index, index + 40));
}

/**
 * yrc → Enhanced LRC（契约 1.1）。这是**格式唯一实现**。
 *
 * - 行时间取 `[行起始ms,行时长ms]` 的起始；各片段时间取 `(start,dur,tag)` 的 start
 * - `[0,0]` 这类元信息行（作词/作曲）照常输出，时间即 00:00.00
 * - 无法解析 / 空内容 → 返回 null（调用方回退 plain lrc）
 * - 片段文本原样保留（英文单词间的空格有意义），只去掉行首第一段的前导空白与行尾空白
 */
export function yrcToEnhancedLrc(yrc: string): string | null {
  if (typeof yrc !== 'string' || !yrc.trim()) return null;

  const out: string[] = [];
  for (const rawLine of yrc.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line) continue;

    const header = /^\[(\d+),(\d+)\]/.exec(line);
    if (!header) continue;
    const lineStart = Number(header[1]);
    let pos = header[0].length;

    const fragments: Array<{ start: number; text: string }> = [];
    while (pos < line.length) {
      if (!isYrcFragmentGroupAt(line, pos)) break;
      const close = line.indexOf(')', pos);
      if (close < 0) break;
      const start = Number(line.slice(pos + 1, close).split(',')[0]);
      if (!Number.isFinite(start)) break;
      pos = close + 1;

      // 片段文本直到下一个「像片段组」的 '(' 或行尾（歌词本身可能含普通括号）
      let next = -1;
      for (let i = pos; i < line.length; i++) {
        if (line[i] === '(' && isYrcFragmentGroupAt(line, i)) {
          next = i;
          break;
        }
      }
      const text = next === -1 ? line.slice(pos) : line.slice(pos, next);
      fragments.push({ start, text });
      if (next === -1) {
        pos = line.length;
        break;
      }
      pos = next;
    }

    if (fragments.length === 0) continue; // 无法解析的行直接跳过

    let body = fragments
      .map(
        (fragment, index) =>
          `<${formatLrcTime(fragment.start)}>${
            index === 0 ? fragment.text.replace(/^\s+/, '') : fragment.text
          }`
      )
      .join('');
    body = body.replace(/\s+$/, '');
    out.push(`[${formatLrcTime(lineStart)}]${body}`);
  }

  return out.length > 0 ? out.join('\n') : null;
}

/**
 * 取网易云歌词（plain LRC + 翻译 + 逐字 yrc）。
 * 上游不可达 / 非 2xx 抛 NeteaseUnavailableError（路由层按“少几条候选”降级）；
 * 正常响应但没有歌词时对应字段为 null。
 */
export async function neteaseLyric(id: number, timeoutMs = DEFAULT_TIMEOUT_MS): Promise<NeteaseLyric> {
  // lv/kv/tv 传 -1 关闭多余内容；yv=1 请求逐字歌词（yrc）
  const url = `${NETEASE_BASE}/api/song/lyric?id=${id}&lv=-1&kv=-1&tv=-1&rv=1&yv=1`;
  const data = await fetchNeteaseJson(url, timeoutMs);
  const root = asRecord(data);
  return {
    lrc: asString(asRecord(root?.lrc)?.lyric),
    tlyric: asString(asRecord(root?.tlyric)?.lyric),
    yrc: asString(asRecord(root?.yrc)?.lyric),
  };
}

/**
 * 下载网易云封面（尽力而为）：失败返回 null，不抛错。
 * 供 apply-online-tags 使用（调用方决定 502 文案）。
 */
export async function neteaseCover(url: string, timeoutMs = 10000): Promise<NeteaseCover | null> {
  if (!/^https?:\/\//i.test(url)) return null;

  // 原图常有 4~5MB（实测 4.66MB），这里要的只是封面，走网易云的缩放参数降到 500x500
  // （实测 ~330KB，对象存储和客户端都轻松很多）
  const target = url.includes('?') ? url : `${url}?param=500y500`;

  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(target, {
      headers: NETEASE_IMAGE_HEADERS,
      signal: controller.signal,
      redirect: 'follow',
    });
    if (!res.ok) return null;
    const buf = await res.arrayBuffer();
    if (buf.byteLength === 0 || buf.byteLength > 12 * 1024 * 1024) return null;
    const bytes = new Uint8Array(buf);
    // 网易云 Content-Type 常见 image/jpg，统一按字节头嗅探更可靠
    return { bytes, mime: sniffImageMime(bytes) };
  } catch {
    return null;
  } finally {
    clearTimeout(timer);
  }
}
