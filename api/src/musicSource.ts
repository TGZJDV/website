// ============================================================
// 联网导入音源：GDStudio 公共实例封装
//   https://music-api.gdstudio.xyz/api.php
//
// 实测可用（无需 key）：
//   · 搜索：?types=search&source=netease&name=<kw>&count=20&pages=1
//     → 200 JSON 数组 [{ id, name, artist:[...], album, pic_id, url_id, lyric_id, source }]
//       注意 id / url_id / lyric_id 都是**数字字符串**（网易云 song id）
//   · 取音源：?types=url&source=netease&id=<url_id>&br=320
//     → { url, br, size }；VIP / 无版权歌曲返回 url:"" br:0 size:0
//
// 可靠性约定：
//   · 每个外部请求 8~15s 超时；
//   · 搜索 / 取 URL 失败抛 MusicSourceUnavailableError（路由层转 502 可读文案）；
//   · 音频下载失败/超限用结果对象返回，不抛异常；
//   · 时长估算纯手写 MP3 头解析（CBR / Xing-VBR），不引入任何依赖。
// ============================================================
import { neteaseSongDetail } from './netease';

const GD_BASE = 'https://music-api.gdstudio.xyz/api.php';
const DEFAULT_TIMEOUT_MS = 12000;
const AUDIO_TIMEOUT_MS = 15000;
/** 单个音频上限 100MB（与现有上传上限一致） */
export const MAX_AUDIO_BYTES = 100 * 1024 * 1024;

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

/** 音源地址（url 为空 = VIP/无版权） */
export type MusicSourceAudioUrl = {
  url: string | null;
  br: number | null;
  sizeBytes: number | null;
};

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

/**
 * 搜索（目前只支持网易云：sourceId 必须是数字，joox 等的 id 是字符串无法满足契约）。
 * 候选的封面 / 时长用现有 neteaseSongDetail 批量补齐（失败只降级为 null，不影响搜索）。
 */
export async function searchMusicSource(
  keyword: string,
  count = 20,
  page = 1,
  source = 'netease'
): Promise<ImportCandidate[]> {
  const kw = keyword.trim();
  if (!kw) return [];

  const url =
    `${GD_BASE}?types=search&source=${encodeURIComponent(source)}` +
    `&name=${encodeURIComponent(kw)}&count=${count}&pages=${Math.max(1, Math.trunc(page))}`;
  const data = await fetchGdJson(url);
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

/** 取音源地址；url 为空表示 VIP / 无版权 */
export async function fetchAudioUrl(
  sourceId: number,
  source = 'netease',
  br = 320
): Promise<MusicSourceAudioUrl> {
  const url = `${GD_BASE}?types=url&source=${encodeURIComponent(source)}&id=${sourceId}&br=${br}`;
  const data = await fetchGdJson(url);
  const record = Array.isArray(data) ? asRecord(data[0]) : asRecord(data);
  if (!record) return { url: null, br: null, sizeBytes: null };

  const rawUrl = asString(record.url);
  const parsedBr = asNumber(record.br);
  const parsedSize = asNumber(record.size);
  return {
    url: rawUrl && /^https?:\/\//i.test(rawUrl) ? rawUrl : null,
    br: parsedBr !== null && parsedBr > 0 ? parsedBr : null,
    sizeBytes: parsedSize !== null && parsedSize > 0 ? parsedSize : null,
  };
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
