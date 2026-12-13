// ============================================================
// 歌曲路由：列表/搜索/详情/流播放/歌词/上传/收藏/删除
// ============================================================
import { Hono } from 'hono';
import { z } from 'zod';
import { zValidator } from '@hono/zod-validator';
import type { Env, AppVariables } from '../types';
import { authRequired, verifyJwt } from '../auth';
import { toPublicSong, getExtension, makeKey } from '../utils';
import { s3 } from '../storage';
import { parseAudioTags } from '../id3';
import { neteaseLyric, neteaseSearch, yrcToEnhancedLrc } from '../netease';

const app = new Hono<{ Bindings: Env; Variables: AppVariables }>();

// ---------- 歌曲列表（分页 / 搜索 / 分类） ----------
app.get('/', async (c) => {
  const q = (c.req.query('q') || '').trim();
  const genre = (c.req.query('genre') || '').trim();
  const page = Math.max(1, Number(c.req.query('page') || 1));
  const limit = Math.min(50, Math.max(1, Number(c.req.query('limit') || 20)));
  const offset = (page - 1) * limit;

  let where = '1=1';
  const params: unknown[] = [];
  if (q) {
    where += ' AND (s.title LIKE ? OR s.artist LIKE ?)';
    params.push(`%${q}%`, `%${q}%`);
  }
  if (genre) {
    where += ' AND s.genre = ?';
    params.push(genre);
  }

  const { results } = await c.env.DB.prepare(
    `SELECT s.*, u.username AS uploader_name, u.title AS uploader_title
     FROM songs s JOIN users u ON s.uploader_id = u.id
     WHERE ${where} ORDER BY s.created_at DESC LIMIT ? OFFSET ?`
  )
    .bind(...params, limit, offset)
    .all();

  const countRow = await c.env.DB.prepare(
    `SELECT COUNT(*) AS total FROM songs s WHERE ${where}`
  )
    .bind(...params)
    .first<{ total: number }>();

  const songs = results.map((r) => toPublicSong(r as Record<string, unknown>));
  return c.json({ songs, total: Number(countRow?.total || 0), page, limit });
});

// ---------- 流派列表 ----------
app.get('/genres', async (c) => {
  const { results } = await c.env.DB.prepare(
    'SELECT genre, COUNT(*) AS count FROM songs GROUP BY genre ORDER BY count DESC'
  ).all();
  return c.json({ genres: results });
});

// ---------- 封面图（B2 私有桶，预签名 URL 307 重定向） ----------
app.get('/:id/cover', async (c) => {
  const id = Number(c.req.param('id'));
  const song = await c.env.DB.prepare('SELECT cover_key FROM songs WHERE id = ?').bind(id).first<{ cover_key: string | null }>();
  if (!song || !song.cover_key) return c.body(null, 204);

  return Response.redirect(await s3(c.env).getSignedUrl(song.cover_key), 307);
});

// ---------- 我的收藏列表（需登录） ----------
app.get('/favorites', authRequired, async (c) => {
  const user = c.get('user');
  const { results } = await c.env.DB.prepare(
    `SELECT s.*, u.username AS uploader_name, u.title AS uploader_title
     FROM favorites f
     JOIN songs s ON f.song_id = s.id
     JOIN users u ON s.uploader_id = u.id
     WHERE f.user_id = ? ORDER BY f.created_at DESC`
  )
    .bind(user.id)
    .all();
  const songs = results.map((r) => toPublicSong(r as Record<string, unknown>));
  return c.json({ songs });
});

// ---------- 歌曲详情 ----------
app.get('/:id', async (c) => {
  const id = Number(c.req.param('id'));
  if (!Number.isFinite(id)) return c.json({ error: '参数错误' }, 400);

  const row = await c.env.DB.prepare(
    `SELECT s.*, u.username AS uploader_name, u.title AS uploader_title
     FROM songs s JOIN users u ON s.uploader_id = u.id WHERE s.id = ?`
  )
    .bind(id)
    .first();
  if (!row) return c.json({ error: '歌曲不存在' }, 404);

  const favCount = await c.env.DB.prepare('SELECT COUNT(*) AS n FROM favorites WHERE song_id = ?').bind(id).first<{ n: number }>();

  // 当前用户（可选登录）是否已收藏
  let favorited = false;
  const authHeader = c.req.header('Authorization');
  if (authHeader?.startsWith('Bearer ')) {
    const payload = await verifyJwt(authHeader.slice(7), c.env.JWT_SECRET);
    if (payload && typeof payload.sub === 'number') {
      const fav = await c.env.DB.prepare('SELECT 1 FROM favorites WHERE user_id = ? AND song_id = ?')
        .bind(payload.sub, id)
        .first();
      favorited = !!fav;
    }
  }

  return c.json({
    song: toPublicSong(row as Record<string, unknown>),
    favoriteCount: Number(favCount?.n || 0),
    favorited,
  });
});

// ---------- 流式播放（B2 私有桶，预签名 URL 307 重定向，支持 Range 拖动进度） ----------
app.get('/:id/stream', async (c) => {
  const id = Number(c.req.param('id'));
  const song = await c.env.DB.prepare('SELECT audio_key FROM songs WHERE id = ?').bind(id).first<{ audio_key: string }>();
  if (!song) return c.json({ error: '歌曲不存在' }, 404);

  return Response.redirect(await s3(c.env).getSignedUrl(song.audio_key), 307);
});

// ---------- 歌词（返回纯文本，前端解析 LRC） ----------
app.get('/:id/lyrics', async (c) => {
  const id = Number(c.req.param('id'));
  const song = await c.env.DB.prepare('SELECT lyrics_key FROM songs WHERE id = ?').bind(id).first<{ lyrics_key: string | null }>();
  if (!song || !song.lyrics_key) return c.json({ error: '暂无歌词' }, 404);

  const text = await s3(c.env).getText(song.lyrics_key);
  if (text === null) return c.json({ error: '歌词文件不存在' }, 404);

  return new Response(text, { headers: { 'Content-Type': 'text/plain; charset=utf-8' } });
});

// ---------- 歌词候选（登录用户即可：内嵌 / 网易云 / 网易云翻译 / 当前使用） ----------

/** LRC 是否带 [mm:ss] 时间轴 */
function lrcHasTimeline(text: string): boolean {
  return /\[\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?\]/.test(text);
}

/** 文本里是否含逐字标签 `<mm:ss.xx>`（契约 1.2 的 type 判定：出现即 word） */
function hasWordLevelTags(text: string): boolean {
  return /<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>/.test(text);
}

/** 根据文本判定候选类型：含逐字标签 → word，否则 line */
function lyricTypeOf(text: string): 'word' | 'line' {
  return hasWordLevelTags(text) ? 'word' : 'line';
}

app.get('/:id/lyric-candidates', authRequired, async (c) => {
  const id = Number(c.req.param('id'));
  if (!Number.isFinite(id)) return c.json({ error: '参数错误' }, 400);

  const song = await c.env.DB.prepare(
    'SELECT id, title, artist, lyrics_key, audio_key FROM songs WHERE id = ?'
  )
    .bind(id)
    .first();
  if (!song) return c.json({ error: '歌曲不存在' }, 404);

  const storage = s3(c.env);
  const lyricsKey = song.lyrics_key ? String(song.lyrics_key) : null;

  type LyricCandidate = {
    id: string;
    source: 'embedded' | 'netease' | 'netease-translation' | 'stored';
    /** word=逐字（Enhanced LRC）/ line=逐行（契约 1.2） */
    type: 'word' | 'line';
    title: string;
    subtitle: string | null;
    lrc: string;
    synced: boolean;
  };
  const candidates: LyricCandidate[] = [];

  // 1) 当前使用的歌词（数据库 lyrics_key -> OSS 文本）
  let currentLrc: string | null = null;
  if (lyricsKey) {
    const text = await storage.getText(lyricsKey).catch(() => null);
    if (text && text.trim()) currentLrc = text;
  }

  // 2) 音频内嵌歌词（ID3 USLT / FLAC LYRICS，取前 512KB 尽力而为）
  try {
    const head = await storage.getHead(String(song.audio_key), 512 * 1024);
    if (head && head.bytes.length > 0) {
      const tags = parseAudioTags(head.bytes);
      const embedded = tags.lyrics?.trim();
      if (embedded) {
        candidates.push({
          id: 'embedded',
          source: 'embedded',
          type: lyricTypeOf(embedded),
          title: '内嵌歌词（音频文件）',
          subtitle: null,
          lrc: embedded,
          synced: lrcHasTimeline(embedded),
        });
      }
    }
  } catch (err) {
    console.error('读取内嵌歌词失败（忽略）:', err);
  }

  // 3) 网易云：标题 + 歌手 搜前 3 首，每首一条歌词候选；有翻译再加一条
  const keyword = [String(song.title ?? ''), String(song.artist ?? '')]
    .map((part) => part.trim())
    .filter(Boolean)
    .join(' ');
  if (keyword) {
    try {
      // 第三种参数 false：歌词场景不需要封面，省一次详情请求
      const songs = await neteaseSearch(keyword, 3, false);
      const lyrics = await Promise.all(
        songs.slice(0, 3).map(async (item) => {
          try {
            return { item, lyric: await neteaseLyric(item.sourceId, 6000) };
          } catch (err) {
            console.error(`网易云歌词获取失败（忽略） id=${item.sourceId}:`, err);
            return null;
          }
        })
      );

      for (const entry of lyrics) {
        if (!entry) continue;
        const { item, lyric } = entry;
        const plain = lyric.lrc?.trim() ?? '';
        // yrc → Enhanced LRC（逐字）；没有 yrc 就回退 plain lrc
        const enhanced = lyric.yrc ? yrcToEnhancedLrc(lyric.yrc) : null;
        if (!plain && !enhanced) continue;

        const label = `${item.title}${item.artist ? ` - ${item.artist}` : ''}`;
        const isWord = enhanced !== null;
        const candidateLrc = enhanced ?? plain;
        candidates.push({
          id: `netease-${item.sourceId}`,
          source: 'netease',
          type: isWord ? 'word' : 'line',
          title: label,
          subtitle: item.album,
          lrc: candidateLrc,
          synced: lrcHasTimeline(candidateLrc),
        });

        // 有翻译时额外一条：正文 = 原文 + 空行 + 翻译（客户端按「两块」配对：原文逐字 + 译文）
        // ⚠️ 原文优先用 **enhanced（逐字）**：这样译文候选也保留逐字时间轴，
        //    客户端合并后就是「逐字原文 + 非逐字译文」共存（以前这里优先 plain，导致翻译版本没有逐字）。
        const translation = lyric.tlyric?.trim();
        if (translation) {
          const base = candidateLrc || plain;
          candidates.push({
            id: `netease-translation-${item.sourceId}`,
            source: 'netease-translation',
            type: enhanced !== null ? 'word' : 'line',
            title: `${label}（翻译）`,
            subtitle: item.album,
            lrc: `${base}\n\n${translation}`,
            synced: lrcHasTimeline(base),
          });
        }
      }
    } catch (err) {
      // 网易云不可达只少几条候选，不影响接口本身
      console.error('网易云歌词候选获取失败（忽略）:', err);
    }
  }

  // 4) 当前使用也作为一条候选（放最前，方便对照）
  if (currentLrc) {
    candidates.unshift({
      id: 'stored',
      source: 'stored',
      type: lyricTypeOf(currentLrc),
      title: '当前使用的歌词',
      subtitle: lyricsKey,
      lrc: currentLrc,
      synced: lrcHasTimeline(currentLrc),
    });
  }

  return c.json({
    success: true,
    current: { lyricsKey, lrc: currentLrc },
    candidates,
  });
});

// ---------- 每用户上传配额 ----------
// 目的：注册即上传如果没有任何上限，被刷号后可以把 OSS 存满、把账单刷爆。
const MAX_USER_UPLOAD_BYTES = 2 * 1024 * 1024 * 1024; // 2GB / 用户
const MAX_USER_SONGS = 500;                           // 500 首 / 用户

async function checkUploadQuota(env: Env, userId: number): Promise<string | null> {
  const row = await env.DB.prepare(
    'SELECT COALESCE(upload_bytes,0) AS used, (SELECT COUNT(*) FROM songs WHERE uploader_id = ?) AS songs FROM users WHERE id = ?'
  )
    .bind(userId, userId)
    .first<{ used: number; songs: number }>();
  const used = Number(row?.used ?? 0);
  const songs = Number(row?.songs ?? 0);
  if (used >= MAX_USER_UPLOAD_BYTES) {
    return `存储空间已满（每人上限 ${Math.round(MAX_USER_UPLOAD_BYTES / 1024 / 1024 / 1024)}GB）`;
  }
  if (songs >= MAX_USER_SONGS) return `歌曲数量已达上限（${MAX_USER_SONGS} 首）`;
  return null;
}

async function addUploadBytes(env: Env, userId: number, bytes: number): Promise<void> {
  if (!Number.isFinite(bytes) || bytes <= 0) return;
  await env.DB.prepare('UPDATE users SET upload_bytes = COALESCE(upload_bytes,0) + ? WHERE id = ?')
    .bind(Math.floor(bytes), userId)
    .run();
}
// ---------- 预签名上传：前端直传 OSS（避免 Worker 中转，上传更快） ----------
app.post('/presign', authRequired, async (c) => {
  const user = c.get('user');
  const body = await c.req.json();
  const title = String(body.title || '').trim();
  if (!title) return c.json({ error: '请填写歌曲标题' }, 400);

  // 配额检查（超限直接拒绝，不再签发上传地址）
  const quotaError = await checkUploadQuota(c.env, Number(user.id));
  if (quotaError) return c.json({ error: quotaError }, 403);

  const id = crypto.randomUUID();
  const audioKey = makeKey('songs', id, getExtension(String(body.audioName || 'audio.mp3')));
  const storage = s3(c.env);
  const audioUrl = await storage.getSignedPutUrl(audioKey, 900);

  let coverKey: string | null = null;
  let coverUrl: string | null = null;
  if (body.coverName) {
    coverKey = makeKey('covers', id, getExtension(String(body.coverName)));
    coverUrl = await storage.getSignedPutUrl(coverKey, 900);
  }
  let lyricsKey: string | null = null;
  let lyricsUrl: string | null = null;
  if (body.lyricsName) {
    lyricsKey = makeKey('lyrics', id, 'lrc');
    lyricsUrl = await storage.getSignedPutUrl(lyricsKey, 900);
  }

  return c.json({
    success: true,
    id,
    audioKey,
    audioUrl,
    coverKey,
    coverUrl,
    lyricsKey,
    lyricsUrl,
  });
});

// 前端直传完成后，登记歌曲到数据库
app.post('/complete', authRequired, async (c) => {
  const user = c.get('user');
  const body = await c.req.json();
  const title = String(body.title || '').trim();
  const audioKey = String(body.audioKey || '');
  if (!title) return c.json({ error: '请填写歌曲标题' }, 400);
  if (!audioKey.startsWith('songs/')) return c.json({ error: '非法音频 key' }, 400);

  const coverKey = body.coverKey ? String(body.coverKey) : null;
  const lyricsKey = body.lyricsKey ? String(body.lyricsKey) : null;
  const artist = String(body.artist || '').trim();
  const genre = String(body.genre || '其他').trim();
  const duration = Math.max(0, Math.floor(Number(body.duration) || 0));

  // 只认 OSS 上真实存在的对象：防止「签了 URL 但没传/传了个空文件」也登记成歌曲，
  // 同时把真实字节数累加到用户配额。
  const storage = s3(c.env);
  const audioSize = await storage.getObjectSize(audioKey);
  if (audioSize == null) return c.json({ error: '音频文件尚未上传成功' }, 400);
  if (audioSize > MAX_AUDIO) return c.json({ error: '音频文件不能超过 100MB' }, 400);

  // 记录该曲目占用的总字节（音频 + 封面 + 歌词），用于存储统计与配额
  const coverSize = coverKey ? (await storage.getObjectSize(coverKey)) ?? 0 : 0
  const lyricsSize = lyricsKey ? (await storage.getObjectSize(lyricsKey)) ?? 0 : 0
  const totalBytes = audioSize + coverSize + lyricsSize

  const res = await c.env.DB.prepare(
    'INSERT INTO songs (title, artist, genre, cover_key, audio_key, lyrics_key, duration, uploader_id, size_bytes) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)'
  )
    .bind(title, artist, genre, coverKey, audioKey, lyricsKey, duration, user.id, totalBytes)
    .run();

  await addUploadBytes(c.env, Number(user.id), totalBytes);

  return c.json({ success: true, id: Number(res.meta.last_row_id) }, 201);
});

// ---------- 上传歌曲（multipart，需登录） ----------
const MAX_AUDIO = 100 * 1024 * 1024; // 100MB
const MAX_COVER = 10 * 1024 * 1024;  // 10MB
const MAX_LYRICS = 512 * 1024;       // 512KB

app.post('/', authRequired, async (c) => {
  const user = c.get('user');
  const quotaError = await checkUploadQuota(c.env, Number(user.id));
  if (quotaError) return c.json({ error: quotaError }, 403);
  const form = await c.req.formData();

  const title = String(form.get('title') || '').trim();
  const artist = String(form.get('artist') || '').trim();
  const genre = String(form.get('genre') || '其他').trim();
  const duration = Number(form.get('duration') || 0);
  const audio = form.get('audio');
  const cover = form.get('cover');
  const lyrics = form.get('lyrics');

  if (!title) return c.json({ error: '请填写歌曲标题' }, 400);
  if (!(audio instanceof File)) return c.json({ error: '请选择音频文件' }, 400);
  if (audio.size === 0) return c.json({ error: '音频文件为空' }, 400);
  if (audio.size > MAX_AUDIO) return c.json({ error: '音频文件不能超过 100MB' }, 400);

  const id = crypto.randomUUID();
  const audioKey = makeKey('songs', id, getExtension(audio.name || 'mp3'));
  await s3(c.env).put(audioKey, await audio.arrayBuffer(), audio.type || 'audio/mpeg');

  let coverKey: string | null = null;
  if (cover instanceof File && cover.size > 0) {
    if (cover.size > MAX_COVER) return c.json({ error: '封面图片不能超过 10MB' }, 400);
    coverKey = makeKey('covers', id, getExtension(cover.name || 'jpg'));
    await s3(c.env).put(coverKey, await cover.arrayBuffer(), cover.type || 'image/jpeg');
  }

  let lyricsKey: string | null = null;
  if (lyrics instanceof File && lyrics.size > 0) {
    if (lyrics.size > MAX_LYRICS) return c.json({ error: '歌词文件不能超过 512KB' }, 400);
    lyricsKey = makeKey('lyrics', id, 'lrc');
    await s3(c.env).put(lyricsKey, await lyrics.arrayBuffer(), 'text/plain; charset=utf-8');
  }

  const uploadedTotal =
    audio.size + (cover instanceof File ? cover.size : 0) + (lyrics instanceof File ? lyrics.size : 0)

  const res = await c.env.DB.prepare(
    'INSERT INTO songs (title, artist, genre, cover_key, audio_key, lyrics_key, duration, uploader_id, size_bytes) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)'
  )
    .bind(title, artist, genre, coverKey, audioKey, lyricsKey, Math.max(0, Math.floor(duration)), user.id, uploadedTotal)
    .run();

  // 累加配额用量（音频 + 封面 + 歌词）
  const uploadedBytes =
    audio.size + (cover instanceof File ? cover.size : 0) + (lyrics instanceof File ? lyrics.size : 0);
  await addUploadBytes(c.env, Number(user.id), uploadedBytes);

  return c.json({ success: true, id: Number(res.meta.last_row_id) }, 201);
});

// ---------- 收藏歌曲 ----------
app.post('/:id/favorite', authRequired, async (c) => {
  const user = c.get('user');
  const id = Number(c.req.param('id'));
  const song = await c.env.DB.prepare('SELECT id FROM songs WHERE id = ?').bind(id).first();
  if (!song) return c.json({ error: '歌曲不存在' }, 404);

  await c.env.DB.prepare('INSERT OR IGNORE INTO favorites (user_id, song_id) VALUES (?, ?)').bind(user.id, id).run();
  const favCount = await c.env.DB.prepare('SELECT COUNT(*) AS n FROM favorites WHERE song_id = ?').bind(id).first<{ n: number }>();
  return c.json({ success: true, favorite: true, favoriteCount: Number(favCount?.n || 0) });
});

// ---------- 取消收藏 ----------
app.delete('/:id/favorite', authRequired, async (c) => {
  const user = c.get('user');
  const id = Number(c.req.param('id'));
  await c.env.DB.prepare('DELETE FROM favorites WHERE user_id = ? AND song_id = ?').bind(user.id, id).run();
  const favCount = await c.env.DB.prepare('SELECT COUNT(*) AS n FROM favorites WHERE song_id = ?').bind(id).first<{ n: number }>();
  return c.json({ success: true, favorite: false, favoriteCount: Number(favCount?.n || 0) });
});

// ---------- 删除歌曲（仅上传者） ----------
app.delete('/:id', authRequired, async (c) => {
  const user = c.get('user');
  const id = Number(c.req.param('id'));
  const song = await c.env.DB.prepare('SELECT * FROM songs WHERE id = ?').bind(id).first();
  if (!song) return c.json({ error: '歌曲不存在' }, 404);
  if (Number(song.uploader_id) !== user.id) return c.json({ error: '只能删除自己上传的歌曲' }, 403);

  // 清理 B2 对象
  const keys = [String(song.audio_key)];
  if (song.cover_key) keys.push(String(song.cover_key));
  if (song.lyrics_key) keys.push(String(song.lyrics_key));
  const storage = s3(c.env);
  for (const key of keys) {
    await storage.remove(key).catch(() => {});
  }

  await c.env.DB.prepare('DELETE FROM songs WHERE id = ?').bind(id).run();
  return c.json({ success: true });
});

export default app;
