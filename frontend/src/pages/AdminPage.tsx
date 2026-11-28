import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { adminApi, coverUrl } from '../api';
import { useAuthStore } from '../store/auth';
import type {
  AdminSong,
  AdminUser,
  FetchOnlineTagsResult,
  FetchTagsResult,
  ImportPreviewResult,
  ImportSearchCandidate,
  ImportSearchResult,
  OnlineTagCandidate,
  ParsedAudioTags,
} from '../types';

/** 网易云 CDN 缩略图（支持 ?param=WxH，节省流量） */
function onlineThumb(url: string): string {
  return url.includes('?') ? `${url}&param=100y100` : `${url}?param=100y100`;
}

/** 毫秒时长 -> mm:ss */
function formatDurationMs(ms: number | null): string {
  if (!ms || ms <= 0) return '--:--';
  const total = Math.round(ms / 1000);
  return `${Math.floor(total / 60)}:${String(total % 60).padStart(2, '0')}`;
}

/** 管理员面板：用户管理（列表 / 封禁 / 头衔 / 用户名 / 删除 / 管理员）+ 歌曲标签 */
export default function AdminPage() {
  const navigate = useNavigate();
  const me = useAuthStore((s) => s.user);
  const [users, setUsers] = useState<AdminUser[]>([]);
  const [loading, setLoading] = useState(true);
  const [msg, setMsg] = useState<string | null>(null);
  const [editUser, setEditUser] = useState<AdminUser | null>(null);

  const load = () => {
    setLoading(true);
    adminApi
      .listUsers()
      .then((res) => setUsers(res.users))
      .catch((e) => setMsg(e instanceof Error ? e.message : '加载失败'))
      .finally(() => setLoading(false));
  };

  useEffect(() => {
    if (!me) {
      navigate('/login');
      return;
    }
    if (me.is_admin !== 1) {
      navigate('/');
      return;
    }
    load();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [me]);

  const flash = (e: unknown) => setMsg(e instanceof Error ? e.message : '操作失败');

  const toggleBanned = async (u: AdminUser) => {
    try {
      await adminApi.updateUser(u.id, { banned: u.banned ? 0 : 1 });
      if (u.id === me?.id) return; // 理论上不会触发（后端拦截）
      load();
    } catch (e) {
      flash(e);
    }
  };

  const remove = async (u: AdminUser) => {
    if (!window.confirm(`确定删除用户「${u.username}」吗？\n将同时删除其上传的歌曲、歌单、收藏和评论，且不可恢复。`)) return;
    try {
      await adminApi.deleteUser(u.id);
      setMsg('用户已删除');
      load();
    } catch (e) {
      flash(e);
    }
  };

  return (
    <div className="mx-auto max-w-5xl px-4 py-6">
      <div className="mb-6 flex items-center justify-between">
        <div>
          <h1 className="text-2xl font-bold">管理员面板</h1>
          <p className="mt-1 text-sm text-muted">用户管理 · 歌曲标签</p>
        </div>
        <button className="btn-ghost" onClick={() => navigate('/me')}>
          返回
        </button>
      </div>

      {msg && (
        <div className="mb-4 rounded-lg border border-accent/30 bg-accent/10 px-4 py-2 text-sm text-accent" onClick={() => setMsg(null)}>
          {msg}
        </div>
      )}

      {loading ? (
        <p className="py-10 text-center text-muted">加载中…</p>
      ) : (
        <div className="space-y-2">
          {users.map((u) => {
            const isSelf = u.id === me?.id;
            return (
              <div key={u.id} className="card flex flex-wrap items-center gap-3 !p-3">
                {/* 头像 + 用户名/邮箱 */}
                <div className="flex min-w-0 flex-1 items-center gap-3">
                  <div className="flex h-10 w-10 shrink-0 items-center justify-center overflow-hidden rounded-full bg-primary text-base font-bold text-white">
                    {u.avatar_key ? (
                      <img
                        src={`${import.meta.env.VITE_API_URL || '/api'}/users/${u.id}/avatar`}
                        alt={u.username}
                        className="h-full w-full object-cover"
                        loading="lazy"
                      />
                    ) : (
                      u.username.charAt(0).toUpperCase()
                    )}
                  </div>
                  <div className="min-w-0">
                    <div className="flex flex-wrap items-center gap-1.5">
                      <span className="font-medium">{u.username}</span>
                      {u.is_admin === 1 && (
                        <span className="rounded-full bg-accent/15 px-1.5 py-0.5 text-[11px] text-accent">管理员</span>
                      )}
                      {u.banned === 1 && (
                        <span className="rounded-full bg-red-500/15 px-1.5 py-0.5 text-[11px] text-red-400">已封禁</span>
                      )}
                      {u.title && (
                        <span className="rounded-full bg-primary/15 px-1.5 py-0.5 text-[11px] text-primary">{u.title}</span>
                      )}
                    </div>
                    <div className="truncate text-xs text-muted">
                      {u.email} · {u.songs_count} 首上传
                    </div>
                  </div>
                </div>

                {/* 操作 */}
                <div className="flex shrink-0 flex-wrap items-center gap-2">
                  <button className="btn-ghost !px-3 !py-1.5 text-xs" onClick={() => setEditUser(u)}>
                    编辑
                  </button>
                  {!isSelf && (
                    <button
                      className={`btn-ghost !px-3 !py-1.5 text-xs ${u.banned === 1 ? '!text-primary' : '!text-red-400'}`}
                      onClick={() => toggleBanned(u)}
                    >
                      {u.banned === 1 ? '解封' : '封禁'}
                    </button>
                  )}
                  {!isSelf && (
                    <button
                      className="btn-ghost !px-3 !py-1.5 text-xs !text-red-400"
                      onClick={() => remove(u)}
                    >
                      删除
                    </button>
                  )}
                </div>
              </div>
            );
          })}
        </div>
      )}

      {editUser && <EditUserModal user={editUser} meId={me?.id} onClose={() => setEditUser(null)} onSaved={load} onFlash={flash} />}

      <SongTagsSection onFlash={flash} />

      <ImportSection onFlash={flash} />
    </div>
  );
}

/** 编辑用户弹窗：用户名 / 头衔 / 管理员 / 封禁 */
function EditUserModal({
  user,
  meId,
  onClose,
  onSaved,
  onFlash,
}: {
  user: AdminUser;
  meId?: number;
  onClose: () => void;
  onSaved: () => void;
  onFlash: (e: unknown) => void;
}) {
  const [username, setUsername] = useState(user.username);
  const [title, setTitle] = useState(user.title ?? '');
  const [isAdmin, setIsAdmin] = useState(user.is_admin === 1);
  const [banned, setBanned] = useState(user.banned === 1);
  const [saving, setSaving] = useState(false);
  const isSelf = user.id === meId;

  const save = async () => {
    setSaving(true);
    try {
      await adminApi.updateUser(user.id, {
        username: username.trim(),
        title: title.trim() ? title.trim() : null,
        is_admin: isAdmin ? 1 : 0,
        banned: banned ? 1 : 0,
      });
      onClose();
      onSaved();
    } catch (e) {
      onFlash(e);
    } finally {
      setSaving(false);
    }
  };

  return (
    <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/60 p-4" onClick={onClose}>
      <div className="w-full max-w-sm rounded-2xl bg-surface2 p-5 shadow-2xl" onClick={(e) => e.stopPropagation()}>
        <div className="mb-4 flex items-center justify-between">
          <h3 className="text-lg font-semibold">编辑用户</h3>
          <button onClick={onClose} className="text-muted hover:text-text">
            <svg width="20" height="20" viewBox="0 0 24 24" fill="currentColor">
              <path d="M18.3 5.7a1 1 0 0 1 0 1.4L13.4 12l4.9 4.9a1 1 0 1 1-1.4 1.4L12 13.4l-4.9 4.9a1 1 0 1 1-1.4-1.4l4.9-4.9-4.9-4.9a1 1 0 0 1 1.4-1.4l4.9 4.9 4.9-4.9a1 1 0 0 1 1.4 0z" />
            </svg>
          </button>
        </div>

        <div className="space-y-4">
          <div>
            <label className="mb-1 block text-sm font-medium">用户名</label>
            <input className="input-base" value={username} onChange={(e) => setUsername(e.target.value)} />
          </div>
          <div>
            <label className="mb-1 block text-sm font-medium">头衔（留空清除）</label>
            <input
              className="input-base"
              placeholder="如：站长、认证歌手…"
              value={title}
              onChange={(e) => setTitle(e.target.value)}
            />
          </div>

          <div className="space-y-2">
            <label className="flex items-center justify-between rounded-lg bg-surface3/50 px-3 py-2.5">
              <span className="text-sm">管理员</span>
              <input
                type="checkbox"
                checked={isAdmin}
                disabled={isSelf}
                onChange={(e) => setIsAdmin(e.target.checked)}
                className="h-4 w-4 accent-primary"
              />
            </label>
            <label className="flex items-center justify-between rounded-lg bg-surface3/50 px-3 py-2.5">
              <span className="text-sm">封禁（禁止登录）</span>
              <input
                type="checkbox"
                checked={banned}
                disabled={isSelf}
                onChange={(e) => setBanned(e.target.checked)}
                className="h-4 w-4 accent-red-500"
              />
            </label>
            {isSelf && <p className="text-xs text-muted">不能修改自己的管理员身份或封禁自己</p>}
          </div>
        </div>

        <button className="btn-primary mt-5 w-full" onClick={save} disabled={saving || !username.trim()}>
          {saving ? '保存中…' : '保存'}
        </button>
      </div>
    </div>
  );
}

/** 单个标签字段的「当前值 → 解析值」行 + 勾选框 */
function TagFieldRow({
  label,
  current,
  value,
  checked,
  onChange,
}: {
  label: string;
  current: string;
  value?: string;
  checked: boolean;
  onChange: (next: boolean) => void;
}) {
  const disabled = !value;
  return (
    <label
      className={`flex items-start gap-2.5 rounded-lg px-3 py-2 ${
        disabled ? 'bg-surface3/30 opacity-60' : 'bg-surface3/50'
      }`}
    >
      <input
        type="checkbox"
        className="mt-0.5 h-4 w-4 accent-primary"
        disabled={disabled}
        checked={!disabled && checked}
        onChange={(e) => onChange(e.target.checked)}
      />
      <div className="min-w-0 flex-1">
        <div className="text-xs text-muted">{label}</div>
        <div className="truncate text-sm">
          <span className="text-muted line-through">{current || '（空）'}</span>
          <span className="mx-1.5 text-muted">→</span>
          <span className={disabled ? 'text-muted' : 'font-medium text-primary'}>
            {value || '未解析到'}
          </span>
        </div>
      </div>
    </label>
  );
}

/**
 * 「歌曲标签」区块：
 * 搜索 / 分页列出歌曲 → 点「读取标签」由服务端解析音频 ID3/FLAC 标签
 * → 逐个字段勾选 → 「应用选中字段」PATCH 回数据库 → 刷新列表。
 */
function SongTagsSection({ onFlash }: { onFlash: (e: unknown) => void }) {
  const limit = 20;
  const [q, setQ] = useState('');
  const [page, setPage] = useState(1);
  const [total, setTotal] = useState(0);
  const [songs, setSongs] = useState<AdminSong[]>([]);
  const [loading, setLoading] = useState(false);

  const [active, setActive] = useState<AdminSong | null>(null);
  const [result, setResult] = useState<FetchTagsResult | null>(null);
  const [fetching, setFetching] = useState(false);
  const [applying, setApplying] = useState(false);
  const [checked, setChecked] = useState<Record<string, boolean>>({});
  const [coverNonce, setCoverNonce] = useState(0);
  const [tip, setTip] = useState<string | null>(null);

  // 来源切换：本地文件解析 / 联网（网易云）
  const [mode, setMode] = useState<'local' | 'online'>('local');
  const [onlineQuery, setOnlineQuery] = useState('');
  const [onlineLoading, setOnlineLoading] = useState(false);
  const [onlineResult, setOnlineResult] = useState<FetchOnlineTagsResult | null>(null);
  const [selectedSourceId, setSelectedSourceId] = useState<number | null>(null);
  const [applyFlags, setApplyFlags] = useState<{ title: boolean; artist: boolean; cover: boolean }>({
    title: true,
    artist: true,
    cover: false,
  });
  const [onlineApplying, setOnlineApplying] = useState(false);
  const [onlineTip, setOnlineTip] = useState<string | null>(null);

  const load = async (targetPage: number, keyword: string) => {
    setLoading(true);
    try {
      const res = await adminApi.listSongs({
        q: keyword.trim() || undefined,
        page: targetPage,
        limit,
      });
      setSongs(res.songs);
      setTotal(res.total);
      setPage(targetPage);
    } catch (e) {
      onFlash(e);
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    void load(1, '');
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  /** 读取某首歌的服务端标签 */
  const readTags = async (song: AdminSong) => {
    setActive(song);
    setMode('local');
    setResult(null);
    setTip(null);
    setChecked({});
    // 联网入口的默认搜索词：当前标题 + 歌手
    setOnlineQuery([song.title, song.artist].filter(Boolean).join(' ').trim());
    setOnlineResult(null);
    setSelectedSourceId(null);
    setOnlineTip(null);
    setFetching(true);
    try {
      const res = await adminApi.fetchSongTags(song.id);
      setResult(res);
      // 默认勾选：解析到且与当前值不同（封面则解析到就勾）
      const init: Record<string, boolean> = {};
      if (res.parsed.title && res.parsed.title !== res.current.title) init.title = true;
      if (res.parsed.artist && res.parsed.artist !== res.current.artist) init.artist = true;
      if (res.parsed.genre && res.parsed.genre !== res.current.genre) init.genre = true;
      if (res.parsed.coverKey) init.cover = true;
      setChecked(init);
    } catch (e) {
      onFlash(e);
    } finally {
      setFetching(false);
    }
  };

  /** 应用勾选的字段 */
  const applyTags = async () => {
    if (!active || !result) return;
    const data: { title?: string; artist?: string; genre?: string; coverKey?: string } = {};
    if (checked.title && result.parsed.title) data.title = result.parsed.title;
    if (checked.artist && result.parsed.artist) data.artist = result.parsed.artist;
    if (checked.genre && result.parsed.genre) data.genre = result.parsed.genre;
    if (checked.cover && result.parsed.coverKey) data.coverKey = result.parsed.coverKey;
    if (Object.keys(data).length === 0) {
      setTip('请先勾选要应用的字段');
      return;
    }

    setApplying(true);
    try {
      const res = await adminApi.updateSongTags(active.id, data);
      setResult((prev) =>
        prev
          ? {
              ...prev,
              current: {
                title: res.song.title,
                artist: res.song.artist,
                genre: res.song.genre,
                cover_key: res.song.cover_key,
              },
            }
          : prev
      );
      setActive((prev) =>
        prev
          ? {
              ...prev,
              title: res.song.title,
              artist: res.song.artist,
              genre: res.song.genre,
              cover_key: res.song.cover_key,
            }
          : prev
      );
      setChecked({});
      setCoverNonce((n) => n + 1);
      setTip('已应用选中字段');
      void load(page, q);
    } catch (e) {
      onFlash(e);
    } finally {
      setApplying(false);
    }
  };

  /** 选中网易云候选：默认勾选标题 / 歌手，有封面则勾封面 */
  const selectCandidate = (candidate: OnlineTagCandidate) => {
    setSelectedSourceId(candidate.sourceId);
    setApplyFlags({ title: true, artist: true, cover: !!candidate.coverUrl });
  };

  /** 联网：搜索网易云候选 */
  const searchOnline = async () => {
    if (!active) return;
    setOnlineLoading(true);
    setOnlineTip(null);
    setOnlineResult(null);
    setSelectedSourceId(null);
    try {
      const res = await adminApi.fetchOnlineTags(active.id, {
        keyword: onlineQuery.trim() || undefined,
      });
      setOnlineResult(res);
      const first = res.candidates[0];
      if (first) selectCandidate(first);
      else setOnlineTip('网易云没有搜到匹配歌曲，换个关键词试试');
    } catch (e) {
      onFlash(e);
    } finally {
      setOnlineLoading(false);
    }
  };

  /** 联网：应用选中候选（标题 / 歌手 / 封面） */
  const applyOnline = async () => {
    if (!active || !selectedCandidate) return;
    const apply = {
      title: applyFlags.title || undefined,
      artist: applyFlags.artist || undefined,
      cover: applyFlags.cover || undefined,
    };
    if (!apply.title && !apply.artist && !apply.cover) {
      setOnlineTip('请先勾选要应用的字段');
      return;
    }
    setOnlineApplying(true);
    setOnlineTip(null);
    try {
      const res = await adminApi.applyOnlineTags(active.id, {
        sourceId: selectedCandidate.sourceId,
        apply,
      });
      const nextCurrent = {
        title: res.song.title,
        artist: res.song.artist,
        genre: res.song.genre,
        cover_key: res.song.cover_key,
      };
      setResult((prev) => (prev ? { ...prev, current: nextCurrent } : prev));
      setActive((prev) =>
        prev
          ? {
              ...prev,
              title: res.song.title,
              artist: res.song.artist,
              genre: res.song.genre,
              cover_key: res.song.cover_key,
            }
          : prev
      );
      setCoverNonce((n) => n + 1);
      setOnlineTip('已应用网易云标签');
      void load(page, q);
    } catch (e) {
      onFlash(e);
    } finally {
      setOnlineApplying(false);
    }
  };

  const parsed: ParsedAudioTags | undefined = result?.parsed;
  const selectedCandidate =
    onlineResult?.candidates.find((c) => c.sourceId === selectedSourceId) ?? null;
  const current = result?.current;
  const pageCount = Math.max(1, Math.ceil(total / limit));
  const hasTags = !!(
    parsed &&
    (parsed.title || parsed.artist || parsed.album || parsed.genre || parsed.year || parsed.track)
  );

  const extraInfo: string[] = [];
  if (parsed?.album) extraInfo.push(`专辑 ${parsed.album}`);
  if (parsed?.year) extraInfo.push(`年份 ${parsed.year}`);
  if (parsed?.track) extraInfo.push(`音轨 ${parsed.track}`);

  const currentCover = active ? coverUrl(active) : null;
  const currentThumb = currentCover ? `${currentCover}?v=${coverNonce}` : null;

  return (
    <section className="mt-10 border-t border-white/10 pt-8">
      <div className="mb-4 flex flex-wrap items-end justify-between gap-3">
        <div>
          <h2 className="text-xl font-bold">🏷 歌曲标签</h2>
          <p className="mt-1 text-sm text-muted">
            服务端解析音频内嵌 ID3 / FLAC 标签，或联网从网易云匹配；勾选后写入歌曲信息
          </p>
        </div>
        <form
          className="flex items-center gap-2"
          onSubmit={(e) => {
            e.preventDefault();
            void load(1, q);
          }}
        >
          <input
            className="input-base !w-56"
            placeholder="搜索标题 / 歌手"
            value={q}
            onChange={(e) => setQ(e.target.value)}
          />
          <button className="btn-ghost !px-3 !py-1.5 text-xs" type="submit">
            搜索
          </button>
        </form>
      </div>

      <div className="grid gap-4 lg:grid-cols-2">
        {/* 左：歌曲列表 + 分页 */}
        <div className="space-y-2">
          <div className="flex items-center justify-between text-xs text-muted">
            <span>共 {total} 首</span>
            <div className="flex items-center gap-2">
              <button
                className="btn-ghost !px-2 !py-1 text-xs"
                disabled={page <= 1 || loading}
                onClick={() => void load(page - 1, q)}
              >
                上一页
              </button>
              <span>
                第 {page} / {pageCount} 页
              </span>
              <button
                className="btn-ghost !px-2 !py-1 text-xs"
                disabled={page >= pageCount || loading}
                onClick={() => void load(page + 1, q)}
              >
                下一页
              </button>
            </div>
          </div>

          {loading ? (
            <p className="py-6 text-center text-sm text-muted">加载中…</p>
          ) : songs.length === 0 ? (
            <p className="py-6 text-center text-sm text-muted">没有找到歌曲</p>
          ) : (
            <div className="max-h-[30rem] space-y-2 overflow-y-auto pr-1">
              {songs.map((s) => {
                const thumb = coverUrl(s);
                const isActive = active?.id === s.id;
                return (
                  <div
                    key={s.id}
                    className={`card flex items-center gap-3 !p-2.5 ${isActive ? 'ring-1 ring-primary' : ''}`}
                  >
                    {thumb ? (
                      <img
                        src={`${thumb}?v=${coverNonce}`}
                        alt=""
                        className="h-9 w-9 shrink-0 rounded object-cover"
                        loading="lazy"
                      />
                    ) : (
                      <div className="h-9 w-9 shrink-0 rounded bg-surface3" />
                    )}
                    <div className="min-w-0 flex-1">
                      <div className="truncate text-sm font-medium">{s.title}</div>
                      <div className="truncate text-xs text-muted">
                        {s.artist || '未知歌手'} · {s.genre} · {s.uploader_name}
                      </div>
                    </div>
                    <button
                      className="btn-ghost shrink-0 !px-2.5 !py-1 text-xs"
                      disabled={fetching}
                      onClick={() => void readTags(s)}
                    >
                      {isActive && fetching ? '读取中…' : '读取标签'}
                    </button>
                  </div>
                );
              })}
            </div>
          )}
        </div>

        {/* 右：本地解析 / 联网候选 + 勾选应用 */}
        <div className="card !p-4">
          {!active ? (
            <p className="py-12 text-center text-sm text-muted">
              ← 在左侧选择一首歌，点「读取标签」
            </p>
          ) : (
            <>
              <div className="mb-3 flex items-start justify-between gap-2">
                <div className="min-w-0">
                  <div className="truncate font-medium">{active.title}</div>
                  <div className="truncate text-xs text-muted">
                    #{active.id} · {active.audio_key}
                  </div>
                </div>
                <button
                  className="btn-ghost shrink-0 !px-2 !py-1 text-xs"
                  onClick={() => {
                    setActive(null);
                    setResult(null);
                    setTip(null);
                    setOnlineResult(null);
                    setOnlineTip(null);
                    setMode('local');
                  }}
                >
                  收起
                </button>
              </div>

              {/* 标签来源切换：本地文件解析 / 联网（网易云） */}
              <div className="mb-3 flex gap-1 rounded-lg bg-surface3/50 p-1 text-xs">
                <button
                  className={`flex-1 rounded-md px-2 py-1.5 transition ${
                    mode === 'local' ? 'bg-primary/20 font-medium text-primary' : 'text-muted hover:text-text'
                  }`}
                  onClick={() => setMode('local')}
                >
                  本地文件解析
                </button>
                <button
                  className={`flex-1 rounded-md px-2 py-1.5 transition ${
                    mode === 'online' ? 'bg-primary/20 font-medium text-primary' : 'text-muted hover:text-text'
                  }`}
                  onClick={() => setMode('online')}
                >
                  联网（网易云）
                </button>
              </div>

              {mode === 'local' ? (
                fetching ? (
                  <p className="py-12 text-center text-sm text-muted">正在读取音频并解析标签…</p>
                ) : !result ? (
                  <p className="py-12 text-center text-sm text-muted">读取失败，可重新点一次「读取标签」</p>
                ) : (
                  <>
              {tip && (
                <div className="mb-3 rounded-lg bg-primary/10 px-3 py-1.5 text-xs text-primary">{tip}</div>
              )}

              {!hasTags && (
                <p className="mb-3 rounded-lg bg-surface3/60 px-3 py-2 text-sm text-muted">
                  未解析到内嵌标签：文件可能没有标签，或标签不在前 512KB 内。仍可在下面勾选封面（若解析到）。
                </p>
              )}

              <div className="space-y-2">
                <TagFieldRow
                  label="标题"
                  current={current?.title || ''}
                  value={parsed?.title}
                  checked={!!checked.title}
                  onChange={(next) => setChecked({ ...checked, title: next })}
                />
                <TagFieldRow
                  label="歌手"
                  current={current?.artist || ''}
                  value={parsed?.artist}
                  checked={!!checked.artist}
                  onChange={(next) => setChecked({ ...checked, artist: next })}
                />
                <TagFieldRow
                  label="流派"
                  current={current?.genre || ''}
                  value={parsed?.genre}
                  checked={!!checked.genre}
                  onChange={(next) => setChecked({ ...checked, genre: next })}
                />

                {/* 封面：当前 vs 解析（解析封面用短期预签名 URL 预览） */}
                <label
                  className={`flex items-start gap-2.5 rounded-lg px-3 py-2 ${
                    parsed?.coverKey ? 'bg-surface3/50' : 'bg-surface3/30 opacity-60'
                  }`}
                >
                  <input
                    type="checkbox"
                    className="mt-0.5 h-4 w-4 accent-primary"
                    disabled={!parsed?.coverKey}
                    checked={!!checked.cover && !!parsed?.coverKey}
                    onChange={(e) => setChecked({ ...checked, cover: e.target.checked })}
                  />
                  <div className="min-w-0 flex-1">
                    <div className="text-xs text-muted">封面</div>
                    <div className="mt-1.5 flex items-center gap-3">
                      <div className="text-center">
                        {currentThumb ? (
                          <img
                            src={currentThumb}
                            alt="当前封面"
                            className="h-14 w-14 rounded object-cover"
                          />
                        ) : (
                          <div className="flex h-14 w-14 items-center justify-center rounded bg-surface3 text-[10px] text-muted">
                            无
                          </div>
                        )}
                        <div className="mt-1 text-[10px] text-muted">当前</div>
                      </div>
                      <span className="text-muted">→</span>
                      <div className="text-center">
                        {parsed?.coverUrl ? (
                          <img
                            src={parsed.coverUrl}
                            alt="解析封面"
                            className="h-14 w-14 rounded object-cover"
                          />
                        ) : (
                          <div className="flex h-14 w-14 items-center justify-center rounded bg-surface3 text-[10px] text-muted">
                            未解析到
                          </div>
                        )}
                        <div className="mt-1 text-[10px] text-muted">解析</div>
                      </div>
                      {parsed?.coverMime && (
                        <span className="text-[10px] text-muted">{parsed.coverMime}</span>
                      )}
                    </div>
                  </div>
                </label>
              </div>

              {extraInfo.length > 0 && (
                <div className="mt-2 rounded-lg bg-surface3/40 px-3 py-2 text-xs text-muted">
                  额外信息（接口只写标题 / 歌手 / 流派 / 封面）：{extraInfo.join(' · ')}
                </div>
              )}

              <div className="mt-4 flex items-center justify-end gap-2">
                <button
                  className="btn-ghost !px-3 !py-1.5 text-xs"
                  onClick={() => {
                    const next: Record<string, boolean> = {};
                    if (parsed?.title) next.title = true;
                    if (parsed?.artist) next.artist = true;
                    if (parsed?.genre) next.genre = true;
                    if (parsed?.coverKey) next.cover = true;
                    setChecked(next);
                  }}
                >
                  全选
                </button>
                <button
                  className="btn-primary !px-4 !py-1.5 text-xs"
                  disabled={applying}
                  onClick={() => void applyTags()}
                >
                  {applying ? '应用中…' : '应用选中字段'}
                </button>
              </div>
                  </>
                )
              ) : (
                <>
                  <form
                    className="mb-3 flex items-center gap-2"
                    onSubmit={(e) => {
                      e.preventDefault();
                      void searchOnline();
                    }}
                  >
                    <input
                      className="input-base !text-sm"
                      placeholder="网易云搜索：歌名 / 歌手"
                      value={onlineQuery}
                      onChange={(e) => setOnlineQuery(e.target.value)}
                    />
                    <button
                      className="btn-ghost shrink-0 !px-3 !py-1.5 text-xs"
                      type="submit"
                      disabled={onlineLoading || !onlineQuery.trim()}
                    >
                      {onlineLoading ? '搜索中…' : '搜索'}
                    </button>
                  </form>

                  {onlineTip && (
                    <div className="mb-2 rounded-lg bg-primary/10 px-3 py-1.5 text-xs text-primary">
                      {onlineTip}
                    </div>
                  )}

                  {onlineLoading ? (
                    <p className="py-10 text-center text-sm text-muted">正在向网易云查询…</p>
                  ) : !onlineResult ? (
                    <p className="py-10 text-center text-sm text-muted">
                      点「搜索」从网易云获取候选（默认用当前标题 + 歌手）
                    </p>
                  ) : onlineResult.candidates.length === 0 ? (
                    <p className="py-10 text-center text-sm text-muted">没有候选，换个关键词试试</p>
                  ) : (
                    <>
                      <div className="max-h-[20rem] space-y-2 overflow-y-auto pr-1">
                        {onlineResult.candidates.map((c) => {
                          const selected = c.sourceId === selectedSourceId;
                          return (
                            <label
                              key={c.sourceId}
                              className={`flex cursor-pointer items-center gap-2.5 rounded-lg px-2.5 py-2 ${
                                selected ? 'bg-primary/10 ring-1 ring-primary/40' : 'bg-surface3/40'
                              }`}
                            >
                              <input
                                type="radio"
                                name="netease-candidate"
                                className="h-4 w-4 shrink-0 accent-primary"
                                checked={selected}
                                onChange={() => selectCandidate(c)}
                              />
                              {c.coverUrl ? (
                                <img
                                  src={onlineThumb(c.coverUrl)}
                                  alt=""
                                  className="h-10 w-10 shrink-0 rounded object-cover"
                                  loading="lazy"
                                />
                              ) : (
                                <div className="h-10 w-10 shrink-0 rounded bg-surface3" />
                              )}
                              <div className="min-w-0 flex-1">
                                <div className="truncate text-sm">{c.title || '（无标题）'}</div>
                                <div className="truncate text-xs text-muted">
                                  {c.artist || '未知歌手'}
                                  {c.album ? ` · ${c.album}` : ''}
                                  {c.durationMs ? ` · ${formatDurationMs(c.durationMs)}` : ''}
                                </div>
                              </div>
                            </label>
                          );
                        })}
                      </div>

                      <div className="mt-3 space-y-2">
                        <label className="flex items-center justify-between rounded-lg bg-surface3/50 px-3 py-2">
                          <span className="text-sm">标题</span>
                          <input
                            type="checkbox"
                            className="h-4 w-4 accent-primary"
                            checked={applyFlags.title}
                            onChange={(e) => setApplyFlags({ ...applyFlags, title: e.target.checked })}
                          />
                        </label>
                        <label className="flex items-center justify-between rounded-lg bg-surface3/50 px-3 py-2">
                          <span className="text-sm">歌手</span>
                          <input
                            type="checkbox"
                            className="h-4 w-4 accent-primary"
                            checked={applyFlags.artist}
                            onChange={(e) => setApplyFlags({ ...applyFlags, artist: e.target.checked })}
                          />
                        </label>
                        <label
                          className={`flex items-center justify-between rounded-lg px-3 py-2 ${
                            selectedCandidate?.coverUrl
                              ? 'bg-surface3/50'
                              : 'bg-surface3/30 opacity-60'
                          }`}
                        >
                          <span className="text-sm">
                            封面{selectedCandidate?.coverUrl ? '' : '（该候选无封面）'}
                          </span>
                          <input
                            type="checkbox"
                            className="h-4 w-4 accent-primary"
                            disabled={!selectedCandidate?.coverUrl}
                            checked={applyFlags.cover && !!selectedCandidate?.coverUrl}
                            onChange={(e) => setApplyFlags({ ...applyFlags, cover: e.target.checked })}
                          />
                        </label>
                      </div>

                      <div className="mt-4 flex items-center justify-end gap-2">
                        <button
                          className="btn-primary !px-4 !py-1.5 text-xs"
                          disabled={onlineApplying || !selectedCandidate}
                          onClick={() => void applyOnline()}
                        >
                          {onlineApplying ? '应用中…' : '应用选中字段'}
                        </button>
                      </div>
                    </>
                  )}
                </>
              )}
            </>
          )}
        </div>
      </div>
    </section>
  );
}

/** 文件大小文案 */
function formatBytes(bytes: number | null): string {
  if (!bytes || bytes <= 0) return '大小未知';
  return bytes >= 1024 * 1024 ? `${(bytes / 1048576).toFixed(1)} MB` : `${Math.round(bytes / 1024)} KB`;
}

/**
 * 「联网导入歌曲」区块：搜音源（网易云）→ 预览（音源可用性 / 是否已在曲库）
 * → 下载音频 + 封面 + 歌词 → 写入曲库。
 */
function ImportSection({ onFlash }: { onFlash: (e: unknown) => void }) {
  const [q, setQ] = useState('');
  const [loading, setLoading] = useState(false);
  const [result, setResult] = useState<ImportSearchResult | null>(null);
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [preview, setPreview] = useState<ImportPreviewResult | null>(null);
  const [previewing, setPreviewing] = useState(false);
  const [saveLyric, setSaveLyric] = useState(true);
  const [saving, setSaving] = useState(false);
  const [msg, setMsg] = useState<string | null>(null);

  const search = async () => {
    const keyword = q.trim();
    if (!keyword) {
      setMsg('请输入搜索关键词');
      return;
    }
    setLoading(true);
    setMsg(null);
    setResult(null);
    setPreview(null);
    setSelectedId(null);
    try {
      const res = await adminApi.importSearch(keyword);
      setResult(res);
      if (res.candidates.length === 0) setMsg('没有搜到歌曲，换个关键词试试');
    } catch (e) {
      onFlash(e);
    } finally {
      setLoading(false);
    }
  };

  const doPreview = async (candidate: ImportSearchCandidate) => {
    setSelectedId(candidate.sourceId);
    setPreview(null);
    setPreviewing(true);
    setMsg(null);
    try {
      setPreview(await adminApi.importPreview(candidate.sourceId));
    } catch (e) {
      onFlash(e);
    } finally {
      setPreviewing(false);
    }
  };

  const doSave = async () => {
    if (!preview) return;
    setSaving(true);
    setMsg(null);
    try {
      const res = await adminApi.importSave(preview.sourceId, saveLyric);
      setMsg(
        `导入成功：#${res.song.id}《${res.song.title}》· 时长 ${formatDurationMs(res.song.duration * 1000)}`
      );
      setPreview(null);
      setSelectedId(null);
    } catch (e) {
      onFlash(e);
    } finally {
      setSaving(false);
    }
  };

  // 当前选中的候选（预览失败/繁忙时用于「重试」）
  const selectedCandidate = result?.candidates.find((c) => c.sourceId === selectedId) ?? null;
  const retryPreview = async () => {
    if (selectedCandidate) await doPreview(selectedCandidate);
  };

  return (
    <section className="mt-10 border-t border-white/10 pt-8">
      <div className="mb-4 flex flex-wrap items-end justify-between gap-3">
        <div>
          <h2 className="text-xl font-bold">⬇ 联网导入歌曲</h2>
          <p className="mt-1 text-sm text-muted">
            从网易云搜索并导入（下载音频 → 转存封面/歌词 → 写入曲库）
          </p>
        </div>
        <form
          className="flex items-center gap-2"
          onSubmit={(e) => {
            e.preventDefault();
            void search();
          }}
        >
          <input
            className="input-base !w-64"
            placeholder="歌曲名 / 歌手"
            value={q}
            onChange={(e) => setQ(e.target.value)}
          />
          <button className="btn-ghost !px-3 !py-1.5 text-xs" type="submit" disabled={loading}>
            {loading ? '搜索中…' : '搜索'}
          </button>
        </form>
      </div>

      {msg && (
        <div
          className="mb-3 rounded-lg bg-primary/10 px-3 py-1.5 text-xs text-primary"
          onClick={() => setMsg(null)}
        >
          {msg}
        </div>
      )}

      <div className="grid gap-4 lg:grid-cols-2">
        {/* 左：音源搜索结果 */}
        <div>
          {loading ? (
            <p className="py-6 text-center text-sm text-muted">正在搜索音源…</p>
          ) : !result ? (
            <p className="py-6 text-center text-sm text-muted">输入关键词搜索要导入的歌曲</p>
          ) : result.candidates.length === 0 ? (
            <p className="py-6 text-center text-sm text-muted">没有搜到歌曲</p>
          ) : (
            <div className="max-h-[26rem] space-y-2 overflow-y-auto pr-1">
              {result.candidates.map((c) => {
                const selected = c.sourceId === selectedId;
                return (
                  <div
                    key={c.sourceId}
                    className={`card flex items-center gap-3 !p-2.5 ${selected ? 'ring-1 ring-primary' : ''}`}
                  >
                    {c.coverUrl ? (
                      <img
                        src={onlineThumb(c.coverUrl)}
                        alt=""
                        className="h-10 w-10 shrink-0 rounded object-cover"
                        loading="lazy"
                      />
                    ) : (
                      <div className="h-10 w-10 shrink-0 rounded bg-surface3" />
                    )}
                    <div className="min-w-0 flex-1">
                      <div className="truncate text-sm font-medium">{c.title}</div>
                      <div className="truncate text-xs text-muted">
                        {c.artist || '未知歌手'}
                        {c.album ? ` · ${c.album}` : ''}
                        {c.durationMs ? ` · ${formatDurationMs(c.durationMs)}` : ''}
                      </div>
                    </div>
                    <button
                      className="btn-ghost shrink-0 !px-2.5 !py-1 text-xs"
                      disabled={previewing}
                      onClick={() => void doPreview(c)}
                    >
                      {selected && previewing ? '检查中…' : '预览'}
                    </button>
                  </div>
                );
              })}
            </div>
          )}
        </div>

        {/* 右：预览与导入 */}
        <div className="card !p-4">
          {selectedId === null ? (
            <p className="py-12 text-center text-sm text-muted">← 搜索后点「预览」检查音源</p>
          ) : previewing ? (
            <p className="py-12 text-center text-sm text-muted">正在检查音源（可能较慢）…</p>
          ) : !preview ? (
            <p className="py-12 text-center text-sm text-muted">预览失败，请重试</p>
          ) : (
            <>
              <div className="flex items-start gap-3">
                {preview.coverUrl ? (
                  <img
                    src={onlineThumb(preview.coverUrl)}
                    alt="封面"
                    className="h-20 w-20 shrink-0 rounded object-cover"
                  />
                ) : (
                  <div className="flex h-20 w-20 shrink-0 items-center justify-center rounded bg-surface3 text-[10px] text-muted">
                    无封面
                  </div>
                )}
                <div className="min-w-0">
                  <div className="truncate font-medium">{preview.title}</div>
                  <div className="truncate text-sm text-muted">{preview.artist || '未知歌手'}</div>
                  <div className="truncate text-xs text-muted">
                    {preview.album || '未知专辑'}
                    {preview.durationMs ? ` · ${formatDurationMs(preview.durationMs)}` : ''}
                  </div>
                </div>
              </div>

              <div className="mt-3 space-y-1.5 text-xs">
                {preview.audioStatus === 'ok' ? (
                  <p className="rounded-lg bg-primary/10 px-3 py-1.5 text-primary">
                    可导入 · {preview.br ? `${preview.br}kbps` : '码率未知'} ·{' '}
                    {formatBytes(preview.sizeBytes)}
                  </p>
                ) : preview.audioStatus === 'error' ? (
                  <div className="flex items-center justify-between gap-2 rounded-lg bg-amber-500/10 px-3 py-1.5 text-amber-400">
                    <span>{preview.audioError || '音源服务繁忙，请稍后重试'}</span>
                    <button
                      className="btn-ghost shrink-0 !px-2 !py-0.5 text-[11px]"
                      disabled={previewing}
                      onClick={() => void retryPreview()}
                    >
                      重试
                    </button>
                  </div>
                ) : (
                  <p className="rounded-lg bg-red-500/10 px-3 py-1.5 text-red-400">
                    无可用音源（可能是 VIP 或版权限制），无法导入
                  </p>
                )}
                {preview.existingSongId !== null && (
                  <p className="rounded-lg bg-surface3/60 px-3 py-1.5 text-muted">
                    曲库已有同名歌曲（#{preview.existingSongId}），保存会返回 409
                  </p>
                )}
              </div>

              <label className="mt-3 flex items-center justify-between rounded-lg bg-surface3/50 px-3 py-2">
                <span className="text-sm">同时保存歌词</span>
                <input
                  type="checkbox"
                  className="h-4 w-4 accent-primary"
                  checked={saveLyric}
                  onChange={(e) => setSaveLyric(e.target.checked)}
                />
              </label>

              <div className="mt-4 flex items-center justify-end">
                <button
                  className="btn-primary !px-4 !py-1.5 text-xs"
                  disabled={saving || preview.audioStatus !== 'ok' || preview.existingSongId !== null}
                  onClick={() => void doSave()}
                >
                  {saving ? '导入中…（下载音频）' : '导入到曲库'}
                </button>
              </div>
            </>
          )}
        </div>
      </div>
    </section>
  );
}
