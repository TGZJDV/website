// ============================================================
// 联网导入歌曲（管理员）
//   GET  /api/admin/import/search   搜音源（网易云，20 条）
//   POST /api/admin/import/preview  预览（元数据 + 音源可用性 + 是否已在曲库）
//   POST /api/admin/import/save     下载音频 → OSS → 封面 → 歌词 → 写 songs 表
//
// 音源来自 GDStudio 公共实例（见 ../musicSource.ts）；
// 元数据（标题/歌手/专辑/时长/封面）与歌词复用现有 netease.ts。
// ============================================================
import { Hono } from 'hono';
import { z } from 'zod';
import { zValidator } from '@hono/zod-validator';
import type { Env, AppVariables } from '../types';
import type { NeteaseSongDetail } from '../netease';
import { authRequired, requireAdmin } from '../auth';
import { s3 } from '../storage';
import { toPublicSong } from '../utils';
import { neteaseCover, neteaseLyric, neteaseSongDetail, yrcToEnhancedLrc } from '../netease';
import {
  downloadAudio,
  estimateMp3DurationSec,
  fetchAudioUrl,
  searchMusicSource,
} from '../musicSource';

const app = new Hono<{ Bindings: Env; Variables: AppVariables }>();

/**
 * 目前只支持网易云：
 * 契约里 sourceId 是 number，而 GDStudio 的 joox 等源 id 是字符串（如 "wHSvzf..."），
 * 无法用数字表达；netease 的 id/url_id/lyric_id 都是数字。
 */
const SUPPORTED_SOURCE = 'netease';
const UNAVAILABLE_DETAIL = '获取歌曲信息失败（网易云接口不可用），请稍后再试';

type DetailResult =
  | { ok: true; detail: NeteaseSongDetail }
  | { ok: false; reason: 'unavailable' | 'not_found' };

/** 取网易云详情（标题/歌手/专辑/时长/封面） */
async function loadDetail(sourceId: number): Promise<DetailResult> {
  try {
    const details = await neteaseSongDetail([sourceId], 10000);
    const detail = details.find((item) => item.sourceId === sourceId) ?? details[0];
    if (!detail) return { ok: false, reason: 'not_found' };
    return { ok: true, detail };
  } catch (err) {
    console.error('网易云详情获取失败:', err);
    return { ok: false, reason: 'unavailable' };
  }
}

/** 从音频 URL 推断扩展名（默认 mp3） */
function audioExtensionFromUrl(rawUrl: string): string {
  try {
    const path = new URL(rawUrl).pathname;
    const match = /\.([a-z0-9]{2,5})$/i.exec(path);
    const ext = match?.[1]?.toLowerCase();
    if (ext && ['mp3', 'flac', 'm4a', 'aac', 'ogg'].includes(ext)) return ext;
  } catch {
    /* 解析失败按默认 */
  }
  return 'mp3';
}

function audioContentType(ext: string): string {
  switch (ext) {
    case 'flac':
      return 'audio/flac';
    case 'm4a':
      return 'audio/mp4';
    case 'aac':
      return 'audio/aac';
    case 'ogg':
      return 'audio/ogg';
    default:
      return 'audio/mpeg';
  }
}

function coverExtension(mime: string): string {
  if (mime === 'image/png') return 'png';
  if (mime === 'image/webp') return 'webp';
  if (mime === 'image/gif') return 'gif';
  return 'jpg';
}

/** 校验 source（缺省 netease；其它值给出可读 400） */
function normalizeSource(raw: unknown): string | null {
  if (typeof raw !== 'string' || !raw.trim()) return SUPPORTED_SOURCE;
  const source = raw.trim();
  return source === SUPPORTED_SOURCE ? source : null;
}

// ---------- 1) 搜索 ----------
app.get('/search', authRequired, requireAdmin, async (c) => {
  const q = (c.req.query('q') || '').trim();
  const source = normalizeSource(c.req.query('source'));
  const page = Math.max(1, Number(c.req.query('page') || 1) || 1);

  if (!q) return c.json({ error: '请输入搜索关键词' }, 400);
  if (!source) return c.json({ error: '目前仅支持网易云音源（source=netease）' }, 400);

  try {
    const result = await searchMusicSource(q, 20, page, source);
    return c.json({
      success: true,
      source,
      provider: result.provider,
      query: q,
      candidates: result.candidates,
    });
  } catch (err) {
    console.error('音源搜索失败:', err);
    return c.json({ error: '音源搜索服务繁忙，请稍后重试' }, 502);
  }
});

// ---------- 2) 预览 ----------
const previewSchema = z.object({
  source: z.string().optional(),
  sourceId: z.coerce.number().int().positive(),
});

app.post(
  '/preview',
  authRequired,
  requireAdmin,
  zValidator('json', previewSchema, (result, c) => {
    if (!result.success) return c.json({ error: '参数格式不正确' }, 400);
  }),
  async (c) => {
    const body = c.req.valid('json');
    const source = normalizeSource(body.source);
    if (!source) return c.json({ error: '目前仅支持网易云音源（source=netease）' }, 400);

    const detailResult = await loadDetail(body.sourceId);
    if (!detailResult.ok) {
      return detailResult.reason === 'unavailable'
        ? c.json({ error: UNAVAILABLE_DETAIL }, 502)
        : c.json({ error: '网易云没有找到该歌曲' }, 404);
    }
    const detail = detailResult.detail;
    const title = detail.title.trim();
    const artist = detail.artist.trim();
    if (!title) return c.json({ error: '无法获取歌曲标题，请稍后再试' }, 502);

    // 音源三态：ok / unavailable（真·VIP 无版权）/ error（服务故障，客户端可重试）
    // 注意：error 时 HTTP 仍返回 200（预览要能展示元数据），用 audioStatus/audioError 区分
    let audioUrl: string | null = null;
    let br: number | null = null;
    let sizeBytes: number | null = null;
    let audioStatus: 'ok' | 'unavailable' | 'error' = 'error';
    let audioError: string | null = null;

    const audio = await fetchAudioUrl(body.sourceId, source);
    audioStatus = audio.status;
    if (audio.status === 'ok') {
      audioUrl = audio.url;
      br = audio.br;
      sizeBytes = audio.sizeBytes;
    } else if (audio.status === 'error') {
      audioError = '音源服务繁忙，请稍后重试';
      console.error('预览取音源失败:', audio.reason);
    }

    const existing = await c.env.DB.prepare('SELECT id FROM songs WHERE title = ? AND artist = ?')
      .bind(title, artist)
      .first<{ id: number }>();

    return c.json({
      success: true,
      source,
      sourceId: body.sourceId,
      title,
      artist,
      album: detail.album,
      durationMs: detail.durationMs,
      coverUrl: detail.coverUrl,
      audioUrl,
      audioStatus,
      audioError,
      br,
      sizeBytes,
      existingSongId: existing ? Number(existing.id) : null,
    });
  }
);

// ---------- 3) 保存（下载 → OSS → 入库） ----------
const saveSchema = z.object({
  source: z.string().optional(),
  sourceId: z.coerce.number().int().positive(),
  saveLyric: z.boolean().optional(),
});

app.post(
  '/save',
  authRequired,
  requireAdmin,
  zValidator('json', saveSchema, (result, c) => {
    if (!result.success) return c.json({ error: '参数格式不正确' }, 400);
  }),
  async (c) => {
    const user = c.get('user');
    const body = c.req.valid('json');
    const source = normalizeSource(body.source);
    if (!source) return c.json({ error: '目前仅支持网易云音源（source=netease）' }, 400);

    // 元数据（标题/歌手/专辑/时长/封面都来自网易云详情）
    const detailResult = await loadDetail(body.sourceId);
    if (!detailResult.ok) {
      return detailResult.reason === 'unavailable'
        ? c.json({ error: UNAVAILABLE_DETAIL }, 502)
        : c.json({ error: '网易云没有找到该歌曲' }, 404);
    }
    const detail = detailResult.detail;
    const title = detail.title.trim();
    const artist = detail.artist.trim();
    if (!title) return c.json({ error: '无法获取歌曲标题，请稍后再试' }, 502);

    // 重复保护（同 title + artist）
    const dup = await c.env.DB.prepare('SELECT id FROM songs WHERE title = ? AND artist = ?')
      .bind(title, artist)
      .first<{ id: number }>();
    if (dup) return c.json({ error: '曲库中已有同名歌曲' }, 409);

    // a) 取音源（三态：ok / unavailable → 422 / error → 502）
    const audioInfo = await fetchAudioUrl(body.sourceId, source);
    if (audioInfo.status === 'unavailable') {
      return c.json({ error: '该歌曲没有可用音源（可能是 VIP 或版权限制）' }, 422);
    }
    if (audioInfo.status === 'error') {
      console.error('取音源失败:', audioInfo.reason);
      return c.json({ error: '音源服务繁忙，请稍后重试' }, 502);
    }

    // b) 下载音频（100MB 上限）
    const download = await downloadAudio(audioInfo.url);
    if (!download.ok) {
      return download.reason === 'too_large'
        ? c.json({ error: '音频文件超过 100MB，暂不支持导入' }, 413)
        : c.json({ error: '音频下载失败，请稍后再试' }, 502);
    }

    const storage = s3(c.env);
    const uuid = crypto.randomUUID();
    const uploadedKeys: string[] = [];
    const cleanup = async () => {
      for (const key of uploadedKeys) await storage.remove(key).catch(() => {});
    };

    // 音频 → OSS
    const ext = audioExtensionFromUrl(audioInfo.url);
    const audioKey = `songs/${uuid}.${ext}`;
    try {
      await storage.put(audioKey, download.bytes, audioContentType(ext));
      uploadedKeys.push(audioKey);
    } catch (err) {
      console.error('音频上传失败:', err);
      await cleanup();
      return c.json({ error: '音频上传失败，请稍后再试' }, 502);
    }

    // c) 封面（失败不阻塞）
    let coverKey: string | null = null;
    if (detail.coverUrl) {
      const cover = await neteaseCover(detail.coverUrl);
      if (cover) {
        const key = `covers/${uuid}.${coverExtension(cover.mime)}`;
        try {
          await storage.put(key, cover.bytes, cover.mime);
          uploadedKeys.push(key);
          coverKey = key;
        } catch (err) {
          console.error('封面上传失败（忽略）:', err);
        }
      }
    }

    // d) 歌词（失败不阻塞；saveLyric === false 时跳过）
    let lyricsKey: string | null = null;
    if (body.saveLyric !== false) {
      try {
        const lyric = await neteaseLyric(body.sourceId, 8000);
        // 优先存逐字版（yrc → Enhanced LRC，见 docs/client-contracts.md 1.1），拿不到才回退逐行 lrc
        const wordLrc = lyric.yrc ? yrcToEnhancedLrc(lyric.yrc) : null;
        const text = (wordLrc ?? lyric.lrc)?.trim();
        if (text) {
          const key = `lyrics/${uuid}.lrc`;
          await storage.put(key, new TextEncoder().encode(text), 'text/plain; charset=utf-8');
          uploadedKeys.push(key);
          lyricsKey = key;
        }
      } catch (err) {
        console.error('歌词获取/上传失败（忽略）:', err);
      }
    }

    // e) 时长：优先网易云详情给的 durationMs，其次用 MP3 头估算
    let duration =
      detail.durationMs && detail.durationMs > 0
        ? Math.round(detail.durationMs / 1000)
        : estimateMp3DurationSec(download.bytes);
    duration = Math.max(0, Math.min(duration, 24 * 3600));

    // f) 写库
    // 客户端直传的分支拿不到原始字节数，直接问 OSS（HEAD）
    const audioSize =
      (await storage.getObjectSize(audioKey)) ??
      (await storage.getObjectSize(coverKey ?? '')) ??
      0;
    const coverSize = coverKey ? (await storage.getObjectSize(coverKey)) ?? 0 : 0;
    const lyricsSize = lyricsKey ? (await storage.getObjectSize(lyricsKey)) ?? 0 : 0;
    const totalBytes = audioSize + coverSize + lyricsSize;

    let insertResult;
    try {
      insertResult = await c.env.DB.prepare(
        'INSERT INTO songs (title, artist, genre, cover_key, audio_key, lyrics_key, duration, uploader_id, size_bytes) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)'
      )
        .bind(title, artist, '其他', coverKey, audioKey, lyricsKey, duration, user.id, totalBytes)
        .run();
    } catch (err) {
      console.error('导入入库失败:', err);
      await cleanup();
      return c.json({ error: '写入曲库失败，请稍后再试' }, 502);
    }

    const newId = Number(insertResult.meta.last_row_id);
    const row = await c.env.DB.prepare(
      `SELECT s.*, u.username AS uploader_name, u.title AS uploader_title
       FROM songs s JOIN users u ON s.uploader_id = u.id WHERE s.id = ?`
    )
      .bind(newId)
      .first();
    if (row) {
      return c.json({ success: true, song: toPublicSong(row as Record<string, unknown>) }, 201);
    }
    // 极端情况：插入成功但回查失败，按已知字段拼一个
    return c.json(
      {
        success: true,
        song: {
          id: newId,
          title,
          artist,
          genre: '其他',
          cover_key: coverKey,
          audio_key: audioKey,
          lyrics_key: lyricsKey,
          duration,
          uploader_id: user.id,
          created_at: new Date().toISOString(),
        },
      },
      201
    );
  }
);

// ---------- 4) 客户端直传：prepare（预签名 PUT + 顺带转存封面/歌词） ----------
app.post(
  '/prepare',
  authRequired,
  requireAdmin,
  zValidator('json', previewSchema, (result, c) => {
    if (!result.success) return c.json({ error: '参数格式不正确' }, 400);
  }),
  async (c) => {
    const body = c.req.valid('json');
    const source = normalizeSource(body.source);
    if (!source) return c.json({ error: '目前仅支持网易云音源（source=netease）' }, 400);

    const detailResult = await loadDetail(body.sourceId);
    if (!detailResult.ok) {
      return detailResult.reason === 'unavailable'
        ? c.json({ error: UNAVAILABLE_DETAIL }, 502)
        : c.json({ error: '网易云没有找到该歌曲' }, 404);
    }
    const detail = detailResult.detail;
    const title = detail.title.trim();
    const artist = detail.artist.trim();
    if (!title) return c.json({ error: '无法获取歌曲标题，请稍后再试' }, 502);

    // 1) 解析音源直链（三态）
    const audio = await fetchAudioUrl(body.sourceId, source);
    if (audio.status === 'unavailable') {
      return c.json({ error: '该歌曲没有可用音源（可能是 VIP 或版权限制）' }, 422);
    }
    if (audio.status === 'error') {
      console.error('prepare 取音源失败:', audio.reason);
      return c.json({ error: '音源服务繁忙，请稍后重试' }, 502);
    }

    const storage = s3(c.env);
    const uuid = crypto.randomUUID();
    const ext = audioExtensionFromUrl(audio.url);
    const audioKey = `songs/${uuid}.${ext}`;
    const uploadContentType = audioContentType(ext);
    // 15 分钟有效的预签名 PUT：客户端直传 OSS，不经 Worker 中转（解决保存慢）
    const uploadUrl = await storage.getSignedPutUrl(audioKey, 900);

    // 2) 顺带转存封面（失败不阻塞）
    let coverKey: string | null = null;
    if (detail.coverUrl) {
      const cover = await neteaseCover(detail.coverUrl);
      if (cover) {
        const key = `covers/${uuid}.${coverExtension(cover.mime)}`;
        try {
          await storage.put(key, cover.bytes, cover.mime);
          coverKey = key;
        } catch (err) {
          console.error('prepare 封面上传失败（忽略）:', err);
        }
      }
    }

    // 3) 顺带转存歌词（失败不阻塞）
    let lyricsKey: string | null = null;
    try {
      const lyric = await neteaseLyric(body.sourceId, 8000);
      // 与 /save 一致：优先逐字版，拿不到才回退逐行 lrc
      const wordLrc = lyric.yrc ? yrcToEnhancedLrc(lyric.yrc) : null;
      const text = (wordLrc ?? lyric.lrc)?.trim();
      if (text) {
        const key = `lyrics/${uuid}.lrc`;
        await storage.put(key, new TextEncoder().encode(text), 'text/plain; charset=utf-8');
        lyricsKey = key;
      }
    } catch (err) {
      console.error('prepare 歌词获取/上传失败（忽略）:', err);
    }

    return c.json({
      success: true,
      source,
      sourceId: body.sourceId,
      title,
      artist,
      album: detail.album,
      durationMs: detail.durationMs,
      coverUrl: detail.coverUrl,
      audioUrl: audio.url,
      audioKey,
      uploadUrl,
      uploadContentType,
      br: audio.br,
      sizeBytes: audio.sizeBytes,
      coverKey,
      lyricsKey,
    });
  }
);

// ---------- 5) 客户端直传：commit（校验 key → 服务端重取元数据 → 写库） ----------
const commitSchema = z.object({
  source: z.string().optional(),
  sourceId: z.coerce.number().int().positive(),
  audioKey: z.string().min(1),
  coverKey: z.string().nullable().optional(),
  lyricsKey: z.string().nullable().optional(),
  sizeBytes: z.number().int().nonnegative().nullable().optional(),
});

app.post(
  '/commit',
  authRequired,
  requireAdmin,
  zValidator('json', commitSchema, (result, c) => {
    if (!result.success) return c.json({ error: '参数格式不正确' }, 400);
  }),
  async (c) => {
    const user = c.get('user');
    const body = c.req.valid('json');
    const source = normalizeSource(body.source);
    if (!source) return c.json({ error: '目前仅支持网易云音源（source=netease）' }, 400);

    // key 前缀校验：只允许写 songs/ / covers/ / lyrics/ 下，且禁止路径穿越
    const audioKey = body.audioKey.trim();
    if (!audioKey.startsWith('songs/') || audioKey.includes('..')) {
      return c.json({ error: '非法的音频 key' }, 400);
    }
    const coverKey = body.coverKey ? body.coverKey.trim() : null;
    if (coverKey && (!coverKey.startsWith('covers/') || coverKey.includes('..'))) {
      return c.json({ error: '非法的封面 key' }, 400);
    }
    const lyricsKey = body.lyricsKey ? body.lyricsKey.trim() : null;
    if (lyricsKey && (!lyricsKey.startsWith('lyrics/') || lyricsKey.includes('..'))) {
      return c.json({ error: '非法的歌词 key' }, 400);
    }

    // 元数据一律服务端按 sourceId 重取，不信任客户端
    const detailResult = await loadDetail(body.sourceId);
    if (!detailResult.ok) {
      return detailResult.reason === 'unavailable'
        ? c.json({ error: UNAVAILABLE_DETAIL }, 502)
        : c.json({ error: '网易云没有找到该歌曲' }, 404);
    }
    const detail = detailResult.detail;
    const title = detail.title.trim();
    const artist = detail.artist.trim();
    if (!title) return c.json({ error: '无法获取歌曲标题，请稍后再试' }, 502);

    // 重复保护（同 title + artist）
    const dup = await c.env.DB.prepare('SELECT id FROM songs WHERE title = ? AND artist = ?')
      .bind(title, artist)
      .first<{ id: number }>();
    if (dup) return c.json({ error: '曲库中已有同名歌曲' }, 409);

    // 确认音频对象确实已上传（1 字节 Range 探测）
    const storage = s3(c.env);
    const uploaded = await storage.getHead(audioKey, 1);
    if (!uploaded || uploaded.bytes.length === 0) {
      return c.json({ error: '音频尚未上传完成，请重新上传' }, 400);
    }

    // 时长：优先网易云详情；拿不到就先用 0（不做不靠谱的码率推算，避免显示错误时长）
    const duration = Math.max(
      0,
      Math.min(
        detail.durationMs && detail.durationMs > 0 ? Math.round(detail.durationMs / 1000) : 0,
        24 * 3600
      )
    );

    // 客户端直传的分支拿不到原始字节数，直接问 OSS（HEAD）
    const audioSize =
      (await storage.getObjectSize(audioKey)) ??
      (await storage.getObjectSize(coverKey ?? '')) ??
      0;
    const coverSize = coverKey ? (await storage.getObjectSize(coverKey)) ?? 0 : 0;
    const lyricsSize = lyricsKey ? (await storage.getObjectSize(lyricsKey)) ?? 0 : 0;
    const totalBytes = audioSize + coverSize + lyricsSize;

    let insertResult;
    try {
      insertResult = await c.env.DB.prepare(
        'INSERT INTO songs (title, artist, genre, cover_key, audio_key, lyrics_key, duration, uploader_id, size_bytes) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)'
      )
        .bind(title, artist, '其他', coverKey, audioKey, lyricsKey, duration, user.id, totalBytes)
        .run();
    } catch (err) {
      console.error('commit 入库失败:', err);
      // 尽力清理本次上传对象
      for (const key of [audioKey, coverKey, lyricsKey]) {
        if (key) await storage.remove(key).catch(() => {});
      }
      return c.json({ error: '写入曲库失败，请稍后再试' }, 502);
    }

    const newId = Number(insertResult.meta.last_row_id);
    const row = await c.env.DB.prepare(
      `SELECT s.*, u.username AS uploader_name, u.title AS uploader_title
       FROM songs s JOIN users u ON s.uploader_id = u.id WHERE s.id = ?`
    )
      .bind(newId)
      .first();
    if (row) {
      return c.json({ success: true, song: toPublicSong(row as Record<string, unknown>) }, 201);
    }
    return c.json(
      {
        success: true,
        song: {
          id: newId,
          title,
          artist,
          genre: '其他',
          cover_key: coverKey,
          audio_key: audioKey,
          lyrics_key: lyricsKey,
          duration,
          uploader_id: user.id,
          created_at: new Date().toISOString(),
        },
      },
      201
    );
  }
);

export default app;
