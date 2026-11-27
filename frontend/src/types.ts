// 与后端 API 对应的类型定义

export interface User {
  id: number;
  email: string;
  username: string;
  avatar_key?: string | null;
  title?: string | null;
  is_admin?: number;
  banned?: number;
  created_at?: string;
}

/** 管理员面板中的用户信息 */
export interface AdminUser {
  id: number;
  email: string;
  username: string;
  avatar_key: string | null;
  title: string | null;
  is_admin: number;
  banned: number;
  songs_count: number;
  created_at: string;
}

/** 管理端歌曲列表项（歌曲标签区块用） */
export interface AdminSong {
  id: number;
  title: string;
  artist: string;
  genre: string;
  cover_key: string | null;
  audio_key: string;
  duration: number;
  created_at: string;
  uploader_name: string;
}

/** 服务端解析出的音频标签（只包含解析到的字段） */
export interface ParsedAudioTags {
  title?: string;
  artist?: string;
  album?: string;
  genre?: string;
  year?: string;
  track?: string;
  coverMime?: string;
  /** 转存到 OSS 的封面 key（PATCH 时回传） */
  coverKey?: string;
  /** 封面短期预签名预览地址（仅用于展示，不要回传） */
  coverUrl?: string;
}

/** POST /admin/songs/:id/fetch-tags 的响应 */
export interface FetchTagsResult {
  success: boolean;
  current: {
    title: string;
    artist: string;
    genre: string;
    cover_key: string | null;
  };
  parsed: ParsedAudioTags;
}

export interface Song {
  id: number;
  title: string;
  artist: string;
  genre: string;
  cover_key: string | null;
  audio_key: string;
  lyrics_key: string | null;
  duration: number;
  uploader_id: number;
  uploader_name?: string;
  uploader_title?: string | null;
  created_at: string;
}

export interface SongListResponse {
  songs: Song[];
  total: number;
  page: number;
  limit: number;
}

export interface Playlist {
  id: number;
  name: string;
  user_id: number;
  owner_name?: string;
  song_count?: number;
  created_at: string;
}

export interface Comment {
  id: number;
  song_id: number;
  user_id: number;
  username: string;
  title?: string | null;
  avatar_key?: string | null;
  content: string;
  created_at: string;
}

export interface GenreCount {
  genre: string;
  count: number;
}

/** 客户端发布信息（下载页用） */
export interface ClientRelease {
  id: string;
  name: string;
  subtitle: string;
  available: boolean;
  version: string | null;
  versionCode: number | null;
  size: number | null;
  sizeText: string | null;
  minOs: string | null;
  publishedAt: string | null;
  sha256: string | null;
  note: string | null;
  /** 安装包文件名（前端拼成 /downloads/<file>），available=false 时为 null */
  file: string | null;
  /** 多卷分发的其余文件（第 1 卷在 file） */
  extraFiles?: string[];
  /** 额外安装说明（多卷解压等） */
  installNote?: string | null;
}
