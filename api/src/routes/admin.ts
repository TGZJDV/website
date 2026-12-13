// ============================================================
// 管理员路由：用户管理（列表 / 封禁 / 头衔 / 用户名 / 删除）
// 所有端点需登录且是管理员（authRequired + requireAdmin）
// ============================================================
import { Hono } from 'hono';
import { z } from 'zod';
import { zValidator } from '@hono/zod-validator';
import type { Env, AppVariables } from '../types';
import { authRequired, requireAdmin } from '../auth';
import { s3 } from '../storage';
import { parseAudioTags, sniffImageMime } from '../id3';
import { neteaseCover, neteaseSearch, neteaseSongDetail } from '../netease';
import { toPublicSong } from '../utils';

const app = new Hono<{ Bindings: Env; Variables: AppVariables }>();

/** 查询用户详情字段（供列表/更新返回复用） */
const USER_COLS = 'id, email, username, avatar_key, title, is_admin, banned, created_at';

// ---------- 用户列表 ----------
app.get('/users', authRequired, requireAdmin, async (c) => {
  const { results } = await c.env.DB.prepare(
    `SELECT u.id, u.email, u.username, u.avatar_key, u.title, u.is_admin, u.banned, u.created_at,
            (SELECT COUNT(*) FROM songs s WHERE s.uploader_id = u.id) AS songs_count
     FROM users u ORDER BY u.id ASC`
  ).all();
  return c.json({ users: results });
});

// ---------- 更新用户（封禁 / 头衔 / 用户名 / 管理员） ----------
const updateSchema = z.object({
  username: z.string().min(2, '用户名至少 2 个字符').max(30, '用户名最多 30 个字符').optional(),
  title: z.string().max(50, '头衔最多 50 个字符').nullable().optional(),
  is_admin: z.union([z.literal(0), z.literal(1)]).optional(),
  banned: z.union([z.literal(0), z.literal(1)]).optional(),
});

app.patch('/users/:id', authRequired, requireAdmin, zValidator('json', updateSchema), async (c) => {
  const admin = c.get('user');
  const id = Number(c.req.param('id'));
  const body = c.req.valid('json');

  const target = await c.env.DB.prepare('SELECT * FROM users WHERE id = ?').bind(id).first();
  if (!target) return c.json({ error: '用户不存在' }, 404);

  // 自我保护：不能封禁自己、不能取消自己的管理员身份
  if (id === admin.id) {
    if (body.banned === 1) return c.json({ error: '不能封禁自己' }, 400);
    if (body.is_admin === 0) return c.json({ error: '不能取消自己的管理员身份' }, 400);
  }

  // 用户名唯一性校验
  if (body.username && body.username !== String(target.username)) {
    const dup = await c.env.DB.prepare('SELECT id FROM users WHERE username = ? AND id != ?')
      .bind(body.username, id)
      .first();
    if (dup) return c.json({ error: '该用户名已被占用' }, 409);
  }

  const sets: string[] = [];
  const params: unknown[] = [];
  if (body.username !== undefined) {
    sets.push('username = ?');
    params.push(body.username);
  }
  if (body.title !== undefined) {
    sets.push('title = ?');
    params.push(body.title === null ? null : body.title);
  }
  if (body.is_admin !== undefined) {
    sets.push('is_admin = ?');
    params.push(body.is_admin);
  }
  if (body.banned !== undefined) {
    sets.push('banned = ?');
    params.push(body.banned);
    // 封禁时顺便递增令牌版本 → 该用户所有已登录设备立即失效
    if (body.banned === 1) sets.push('token_version = COALESCE(token_version,0) + 1');
  }
  if (sets.length === 0) return c.json({ error: '没有要更新的字段' }, 400);

  await c.env.DB.prepare(`UPDATE users SET ${sets.join(', ')} WHERE id = ?`)
    .bind(...params, id)
    .run();

  const updated = await c.env.DB.prepare(`SELECT ${USER_COLS} FROM users WHERE id = ?`).bind(id).first();
  return c.json({ success: true, user: updated });
});

// ---------- 回填 size_bytes（历史数据没有大小） ----------
// 每次处理 N 首，返回剩余数量；多调几次即可填完
app.post('/songs/backfill-sizes', authRequired, requireAdmin, async (c) => {
  const limit = Math.min(50, Number(c.req.query('limit') || 10));
  const rows = await c.env.DB.prepare(
    'SELECT id, audio_key, cover_key, lyrics_key FROM songs WHERE size_bytes = 0 LIMIT ?'
  )
    .bind(limit)
    .all<{ id: number; audio_key: string; cover_key: string | null; lyrics_key: string | null }>();

  const store = s3(c.env);
  let updated = 0;
  let failed = 0;
  for (const row of rows.results ?? []) {
    try {
      const audio = (await store.getObjectSize(row.audio_key)) ?? 0;
      const cover = row.cover_key ? (await store.getObjectSize(row.cover_key)) ?? 0 : 0;
      const lyrics = row.lyrics_key ? (await store.getObjectSize(row.lyrics_key)) ?? 0 : 0;
      const total = audio + cover + lyrics;
      if (total > 0) {
        await c.env.DB.prepare('UPDATE songs SET size_bytes = ? WHERE id = ?').bind(total, row.id).run();
        updated++;
      } else {
        failed++;
      }
    } catch (err) {
      failed++;
      console.error('backfill size 失败:', row.id, err);
    }
  }
  const rest = await c.env.DB.prepare('SELECT COUNT(*) AS c FROM songs WHERE size_bytes = 0')
    .first<{ c: number }>()
    .catch(() => null);
  return c.json({ success: true, updated, failed, remaining: Number(rest?.c ?? 0) });
})
// ---------- 删除用户（清理 OSS 对象 + 级联删除其歌曲/歌单/收藏/评论） ----------
app.delete('/users/:id', authRequired, requireAdmin, async (c) => {
  const admin = c.get('user');
  const id = Number(c.req.param('id'));
  if (id === admin.id) return c.json({ error: '不能删除自己的账号' }, 400);

  const target = await c.env.DB.prepare('SELECT * FROM users WHERE id = ?').bind(id).first();
  if (!target) return c.json({ error: '用户不存在' }, 404);

  // 清理该用户的所有 OSS 对象（歌曲音频/封面/歌词 + 头像）
  const { results: songs } = await c.env.DB.prepare(
    'SELECT audio_key, cover_key, lyrics_key FROM songs WHERE uploader_id = ?'
  )
    .bind(id)
    .all();
  const avatar = await c.env.DB.prepare('SELECT avatar_key FROM users WHERE id = ?')
    .bind(id)
    .first<{ avatar_key: string | null }>();

  const storage = s3(c.env);
  for (const song of songs) {
    const keys = [String(song.audio_key)];
    if (song.cover_key) keys.push(String(song.cover_key));
    if (song.lyrics_key) keys.push(String(song.lyrics_key));
    for (const key of keys) await storage.remove(key).catch(() => {});
  }
  if (avatar?.avatar_key) await storage.remove(String(avatar.avatar_key)).catch(() => {});

  // 级联删除：songs/playlists/favorites/comments 均 ON DELETE CASCADE
  await c.env.DB.prepare('DELETE FROM users WHERE id = ?').bind(id).run();
  return c.json({ success: true });
});

// ============================================================
// 歌曲标签（管理员）
//   GET   /api/admin/songs                 歌曲列表（分页 / 搜索）
//   POST  /api/admin/songs/:id/fetch-tags  服务端解析音频标签（只取前 512KB）
//   PATCH /api/admin/songs/:id/tags        应用选中字段（只更新出现的字段）
// ============================================================

/** 标签解析只取音频文件前 512KB（ID3v2 / FLAC 元数据都在文件头部） */
const TAG_HEAD_BYTES = 512 * 1024;

/** MIME -> 封面扩展名 */
function coverExtension(mime: string): string {
  if (mime === 'image/png') return 'png';
  if (mime === 'image/webp') return 'webp';
  if (mime === 'image/gif') return 'gif';
  return 'jpg';
}

/** 歌曲列表（管理端，供“歌曲标签”区块选择歌曲） */
app.get('/songs', authRequired, requireAdmin, async (c) => {
  const q = (c.req.query('q') || '').trim();
  const page = Math.max(1, Number(c.req.query('page') || 1) || 1);
  const limit = Math.min(100, Math.max(1, Number(c.req.query('limit') || 20) || 20));
  const offset = (page - 1) * limit;

  let where = '1=1';
  const params: unknown[] = [];
  if (q) {
    where += ' AND (s.title LIKE ? OR s.artist LIKE ?)';
    params.push(`%${q}%`, `%${q}%`);
  }

  const { results } = await c.env.DB.prepare(
    `SELECT s.id, s.title, s.artist, s.genre, s.cover_key, s.audio_key, s.duration, s.created_at,
            u.username AS uploader_name
     FROM songs s JOIN users u ON s.uploader_id = u.id
     WHERE ${where} ORDER BY s.id DESC LIMIT ? OFFSET ?`
  )
    .bind(...params, limit, offset)
    .all();

  const countRow = await c.env.DB.prepare(`SELECT COUNT(*) AS total FROM songs s WHERE ${where}`)
    .bind(...params)
    .first<{ total: number }>();

  return c.json({
    success: true,
    total: Number(countRow?.total || 0),
    songs: results.map((r) => ({
      id: Number(r.id),
      title: String(r.title),
      artist: String(r.artist),
      genre: String(r.genre),
      cover_key: r.cover_key ? String(r.cover_key) : null,
      audio_key: String(r.audio_key),
      duration: Number(r.duration),
      created_at: String(r.created_at),
      uploader_name: r.uploader_name ? String(r.uploader_name) : '',
    })),
  });
});

/** 读取服务端标签：Range 取音频前 512KB -> 解析 ID3v2/ID3v1/FLAC -> 封面转存 OSS */
app.post('/songs/:id/fetch-tags', authRequired, requireAdmin, async (c) => {
  const id = Number(c.req.param('id'));
  if (!Number.isFinite(id)) return c.json({ error: '参数错误' }, 400);

  const song = await c.env.DB.prepare(
    'SELECT id, title, artist, genre, cover_key, audio_key FROM songs WHERE id = ?'
  )
    .bind(id)
    .first();
  if (!song) return c.json({ error: '歌曲不存在' }, 404);

  const audioKey = String(song.audio_key);
  const storage = s3(c.env);

  const head = await storage.getHead(audioKey, TAG_HEAD_BYTES);
  if (!head || head.bytes.length === 0) return c.json({ error: '读取音频文件失败' }, 502);

  // 文件比 512KB 大（被截断）时，再取末尾 128 字节解析 ID3v1；否则直接在已取字节里找
  const tail = head.truncated
    ? await storage.getTail(audioKey, 128)
    : head.bytes.subarray(Math.max(0, head.bytes.length - 128));

  const tags = parseAudioTags(head.bytes, tail ?? undefined);

  const parsed: Record<string, unknown> = {};
  if (tags.title) parsed.title = tags.title;
  if (tags.artist) parsed.artist = tags.artist;
  if (tags.album) parsed.album = tags.album;
  if (tags.genre) parsed.genre = tags.genre;
  if (tags.year) parsed.year = tags.year;
  if (tags.track) parsed.track = tags.track;

  // 内嵌封面：转存到 OSS（covers/tag-<songId>-<时间戳>.<ext>）
  // coverKey 供 PATCH 应用；coverUrl 是短期预签名 GET URL，供前端/Android 在应用前预览
  if (tags.cover && tags.cover.length > 0) {
    const mime = tags.coverMime || sniffImageMime(tags.cover);
    const coverKey = `covers/tag-${id}-${Date.now()}.${coverExtension(mime)}`;
    try {
      await storage.put(coverKey, tags.cover, mime);
      parsed.coverKey = coverKey;
      parsed.coverMime = mime;
      parsed.coverUrl = await storage.getSignedUrl(coverKey, 3600);
    } catch (err) {
      // 封面上传/签名失败不影响标签解析结果
      console.error('标签封面转存失败:', err);
    }
  }

  return c.json({
    success: true,
    current: {
      title: String(song.title),
      artist: String(song.artist),
      genre: String(song.genre),
      cover_key: song.cover_key ? String(song.cover_key) : null,
    },
    parsed,
  });
});

/** 应用标签：只更新请求里出现的字段（title 非空校验，genre 允许任意字符串） */
const songTagsSchema = z.object({
  title: z.string().optional(),
  artist: z.string().optional(),
  genre: z.string().optional(),
  coverKey: z.string().nullable().optional(),
});

app.patch(
  '/songs/:id/tags',
  authRequired,
  requireAdmin,
  zValidator('json', songTagsSchema, (result, c) => {
    if (!result.success) return c.json({ error: '参数格式不正确' }, 400);
  }),
  async (c) => {
    const id = Number(c.req.param('id'));
    if (!Number.isFinite(id)) return c.json({ error: '参数错误' }, 400);
    const body = c.req.valid('json');

    const exists = await c.env.DB.prepare('SELECT id FROM songs WHERE id = ?').bind(id).first();
    if (!exists) return c.json({ error: '歌曲不存在' }, 404);

    const sets: string[] = [];
    const params: unknown[] = [];

    if (body.title !== undefined) {
      const title = body.title.trim();
      if (!title) return c.json({ error: '标题不能为空' }, 400);
      sets.push('title = ?');
      params.push(title);
    }
    if (body.artist !== undefined) {
      sets.push('artist = ?');
      params.push(body.artist.trim());
    }
    if (body.genre !== undefined) {
      sets.push('genre = ?');
      params.push(body.genre.trim());
    }
    if (body.coverKey !== undefined) {
      if (body.coverKey === null) {
        sets.push('cover_key = ?');
        params.push(null);
      } else {
        const coverKey = body.coverKey.trim();
        if (!coverKey) return c.json({ error: '封面 key 不能为空' }, 400);
        sets.push('cover_key = ?');
        params.push(coverKey);
      }
    }
    if (sets.length === 0) return c.json({ error: '没有要更新的字段' }, 400);

    await c.env.DB.prepare(`UPDATE songs SET ${sets.join(', ')} WHERE id = ?`)
      .bind(...params, id)
      .run();

    const updated = await c.env.DB.prepare(
      `SELECT s.*, u.username AS uploader_name, u.title AS uploader_title
       FROM songs s JOIN users u ON s.uploader_id = u.id WHERE s.id = ?`
    )
      .bind(id)
      .first();
    if (!updated) return c.json({ error: '歌曲不存在' }, 404);
    return c.json({ success: true, song: toPublicSong(updated as Record<string, unknown>) });
  }
);

// ============================================================
// 联网获取标签（管理员，来源：网易云）
//   POST /api/admin/songs/:id/fetch-online-tags  搜索候选（5 条，含封面）
//   POST /api/admin/songs/:id/apply-online-tags  按勾选应用（标题 / 歌手 / 封面）
// ============================================================

/** 网易云不可达时给用户的可读文案（502） */
const NETEASE_UNAVAILABLE = '网易云接口不可用，请稍后再试';

/** 搜网易云候选：keyword 缺省用「歌名 + 歌手」；封面取不到只置 null，不影响整体 */
app.post('/songs/:id/fetch-online-tags', authRequired, requireAdmin, async (c) => {
  const id = Number(c.req.param('id'));
  if (!Number.isFinite(id)) return c.json({ error: '参数错误' }, 400);

  const song = await c.env.DB.prepare('SELECT id, title, artist FROM songs WHERE id = ?')
    .bind(id)
    .first();
  if (!song) return c.json({ error: '歌曲不存在' }, 404);

  // body 允许为空：source/keyword 都是可选的
  const body = (await c.req.json().catch(() => ({}))) as Record<string, unknown>;
  const source =
    typeof body.source === 'string' && body.source.trim() ? body.source.trim() : 'netease';
  if (source !== 'netease') return c.json({ error: '不支持的标签来源' }, 400);

  const provided = typeof body.keyword === 'string' ? body.keyword.trim() : '';
  const query =
    provided ||
    [String(song.title ?? ''), String(song.artist ?? '')]
      .map((part) => part.trim())
      .filter(Boolean)
      .join(' ');
  if (!query) return c.json({ error: '请提供搜索关键词' }, 400);

  try {
    const candidates = await neteaseSearch(query, 5);
    return c.json({ success: true, source: 'netease', query, candidates });
  } catch (err) {
    console.error('网易云搜索失败:', err);
    return c.json({ error: NETEASE_UNAVAILABLE }, 502);
  }
});

/** 应用网易云标签：取详情 → 按勾选更新 title/artist/cover_key */
const applyOnlineSchema = z.object({
  source: z.string().optional(),
  sourceId: z.coerce.number().int().positive(),
  apply: z
    .object({
      title: z.boolean().optional(),
      artist: z.boolean().optional(),
      cover: z.boolean().optional(),
    })
    .optional(),
});

app.post(
  '/songs/:id/apply-online-tags',
  authRequired,
  requireAdmin,
  zValidator('json', applyOnlineSchema, (result, c) => {
    if (!result.success) return c.json({ error: '参数格式不正确' }, 400);
  }),
  async (c) => {
    const id = Number(c.req.param('id'));
    if (!Number.isFinite(id)) return c.json({ error: '参数错误' }, 400);
    const body = c.req.valid('json');
    if (body.source && body.source !== 'netease') {
      return c.json({ error: '不支持的标签来源' }, 400);
    }

    const song = await c.env.DB.prepare(
      'SELECT id, title, artist, cover_key FROM songs WHERE id = ?'
    )
      .bind(id)
      .first();
    if (!song) return c.json({ error: '歌曲不存在' }, 404);

    const flags = body.apply ?? {};
    const wantTitle = flags.title === true;
    const wantArtist = flags.artist === true;
    const wantCover = flags.cover === true;
    if (!wantTitle && !wantArtist && !wantCover) {
      return c.json({ error: '没有要应用的字段' }, 400);
    }

    // 1) 取网易云详情（不可达 → 502）
    let details;
    try {
      details = await neteaseSongDetail([body.sourceId]);
    } catch (err) {
      console.error('网易云详情失败:', err);
      return c.json({ error: NETEASE_UNAVAILABLE }, 502);
    }
    const detail =
      details.find((item) => item.sourceId === body.sourceId) ?? details[0];
    if (!detail) return c.json({ error: '网易云没有找到该歌曲' }, 404);

    const sets: string[] = [];
    const params: unknown[] = [];
    const applied: { title?: string; artist?: string; coverKey?: string } = {};

    if (wantTitle) {
      const title = detail.title.trim();
      if (title) {
        sets.push('title = ?');
        params.push(title);
        applied.title = title;
      }
    }
    if (wantArtist) {
      const artist = detail.artist.trim();
      if (artist) {
        sets.push('artist = ?');
        params.push(artist);
        applied.artist = artist;
      }
    }

    // 2) 封面：先下载+转存成功，再一起写库（避免出现只改了一半的状态）
    if (wantCover && detail.coverUrl) {
      const cover = await neteaseCover(detail.coverUrl);
      if (!cover) return c.json({ error: '下载网易云封面失败，请稍后再试' }, 502);

      const coverKey = `covers/netease-${id}-${Date.now()}.${coverExtension(cover.mime)}`;
      try {
        await s3(c.env).put(coverKey, cover.bytes, cover.mime);
      } catch (err) {
        console.error('网易云封面转存失败:', err);
        return c.json({ error: '网易云封面转存失败，请稍后再试' }, 502);
      }
      sets.push('cover_key = ?');
      params.push(coverKey);
      applied.coverKey = coverKey;
    }

    if (sets.length === 0) return c.json({ error: '没有可应用的有效字段' }, 400);

    await c.env.DB.prepare(`UPDATE songs SET ${sets.join(', ')} WHERE id = ?`)
      .bind(...params, id)
      .run();

    const updated = await c.env.DB.prepare(
      `SELECT s.*, u.username AS uploader_name, u.title AS uploader_title
       FROM songs s JOIN users u ON s.uploader_id = u.id WHERE s.id = ?`
    )
      .bind(id)
      .first();
    if (!updated) return c.json({ error: '歌曲不存在' }, 404);

    return c.json({
      success: true,
      song: toPublicSong(updated as Record<string, unknown>),
      applied,
    });
  }
);

// ============================================================
// 歌词保存（管理员）：把选中/编辑过的歌词文本上传 OSS 并写 lyrics_key
//   POST /api/admin/songs/:id/lyric   body { lrc }
// ============================================================

/** 歌词文本上限（与上传歌词一致：512KB） */
const MAX_LYRIC_BYTES = 512 * 1024;

const saveLyricSchema = z.object({
  lrc: z.string(),
});

app.post(
  '/songs/:id/lyric',
  authRequired,
  requireAdmin,
  zValidator('json', saveLyricSchema, (result, c) => {
    if (!result.success) return c.json({ error: '参数格式不正确' }, 400);
  }),
  async (c) => {
    const id = Number(c.req.param('id'));
    if (!Number.isFinite(id)) return c.json({ error: '参数错误' }, 400);

    const { lrc } = c.req.valid('json');
    const text = lrc.trim();
    if (!text) return c.json({ error: '歌词内容不能为空' }, 400);

    const bytes = new TextEncoder().encode(text);
    if (bytes.length > MAX_LYRIC_BYTES) return c.json({ error: '歌词不能超过 512KB' }, 400);

    const song = await c.env.DB.prepare('SELECT id FROM songs WHERE id = ?').bind(id).first();
    if (!song) return c.json({ error: '歌曲不存在' }, 404);

    // 新 key 带时间戳：旧歌词文件保留（不删，留作历史），但 lyrics_key 指向新文件
    const lyricsKey = `lyrics/${id}-${Date.now()}.lrc`;
    try {
      await s3(c.env).put(lyricsKey, bytes, 'text/plain; charset=utf-8');
    } catch (err) {
      console.error('歌词上传失败:', err);
      return c.json({ error: '歌词上传失败，请稍后再试' }, 502);
    }

    await c.env.DB.prepare('UPDATE songs SET lyrics_key = ? WHERE id = ?')
      .bind(lyricsKey, id)
      .run();

    const updated = await c.env.DB.prepare(
      `SELECT s.*, u.username AS uploader_name, u.title AS uploader_title
       FROM songs s JOIN users u ON s.uploader_id = u.id WHERE s.id = ?`
    )
      .bind(id)
      .first();
    if (!updated) return c.json({ error: '歌曲不存在' }, 404);

    return c.json({ success: true, song: toPublicSong(updated as Record<string, unknown>) });
  }
);

export default app;
