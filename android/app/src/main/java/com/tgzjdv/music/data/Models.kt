package com.tgzjdv.music.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// ============================================================
// 与后端 API 对应的数据模型（api.tgzjdv.cn）
// ============================================================

@Serializable
data class User(
    val id: Int,
    val email: String,
    val username: String,
    @SerialName("avatar_key") val avatarKey: String? = null,
    val title: String? = null,
    @SerialName("is_admin") val isAdmin: Int = 0,
    val banned: Int = 0,
    @SerialName("created_at") val createdAt: String? = null,
)

@Serializable
data class Song(
    val id: Int,
    val title: String,
    val artist: String = "",
    val genre: String = "其他",
    @SerialName("cover_key") val coverKey: String? = null,
    @SerialName("audio_key") val audioKey: String = "",
    @SerialName("lyrics_key") val lyricsKey: String? = null,
    val duration: Int = 0,
    @SerialName("uploader_id") val uploaderId: Int,
    @SerialName("uploader_name") val uploaderName: String? = null,
    @SerialName("uploader_title") val uploaderTitle: String? = null,
    @SerialName("created_at") val createdAt: String = "",
) {
    /** 展示用歌手名（无 artist 时回退到上传者） */
    val displayArtist: String get() = artist.ifBlank { uploaderName ?: "未知" }
}

@Serializable
data class SongListResponse(
    val songs: List<Song> = emptyList(),
    val total: Int = 0,
    val page: Int = 1,
    val limit: Int = 20,
)

@Serializable
data class SongDetailResponse(
    val song: Song,
    val favoriteCount: Int = 0,
    val favorited: Boolean = false,
)

@Serializable
data class FavoriteResponse(
    val success: Boolean = true,
    val favorite: Boolean = false,
    val favoriteCount: Int = 0,
)

@Serializable
data class Playlist(
    val id: Int,
    val name: String,
    @SerialName("user_id") val userId: Int = 0,
    @SerialName("owner_name") val ownerName: String? = null,
    @SerialName("song_count") val songCount: Int = 0,
    @SerialName("created_at") val createdAt: String = "",
)

@Serializable
data class PlaylistListResponse(val playlists: List<Playlist> = emptyList())

@Serializable
data class PlaylistDetailResponse(
    val playlist: Playlist,
    val songs: List<Song> = emptyList(),
)

@Serializable
data class Comment(
    val id: Int,
    @SerialName("song_id") val songId: Int,
    @SerialName("user_id") val userId: Int,
    val username: String,
    val title: String? = null,
    @SerialName("avatar_key") val avatarKey: String? = null,
    val content: String,
    @SerialName("created_at") val createdAt: String,
)

@Serializable
data class CommentListResponse(val comments: List<Comment> = emptyList())

@Serializable
data class CommentCreateResponse(val success: Boolean = true, val comment: Comment)

@Serializable
data class GenreCount(val genre: String, val count: Int)

@Serializable
data class GenreListResponse(val genres: List<GenreCount> = emptyList())

@Serializable
data class AuthResponse(val token: String, val user: User)

@Serializable
data class MeResponse(val user: User)

@Serializable
data class OkResponse(val success: Boolean = true, val message: String? = null)

@Serializable
data class CreateIdResponse(val success: Boolean = true, val id: Int)

@Serializable
data class PresignResponse(
    val success: Boolean = true,
    val id: String = "",
    @SerialName("audioKey") val audioKey: String = "",
    @SerialName("audioUrl") val audioUrl: String = "",
    @SerialName("coverKey") val coverKey: String? = null,
    @SerialName("coverUrl") val coverUrl: String? = null,
    @SerialName("lyricsKey") val lyricsKey: String? = null,
    @SerialName("lyricsUrl") val lyricsUrl: String? = null,
)

@Serializable
data class CompleteResponse(val success: Boolean = true, val id: Int = 0)

// ---------- 管理员 ----------

@Serializable
data class AdminUser(
    val id: Int,
    val email: String,
    val username: String,
    @SerialName("avatar_key") val avatarKey: String? = null,
    val title: String? = null,
    @SerialName("is_admin") val isAdmin: Int = 0,
    val banned: Int = 0,
    @SerialName("songs_count") val songsCount: Int = 0,
    @SerialName("created_at") val createdAt: String = "",
)

@Serializable
data class AdminUserListResponse(val users: List<AdminUser> = emptyList())

@Serializable
data class AdminUpdateUserRequest(
    val username: String? = null,
    val title: String? = null,
    @SerialName("is_admin") val isAdmin: Int? = null,
    val banned: Int? = null,
)

// ---------- 管理员：服务端标签工具 ----------
// 接口契约见 api/src/routes/admin.ts：
//   GET   /admin/songs?page=&limit=&q=
//   POST  /admin/songs/{id}/fetch-tags
//   PATCH /admin/songs/{id}/tags
// 所有字段都给默认值：后端只是「多返回/少返回」时不该让整个反序列化失败。

@Serializable
data class AdminSongItem(
    val id: Int = 0,
    val title: String = "",
    val artist: String = "",
    val genre: String = "",
    @SerialName("cover_key") val coverKey: String? = null,
    @SerialName("audio_key") val audioKey: String? = null,
    val duration: Int = 0,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("uploader_name") val uploaderName: String? = null,
)

@Serializable
data class AdminSongListResponse(
    val success: Boolean = true,
    val total: Int = 0,
    val songs: List<AdminSongItem> = emptyList(),
)

/** fetch-tags 返回的「服务端当前值」 */
@Serializable
data class AdminTagCurrent(
    val title: String = "",
    val artist: String = "",
    val genre: String = "",
    @SerialName("cover_key") val coverKey: String? = null,
)

/** fetch-tags 返回的「从音频文件解析出的值」；未解析到的字段整个 key 不出现，故全部可空 */
@Serializable
data class AdminTagParsed(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val genre: String? = null,
    val year: String? = null,
    val track: String? = null,
    val coverMime: String? = null,
    val coverKey: String? = null,
    /** 服务端现签的封面 GET URL（1 小时有效），仅用于应用前的预览；PATCH 只发 coverKey */
    val coverUrl: String? = null,
)

@Serializable
data class AdminFetchTagsResponse(
    val success: Boolean = true,
    val current: AdminTagCurrent = AdminTagCurrent(),
    val parsed: AdminTagParsed = AdminTagParsed(),
)

/**
 * PATCH /admin/songs/{id}/tags 请求体。
 * AppJson 里 explicitNulls=false：为 null 的字段不会被编码，正好对应「只更新出现的字段」。
 */
@Serializable
data class AdminUpdateTagsRequest(
    val title: String? = null,
    val artist: String? = null,
    val genre: String? = null,
    @SerialName("coverKey") val coverKey: String? = null,
)

@Serializable
data class AdminUpdateTagsResponse(
    val success: Boolean = true,
    /** 更新后的整行（字段集合与列表项一致，用宽容模型接） */
    val song: AdminSongItem = AdminSongItem(),
)

// ---------- 管理员：联网（网易云）标签 ----------
// POST /admin/songs/{id}/fetch-online-tags  body {source, keyword}
// POST /admin/songs/{id}/apply-online-tags  body {source, sourceId, apply:{title,artist,cover}}
// 外层 source/query/candidates 与候选内 sourceId/title/artist/album/durationMs/coverUrl 均为驼峰。

@Serializable
data class AdminFetchOnlineTagsRequest(
    @SerialName("source") val source: String = "netease",
    /** 空 = 让服务端用「标题 + 歌手」拼关键词；传了就按传入的搜 */
    val keyword: String? = null,
)

/** 网易云搜索候选：封面/时长等可能取不到，全部可空 */
@Serializable
data class AdminOnlineCandidate(
    val sourceId: Long = 0L,
    val title: String = "",
    val artist: String = "",
    val album: String? = null,
    val durationMs: Long? = null,
    val coverUrl: String? = null,
)

@Serializable
data class AdminOnlineTagsResponse(
    val success: Boolean = true,
    val source: String = "netease",
    /** 服务端实际使用的关键词（keyword 缺省时是自动拼的，回显给用户看） */
    val query: String = "",
    val candidates: List<AdminOnlineCandidate> = emptyList(),
)

/** apply 里三个勾选项：显式发 true/false，后端按字段出现与否决定是否更新 */
@Serializable
data class AdminOnlineApplyFlags(
    val title: Boolean? = null,
    val artist: Boolean? = null,
    val cover: Boolean? = null,
)

@Serializable
data class AdminApplyOnlineTagsRequest(
    @SerialName("source") val source: String = "netease",
    val sourceId: Long = 0L,
    val apply: AdminOnlineApplyFlags = AdminOnlineApplyFlags(),
)

// ---------- 歌词来源切换 ----------
// GET  /songs/{id}/lyric-candidates  （登录即可，人人可预览）
// POST /admin/songs/{id}/lyric       （管理员保存）
// current.lyricsKey 服务端是 camelCase，candidates[] 里也全是驼峰，故无需蛇形别名。

/** 服务端当前歌词（数据库 lyrics_key 指向的 OSS 文本；没有则为 null） */
@Serializable
data class LyricCurrent(
    val lyricsKey: String? = null,
    val lrc: String? = null,
)

/**
 * 一条歌词候选。
 *
 * @param source embedded（音频内嵌）/ netease / netease-translation / stored（当前使用）
 * @param type "word"（逐字 Enhanced LRC）/ "line"（逐行）；旧后端没有该字段时为 null，
 *             客户端按歌词文本里是否含 `<数字:数字` 自判
 * @param synced 歌词是否带 [mm:ss] 时间轴
 */
@Serializable
data class LyricCandidate(
    val id: String = "",
    val source: String = "stored",
    val title: String = "",
    val subtitle: String? = null,
    val lrc: String = "",
    val synced: Boolean = false,
    val type: String? = null,
)

@Serializable
data class LyricCandidatesResponse(
    val success: Boolean = true,
    val current: LyricCurrent = LyricCurrent(),
    val candidates: List<LyricCandidate> = emptyList(),
)

/** POST /admin/songs/{id}/lyric 请求体：客户端把选中的歌词原文原样回传 */
@Serializable
data class LyricSaveRequest(val lrc: String)

// ---------- 管理员：导入在线歌曲 ----------
// GET  /admin/import/search?q=&source=&page=
// POST /admin/import/preview  body {source, sourceId}
// POST /admin/import/save     body {source, sourceId, saveLyric}

@Serializable
data class ImportCandidate(
    val sourceId: Long = 0L,
    val title: String = "",
    val artist: String = "",
    val album: String? = null,
    val durationMs: Long? = null,
    val coverUrl: String? = null,
)

@Serializable
data class ImportSearchResponse(
    val success: Boolean = true,
    val source: String = "netease",
    val query: String = "",
    val candidates: List<ImportCandidate> = emptyList(),
)

@Serializable
data class ImportPreviewRequest(
    @SerialName("source") val source: String = "netease",
    val sourceId: Long = 0L,
)

/**
 * 预览结果：取音源直链 + 是否已在曲库（不落库）。
 *
 * @param audioUrl 非 null = 有可用音源；null 时结合 [audioStatus] 判断是「无版权」还是「服务故障」
 * @param audioStatus 音源三态：ok / unavailable / error；旧版后端无此字段 → null（按 audioUrl 兜底判断）
 * @param audioError audioStatus=error 时的可读原因（如「音源服务繁忙，请稍后重试」）
 * @param existingSongId 非 null = 曲库已有同名歌曲，也要禁用保存
 */
@Serializable
data class ImportPreviewResponse(
    val success: Boolean = true,
    val source: String = "netease",
    val sourceId: Long = 0L,
    val title: String = "",
    val artist: String = "",
    val album: String? = null,
    val durationMs: Long? = null,
    val coverUrl: String? = null,
    val audioUrl: String? = null,
    val br: Int? = null,
    val sizeBytes: Long? = null,
    val existingSongId: Int? = null,
    val audioStatus: String? = null,
    val audioError: String? = null,
)

@Serializable
data class ImportSaveRequest(
    @SerialName("source") val source: String = "netease",
    val sourceId: Long = 0L,
    val saveLyric: Boolean = true,
)

@Serializable
data class ImportSaveResponse(
    val success: Boolean = true,
    val song: AdminSongItem = AdminSongItem(),
)

// ---------- 管理员：导入直传（prepare → 客户端下载/直传 → commit） ----------
// POST /admin/import/prepare  body {source, sourceId}
// POST /admin/import/commit   body {source, sourceId, audioKey, coverKey?, lyricsKey?, sizeBytes?}

@Serializable
data class ImportPrepareRequest(
    @SerialName("source") val source: String = "netease",
    val sourceId: Long = 0L,
)

/**
 * 直传第 1 步：服务端解析音源直链 + 生成音频的 OSS 预签名 PUT（15 分钟有效），
 * 顺带把封面/歌词转存 OSS（失败不阻塞，对应 key 为 null）。
 */
@Serializable
data class ImportPrepareResponse(
    val success: Boolean = true,
    val source: String = "netease",
    val sourceId: Long = 0L,
    val title: String = "",
    val artist: String = "",
    val album: String? = null,
    val durationMs: Long? = null,
    val coverUrl: String? = null,
    /** 音源直链（客户端直接下载，不经过 Worker 中转） */
    val audioUrl: String = "",
    /** 音频在 OSS 里的 key，commit 时回传 */
    val audioKey: String = "",
    /** 音频的预签名 PUT 地址 */
    val uploadUrl: String = "",
    val uploadContentType: String = "audio/mpeg",
    val coverKey: String? = null,
    val lyricsKey: String? = null,
    /** 可选：服务端探到的音频大小（没有就 null，客户端下载时用 Content-Length） */
    val sizeBytes: Long? = null,
)

@Serializable
data class ImportCommitRequest(
    @SerialName("source") val source: String = "netease",
    val sourceId: Long = 0L,
    val audioKey: String,
    val coverKey: String? = null,
    val lyricsKey: String? = null,
    val sizeBytes: Long? = null,
)

// ---------- 请求体 ----------

@Serializable
data class LoginRequest(val email: String, val password: String)

@Serializable
data class RegisterRequest(
    val email: String,
    val username: String,
    val password: String,
    val code: String,
)

@Serializable
data class SendCodeRequest(val email: String, val purpose: String)

@Serializable
data class ResetPasswordRequest(
    val email: String,
    val code: String,
    @SerialName("newPassword") val newPassword: String,
)

@Serializable
data class PresignRequest(
    val title: String,
    val artist: String,
    val genre: String,
    val duration: Int,
    val audioName: String,
    val coverName: String? = null,
    val lyricsName: String? = null,
)

@Serializable
data class CompleteRequest(
    val title: String,
    val artist: String,
    val genre: String,
    val duration: Int,
    val audioKey: String,
    val coverKey: String? = null,
    val lyricsKey: String? = null,
)

@Serializable
data class CreatePlaylistRequest(val name: String)

@Serializable
data class AddSongRequest(@SerialName("songId") val songId: Int)

@Serializable
data class CreateCommentRequest(@SerialName("songId") val songId: Int, val content: String)

@Serializable
data class AvatarCompleteRequest(val key: String)

@Serializable
data class PresignNameRequest(val name: String)

/** 后端错误响应体 */
@Serializable
data class ErrorBody(val error: String? = null)
