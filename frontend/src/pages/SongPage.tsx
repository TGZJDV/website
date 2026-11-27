import { useEffect, useState } from 'react';
import { useParams, useNavigate } from 'react-router-dom';
import Cover from '../components/Cover';
import Avatar from '../components/Avatar';
import AddToPlaylistModal from '../components/AddToPlaylistModal';
import { adminApi, songsApi, commentsApi, streamUrl } from '../api';
import { useAuthStore } from '../store/auth';
import { usePlayerStore } from '../store/player';
import { formatDuration, formatRelative } from '../utils/format';
import type { LyricCandidate, Song, Comment } from '../types';

/** 歌词来源标签文案 */
function sourceLabel(source: LyricCandidate['source']): string {
  switch (source) {
    case 'stored':
      return '当前使用';
    case 'embedded':
      return '内嵌';
    case 'netease':
      return '网易云';
    case 'netease-translation':
      return '网易云·翻译';
    default:
      return source;
  }
}

/** 去掉 [时间轴]/[元数据] 标签后的纯文本行（最多 limit 行，保留单个空行作分隔） */
function toPlainLines(lrc: string, limit: number): string[] {
  const out: string[] = [];
  for (const raw of lrc.split(/\r?\n/)) {
    const text = raw.replace(/\[[^\]]*\]/g, '').trim();
    if (!text) {
      if (out.length > 0 && out[out.length - 1] !== '') out.push('');
      continue;
    }
    out.push(text);
    if (out.length >= limit) break;
  }
  return out;
}

/** 歌词非空行数 */
function lyricLineCount(lrc: string): number {
  return lrc.split(/\r?\n/).filter((line) => line.trim()).length;
}

/** 歌曲详情页：播放、收藏、评论 */
export default function SongPage() {
  const { id } = useParams();
  const songId = Number(id);
  const navigate = useNavigate();

  const { user } = useAuthStore();
  const player = usePlayerStore();

  const [song, setSong] = useState<Song | null>(null);
  const [favoriteCount, setFavoriteCount] = useState(0);
  const [favorited, setFavorited] = useState(false);
  const [comments, setComments] = useState<Comment[]>([]);
  const [newComment, setNewComment] = useState('');
  const [showAddModal, setShowAddModal] = useState(false);
  const [loading, setLoading] = useState(true);
  const [actionMsg, setActionMsg] = useState<string | null>(null);

  // 歌词：当前歌词 / 来源候选 / 预览态（预览只影响本页显示，不改服务器）
  const [lyrics, setLyrics] = useState<string | null>(null);
  const [showSources, setShowSources] = useState(false);
  const [candidates, setCandidates] = useState<LyricCandidate[] | null>(null);
  const [candidatesLoading, setCandidatesLoading] = useState(false);
  const [lyricMsg, setLyricMsg] = useState<string | null>(null);
  const [preview, setPreview] = useState<LyricCandidate | null>(null);
  const [savingLyric, setSavingLyric] = useState(false);

  // 是否正在播放这首歌
  const isCurrent = player.current?.id === songId;
  const isPlaying = isCurrent && player.playing;

  // 加载歌曲与评论、当前歌词
  useEffect(() => {
    if (!Number.isFinite(songId)) return;
    setLoading(true);
    setComments([]);
    setLyrics(null);
    setPreview(null);
    setShowSources(false);
    setCandidates(null);
    setLyricMsg(null);

    Promise.all([
      songsApi.get(songId).catch(() => null),
      commentsApi.list(songId).catch(() => null),
      songsApi.lyrics(songId).catch(() => null),
    ]).then(([songRes, commentRes, lyricText]) => {
      if (songRes) {
        setSong(songRes.song);
        setFavoriteCount(songRes.favoriteCount);
      }
      if (commentRes) setComments(commentRes.comments);
      setLyrics(lyricText);
      setLoading(false);
    });
  }, [songId]);

  const handlePlay = () => {
    if (!song) return;
    if (isCurrent) player.toggle();
    else player.playSong(song, [song]);
  };

  const toggleFavorite = async () => {
    if (!user) {
      navigate('/login');
      return;
    }
    try {
      const res = favorited
        ? await songsApi.unfavorite(songId)
        : await songsApi.favorite(songId);
      setFavorited(res.favorite);
      setFavoriteCount(res.favoriteCount);
    } catch {
      /* ignore */
    }
  };

  const submitComment = async () => {
    const content = newComment.trim();
    if (!content) return;
    if (!user) {
      navigate('/login');
      return;
    }
    try {
      const res = await commentsApi.create(songId, content);
      setComments((prev) => [...prev, res.comment]);
      setNewComment('');
    } catch (e) {
      setActionMsg(e instanceof Error ? e.message : '评论失败');
    }
  };

  const deleteComment = async (commentId: number) => {
    try {
      await commentsApi.remove(commentId);
      setComments((prev) => prev.filter((c) => c.id !== commentId));
    } catch (e) {
      setActionMsg(e instanceof Error ? e.message : '删除失败');
    }
  };

  const deleteSong = async () => {
    if (!song || !user || song.uploader_id !== user.id) return;
    if (!window.confirm(`确定删除《${song.title}》吗？此操作不可恢复。`)) return;
    try {
      await songsApi.remove(song.id);
      navigate('/me');
    } catch (e) {
      setActionMsg(e instanceof Error ? e.message : '删除失败');
    }
  };

  /** 展开/收起歌词来源候选（首次展开时拉取；登录用户即可预览） */
  const toggleSources = async () => {
    if (showSources) {
      setShowSources(false);
      return;
    }
    setShowSources(true);
    setLyricMsg(null);
    if (!user) {
      setLyricMsg('登录后才能预览不同来源的歌词');
      return;
    }
    if (candidates) return;
    setCandidatesLoading(true);
    try {
      const res = await songsApi.lyricCandidates(songId);
      setCandidates(res.candidates);
      if (res.candidates.length === 0) setLyricMsg('没有找到可用的歌词候选');
    } catch (e) {
      setLyricMsg(e instanceof Error ? e.message : '获取歌词候选失败');
    } finally {
      setCandidatesLoading(false);
    }
  };

  /** 保存预览中的歌词到服务器（仅管理员；上传 OSS + 写 lyrics_key） */
  const saveLyric = async () => {
    if (!preview) return;
    setSavingLyric(true);
    setLyricMsg(null);
    try {
      const res = await adminApi.saveLyric(songId, preview.lrc);
      setSong(res.song);
      setLyrics(preview.lrc);
      setPreview(null);
      setCandidates(null); // 下次展开来源时重新拉取（含新的 stored 候选）
      setShowSources(false);
      setLyricMsg('歌词已保存');
    } catch (e) {
      setLyricMsg(e instanceof Error ? e.message : '歌词保存失败');
    } finally {
      setSavingLyric(false);
    }
  };

  if (loading) {
    return <p className="py-20 text-center text-muted">加载中…</p>;
  }

  if (!song) {
    return (
      <div className="py-20 text-center">
        <p className="text-muted">歌曲不存在</p>
        <button className="btn-ghost mt-4" onClick={() => navigate('/')}>
          返回首页
        </button>
      </div>
    );
  }

  // 歌词区显示内容：预览候选优先，否则当前歌词；最多显示 40 行
  const displayText = preview ? preview.lrc : lyrics ?? '';
  const displayLines = displayText ? toPlainLines(displayText, 40) : [];

  return (    <div className="mx-auto max-w-5xl px-4 py-6">
      {actionMsg && (
        <div className="mb-4 rounded-lg border border-accent/30 bg-accent/10 px-4 py-2 text-sm text-accent">
          {actionMsg}
        </div>
      )}

      {/* 头部信息 */}
      <div className="flex flex-col gap-6 sm:flex-row">
        <div className="flex items-center gap-6 sm:flex-col sm:items-start">
          <Cover song={song} title={song.title} className="h-40 w-40 rounded-2xl sm:h-52 sm:w-52" />
          <div className="sm:hidden">
            <SongMeta song={song} favoriteCount={favoriteCount} />
          </div>
        </div>

        <div className="min-w-0 flex-1">
          <div className="hidden sm:block">
            <SongMeta song={song} favoriteCount={favoriteCount} />
          </div>

          <div className="mt-4 flex flex-wrap items-center gap-2">
            <button className="btn-primary" onClick={handlePlay}>
              {isPlaying ? '暂停' : '播放'}
            </button>
            <button className="btn-ghost" onClick={toggleFavorite}>
              {favorited ? '♥ 已收藏' : '♡ 收藏'}
            </button>
            <button className="btn-ghost" onClick={() => setShowAddModal(true)}>
              加入歌单
            </button>
            {user && song.uploader_id === user.id && (
              <button
                className="btn-ghost !border-red-400/40 !text-red-400 hover:!border-red-400"
                onClick={deleteSong}
              >
                删除
              </button>
            )}
          </div>

          <audio className="mt-4 w-full" controls src={streamUrl(song.id)} preload="none" />
        </div>
      </div>

      {/* 歌词：切换来源 / 预览 / 管理员保存 */}
      <div className="card mt-8">
        <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
          <h2 className="text-lg font-semibold">歌词</h2>
          <div className="flex flex-wrap items-center gap-2">
            {preview && user?.is_admin === 1 && (
              <button
                className="btn-primary !px-3 !py-1.5 text-xs"
                disabled={savingLyric}
                onClick={() => void saveLyric()}
              >
                {savingLyric ? '保存中…' : '保存到服务器'}
              </button>
            )}
            {preview && (
              <button
                className="btn-ghost !px-3 !py-1.5 text-xs"
                onClick={() => {
                  setPreview(null);
                  setLyricMsg(null);
                }}
              >
                返回当前歌词
              </button>
            )}
            <button className="btn-ghost !px-3 !py-1.5 text-xs" onClick={() => void toggleSources()}>
              {showSources ? '收起歌词来源' : '切换歌词来源'}
            </button>
          </div>
        </div>

        {preview && (
          <div className="mb-2 rounded-lg bg-primary/10 px-3 py-1.5 text-xs text-primary">
            预览中：{sourceLabel(preview.source)} · {preview.title}
            {user?.is_admin === 1 ? '（点「保存到服务器」后才会替换线上歌词）' : '（仅预览，不会修改服务器歌词）'}
          </div>
        )}
        {lyricMsg && (
          <div className="mb-2 rounded-lg bg-surface3/60 px-3 py-1.5 text-xs text-muted">{lyricMsg}</div>
        )}

        {showSources && (
          <div className="mb-3">
            {candidatesLoading ? (
              <p className="py-4 text-center text-sm text-muted">正在获取歌词候选…</p>
            ) : !candidates || candidates.length === 0 ? (
              <p className="py-4 text-center text-sm text-muted">没有可用的歌词候选</p>
            ) : (
              <div className="max-h-64 space-y-2 overflow-y-auto pr-1">
                {candidates.map((c) => (
                  <button
                    key={c.id}
                    className={`flex w-full items-center gap-2.5 rounded-lg px-3 py-2 text-left transition ${
                      preview?.id === c.id
                        ? 'bg-primary/10 ring-1 ring-primary/40'
                        : 'bg-surface3/40 hover:bg-surface3/70'
                    }`}
                    onClick={() => {
                      setPreview(c);
                      setLyricMsg(null);
                    }}
                  >
                    <span className="shrink-0 rounded-full bg-surface3 px-2 py-0.5 text-[11px] text-muted">
                      {sourceLabel(c.source)}
                    </span>
                    <span className="min-w-0 flex-1">
                      <span className="block truncate text-sm">{c.title}</span>
                      <span className="block truncate text-xs text-muted">
                        {c.subtitle ? `${c.subtitle} · ` : ''}
                        {c.synced ? '带时间轴' : '纯文本'} · {lyricLineCount(c.lrc)} 行
                      </span>
                    </span>
                  </button>
                ))}
              </div>
            )}
          </div>
        )}

        {displayLines.length === 0 ? (
          <p className="py-6 text-center text-sm text-muted">暂无歌词</p>
        ) : (
          <div className="max-h-80 overflow-y-auto rounded-lg bg-surface3/30 px-4 py-3">
            {displayLines.map((line, index) => (
              <p key={index} className="py-0.5 text-sm leading-relaxed">
                {line || '\u00A0'}
              </p>
            ))}
            {toPlainLines(displayText, 41).length > 40 && (
              <p className="py-1 text-center text-xs text-muted">（预览最多显示 40 行）</p>
            )}
          </div>
        )}
      </div>

      {/* 评论区 */}
      <div className="card mt-8">
          <h2 className="mb-3 text-lg font-semibold">
            评论 <span className="text-sm text-muted">({comments.length})</span>
          </h2>

          <div className="mb-4 flex gap-2">
            <input
              className="input-base flex-1"
              placeholder={user ? '说说你的看法…' : '登录后参与评论'}
              value={newComment}
              onChange={(e) => setNewComment(e.target.value)}
              onKeyDown={(e) => e.key === 'Enter' && submitComment()}
              readOnly={!user}
            />
            <button className="btn-primary shrink-0" onClick={submitComment} disabled={!newComment.trim()}>
              发布
            </button>
          </div>

          <div className="max-h-80 space-y-3 overflow-y-auto pr-1">
            {comments.length === 0 ? (
              <p className="py-8 text-center text-sm text-muted">还没有评论，来抢沙发～</p>
            ) : (
              comments.map((c) => (
                <div key={c.id} className="flex gap-3 border-b border-surface3 pb-3">
                  <Avatar
                    user={{ id: c.user_id, username: c.username, avatar_key: c.avatar_key }}
                    size="sm"
                  />
                  <div className="min-w-0 flex-1">
                    <div className="mb-1 flex items-center justify-between">
                      <span className="flex items-center gap-1.5 text-sm font-medium text-primary">
                        {c.username}
                        {c.title && (
                          <span className="rounded-full bg-surface3 px-1.5 py-0.5 text-[11px] font-normal text-muted">
                            {c.title}
                          </span>
                        )}
                      </span>
                      <span className="flex items-center gap-2 text-xs text-muted">
                        {formatRelative(c.created_at)}
                        {user && c.user_id === user.id && (
                          <button className="hover:text-red-400" onClick={() => deleteComment(c.id)}>
                            删除
                          </button>
                        )}
                      </span>
                    </div>
                    <p className="text-sm leading-relaxed">{c.content}</p>
                  </div>
                </div>
              ))
            )}
          </div>
        </div>

      {showAddModal && <AddToPlaylistModal song={song} onClose={() => setShowAddModal(false)} />}
    </div>
  );
}

function SongMeta({ song, favoriteCount }: { song: Song; favoriteCount: number }) {
  return (
    <div>
      <h1 className="text-2xl font-bold">{song.title}</h1>
      <p className="mt-1 text-muted">
        歌手：{song.artist || song.uploader_name || '未知'} · {song.genre} ·{' '}
        {formatDuration(song.duration)}
      </p>
      <p className="mt-1 text-xs text-muted">
        上传者：<span className="text-text">{song.uploader_name || '未知'}</span>
        {song.uploader_title && (
          <span className="ml-1 rounded-full bg-surface3 px-1.5 py-0.5 text-[11px] text-primary">
            {song.uploader_title}
          </span>
        )}
        {' · '}
        {formatRelative(song.created_at)} · ♥ {favoriteCount}
      </p>
    </div>
  );
}
