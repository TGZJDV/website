package com.tgzjdv.music.data

import com.tgzjdv.music.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.Serializable
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.logging.HttpLoggingInterceptor
import okio.BufferedSink
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** API 调用异常（message 可直接展示给用户；status == 0 表示网络层失败） */
class ApiException(message: String, val status: Int = 0) : Exception(message)

/** 网络层失败（断网/连接超时/DNS 失败）时给用户的可操作提示 */
const val NETWORK_ERROR_MESSAGE = "网络连接失败，请检查网络或切换 WiFi / 移动数据后重试"

/** 是否是网络层失败（连不上/超时），一般可以直接重试 */
val ApiException.isNetworkFailure: Boolean get() = status == 0

/** 是否是服务器繁忙（5xx），宜稍后重试 */
val ApiException.isServerBusy: Boolean get() = status in 500..599

@Serializable
data class AdminUpdateResponse(val success: Boolean = true, val user: AdminUser)

@Serializable
data class AvatarPresignResponse(
    val success: Boolean = true,
    val key: String = "",
    val url: String = "",
)

/**
 * 后端 API 客户端：统一注入 JWT、解析 JSON、抛出可读错误。
 * 对应 api.tgzjdv.cn（与网站前端同一套接口）。
 */
object ApiClient {
    val BASE: String = BuildConfig.API_BASE
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val LYRICS_RE = Regex("^/songs/\\d+/lyrics$")
    private val PLAYLIST_RE = Regex("^/playlists/\\d+$")

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor { chain ->
                val token = TokenStore.token
                val req = if (token.isNullOrBlank()) {
                    chain.request()
                } else {
                    chain.request().newBuilder().header("Authorization", "Bearer $token").build()
                }
                chain.proceed(req)
            }
            .addInterceptor(
                HttpLoggingInterceptor().apply {
                    level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC
                    else HttpLoggingInterceptor.Level.NONE
                }
            )
            .build()
    }

    /**
     * 外链下载 / 直传专用的 OkHttp。
     *
     * 故意**不注入** App 的 Authorization 头：音源直链是第三方地址，把用户 JWT 发过去是泄露；
     * OSS 预签名 PUT 也不需要 header 鉴权。超时按大文件放宽（读/写 60s，不设总时长）。
     */
    private val transferHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor(
                HttpLoggingInterceptor().apply {
                    level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC
                    else HttpLoggingInterceptor.Level.NONE
                }
            )
            .build()
    }

    // ---------- 底层请求 ----------

    private suspend fun exec(request: Request): String = withContext(Dispatchers.IO) {
        val response = try {
            http.newCall(request).execute()
        } catch (e: IOException) {
            // 统一的「可操作」网络提示：告诉用户下一步怎么做，而不是裸的「无法连接」
            throw ApiException(NETWORK_ERROR_MESSAGE, 0)
        }
        response.use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val msg = runCatching {
                    AppJson.instance.decodeFromString(ErrorBody.serializer(), text).error
                }.getOrNull()
                // 后端没给可读 error 时按状态码给兜底文案：5xx 说「服务器繁忙」，别让用户以为是自己操作错了
                val fallback = if (res.code >= 500) {
                    "服务器繁忙（HTTP ${res.code}），请稍后重试"
                } else {
                    "请求失败（HTTP ${res.code}）"
                }
                throw ApiException(msg ?: fallback, res.code)
            }
            text
        }
    }

    /**
     * 幂等请求自动重试一次（仅网络层失败时，间隔 500ms）。
     *
     * ⚠️ 只允许包 GET / 明确无副作用的查询（如 import preview）。
     * 写操作（POST/PATCH/PUT/DELETE 里会改数据的）**绝不能**走这里 —— 重试可能导致重复入库/重复收藏。
     */
    private suspend fun <T> retryIdempotent(block: suspend () -> T): T {
        return try {
            block()
        } catch (e: ApiException) {
            if (e.status != 0) throw e
            delay(500)
            block()
        }
    }

    private suspend fun getRaw(path: String): String {
        val ttl = ttlFor(path)
        if (ttl <= 0L) return retryIdempotent { exec(Request.Builder().url(BASE + path).get().build()) }
        val now = System.currentTimeMillis()
        DataCache.get(path)?.let { (text, at) -> if (now - at < ttl) return text }
        return try {
            val text = retryIdempotent { exec(Request.Builder().url(BASE + path).get().build()) }
            DataCache.put(path, text, now)
            text
        } catch (e: Exception) {
            // 网络异常时回退到过期缓存：断网也能看到上次的列表/歌词
            DataCache.get(path)?.first ?: throw e
        }
    }

    /** 初始化缓存（Application 启动时调用一次） */
    fun initCache(context: android.content.Context) = DataCache.init(context)

    /** 各路径的缓存有效期；0 表示不缓存 */
    private fun ttlFor(path: String): Long = when {
        LYRICS_RE.matches(path) -> 30 * 60_000L          // 歌词几乎不变
        path == "/songs/genres" -> 30 * 60_000L          // 分类很少变
        path.startsWith("/songs/favorites") -> 60_000L
        path.startsWith("/songs?") -> 5 * 60_000L        // 歌曲列表
        path.startsWith("/playlists/mine") -> 60_000L
        PLAYLIST_RE.matches(path) -> 5 * 60_000L
        path.startsWith("/comments/") -> 60_000L
        path.startsWith("/admin/") -> 60_000L
        // /songs/{id} 详情不缓存：其中的 favorited 必须实时，否则收藏状态会错
        else -> 0L
    }

    private suspend fun sendRaw(method: String, path: String, bodyJson: String? = null): String {
        val builder = Request.Builder().url(BASE + path)
        when (method) {
            "POST" -> builder.post((bodyJson ?: "").toRequestBody(JSON_MEDIA))
            "PATCH" -> builder.patch((bodyJson ?: "").toRequestBody(JSON_MEDIA))
            "PUT" -> builder.put((bodyJson ?: "").toRequestBody(JSON_MEDIA))
            "DELETE" -> if (bodyJson == null) builder.delete() else builder.delete(bodyJson.toRequestBody(JSON_MEDIA))
        }
        // 任何写操作成功后就清空缓存，避免列表显示过期数据
        return exec(builder.build()).also { DataCache.clear() }
    }

    private suspend fun <T> getDecoded(path: String, d: DeserializationStrategy<T>): T =
        AppJson.instance.decodeFromString(d, getRaw(path))

    private suspend fun <B, T> sendDecoded(
        method: String,
        path: String,
        body: B,
        s: SerializationStrategy<B>,
        d: DeserializationStrategy<T>,
    ): T {
        val payload = AppJson.instance.encodeToString(s, body)
        return AppJson.instance.decodeFromString(d, sendRaw(method, path, payload))
    }

    private suspend fun <T> decodeOnly(
        method: String,
        path: String,
        d: DeserializationStrategy<T>,
    ): T = AppJson.instance.decodeFromString(d, sendRaw(method, path, null))

    /** 直传文件到预签名 URL（OSS） */
    suspend fun uploadToPresigned(url: String, bytes: ByteArray, mimeType: String): Unit =
        withContext(Dispatchers.IO) {
            val res = try {
                http.newCall(
                    Request.Builder()
                        .url(url)
                        .put(bytes.toRequestBody(mimeType.toMediaType()))
                        .build()
                ).execute()
            } catch (e: IOException) {
                // 与普通请求同一套可操作文案：告诉用户怎么办，而不是裸的「上传失败」
                throw ApiException("文件上传失败：$NETWORK_ERROR_MESSAGE", 0)
            }
            res.use {
                if (!it.isSuccessful) {
                    val fallback = if (it.code >= 500) {
                        "存储服务繁忙（HTTP ${it.code}），请稍后重试"
                    } else {
                        "文件上传失败（HTTP ${it.code}）"
                    }
                    throw ApiException(fallback, it.code)
                }
            }
        }

    // ---------- 直传：流式下载音频 / 流式上传到 OSS（带进度，可取消） ----------

    /**
     * 流式下载到本地临时文件，边下边回调进度。
     *
     * @param total 为 null 表示服务端没给 Content-Length（界面显示「已下载 MB」）
     * 协程取消时会 `call.cancel()` 打断底层 socket，并抛 CancellationException，调用方记得删临时文件。
     */
    suspend fun downloadToFile(
        url: String,
        dest: File,
        onProgress: (downloaded: Long, total: Long?) -> Unit,
    ): Long = withContext(Dispatchers.IO) {
        val call = transferHttp.newCall(Request.Builder().url(url).get().build())
        val cancelHook = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) call.cancel()
        }
        try {
            call.execute().use { res ->
                if (!res.isSuccessful) {
                    val fallback = if (res.code >= 500) {
                        "音源服务器繁忙（HTTP ${res.code}），请稍后重试"
                    } else {
                        "音频下载失败（HTTP ${res.code}）"
                    }
                    throw ApiException(fallback, res.code)
                }
                val body = res.body ?: throw ApiException("音频下载失败：响应为空", 0)
                val total = body.contentLength().takeIf { it > 0L }
                var downloaded = 0L
                dest.parentFile?.mkdirs()
                dest.outputStream().use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var lastReported = 0L
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            downloaded += read
                            // 每 256KB 回报一次，别让 UI 每块都重组
                            if (downloaded - lastReported >= 256 * 1024 || downloaded == total) {
                                lastReported = downloaded
                                onProgress(downloaded, total)
                            }
                        }
                    }
                }
                onProgress(downloaded, total)
                downloaded
            }
        } catch (e: IOException) {
            // 取消时 call.cancel() 会让读抛 IO 异常：先确认协程是否已被取消，
            // 是取消就转成 CancellationException（调用方据此静默收尾），否则才是真正的网络失败。
            coroutineContext.ensureActive()
            throw ApiException("音频下载失败：$NETWORK_ERROR_MESSAGE", 0)
        } finally {
            cancelHook?.dispose()
        }
    }

    /**
     * 流式直传文件到预签名 PUT 地址（边传边回调进度）。
     * 预签名 PUT 幂等，调用方失败后可以安全重试一次。
     */
    suspend fun uploadFileToPresigned(
        url: String,
        file: File,
        contentType: String,
        onProgress: (sent: Long, total: Long) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val total = file.length().coerceAtLeast(0L)
        val body = ProgressFileBody(file, contentType.toMediaType(), total, onProgress)
        val call = transferHttp.newCall(Request.Builder().url(url).put(body).build())
        val cancelHook = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) call.cancel()
        }
        try {
            call.execute().use { res ->
                if (!res.isSuccessful) {
                    val fallback = if (res.code >= 500) {
                        "存储服务繁忙（HTTP ${res.code}），请稍后重试"
                    } else {
                        "音频上传失败（HTTP ${res.code}）"
                    }
                    throw ApiException(fallback, res.code)
                }
            }
            onProgress(total, total)
        } catch (e: IOException) {
            // 同下载：取消导致的写失败要转成 CancellationException，别让 UI 报「网络失败」
            coroutineContext.ensureActive()
            throw ApiException("音频上传失败：$NETWORK_ERROR_MESSAGE", 0)
        } finally {
            cancelHook?.dispose()
        }
    }

    /** 计数 RequestBody：写文件时回报已发送字节数（用于上传进度条） */
    private class ProgressFileBody(
        private val file: File,
        private val mediaType: MediaType,
        private val totalBytes: Long,
        private val onProgress: (sent: Long, total: Long) -> Unit,
    ) : RequestBody() {
        override fun contentType(): MediaType = mediaType

        override fun contentLength(): Long = totalBytes

        override fun writeTo(sink: BufferedSink) {
            var sent = 0L
            var lastReported = 0L
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    sink.write(buffer, 0, read)
                    sent += read
                    if (sent - lastReported >= 256 * 1024 || sent == totalBytes) {
                        lastReported = sent
                        onProgress(sent, totalBytes)
                    }
                }
            }
            onProgress(sent, totalBytes)
        }
    }

    // ---------- 认证 ----------

    suspend fun login(email: String, password: String): AuthResponse =
        sendDecoded("POST", "/auth/login", LoginRequest(email, password), LoginRequest.serializer(), AuthResponse.serializer())

    suspend fun register(email: String, username: String, password: String, code: String): AuthResponse =
        sendDecoded(
            "POST", "/auth/register",
            RegisterRequest(email, username, password, code),
            RegisterRequest.serializer(), AuthResponse.serializer()
        )

    suspend fun sendCode(email: String, purpose: String): OkResponse =
        sendDecoded("POST", "/auth/send-code", SendCodeRequest(email, purpose), SendCodeRequest.serializer(), OkResponse.serializer())

    suspend fun forgot(email: String): OkResponse =
        sendDecoded("POST", "/auth/forgot", SendCodeRequest(email, "reset"), SendCodeRequest.serializer(), OkResponse.serializer())

    suspend fun resetPassword(email: String, code: String, newPassword: String): OkResponse =
        sendDecoded(
            "POST", "/auth/reset-password",
            ResetPasswordRequest(email, code, newPassword),
            ResetPasswordRequest.serializer(), OkResponse.serializer()
        )

    suspend fun me(): MeResponse = getDecoded("/auth/me", MeResponse.serializer())

    // ---------- 头像 ----------

    suspend fun avatarPresign(name: String): AvatarPresignResponse =
        sendDecoded("POST", "/users/avatar-presign", PresignNameRequest(name), PresignNameRequest.serializer(), AvatarPresignResponse.serializer())

    suspend fun avatarComplete(key: String): OkResponse =
        sendDecoded("POST", "/users/avatar-complete", AvatarCompleteRequest(key), AvatarCompleteRequest.serializer(), OkResponse.serializer())

    // ---------- 歌曲 ----------

    private fun songsPath(q: String?, genre: String?, page: Int, limit: Int): String {
        val params = buildList {
            if (!q.isNullOrBlank()) add("q=" + urlEncode(q))
            if (!genre.isNullOrBlank()) add("genre=" + urlEncode(genre))
            add("page=$page")
            add("limit=$limit")
        }
        return "/songs?" + params.joinToString("&")
    }

    suspend fun listSongs(q: String? = null, genre: String? = null, page: Int = 1, limit: Int = 20): SongListResponse =
        getDecoded(songsPath(q, genre, page, limit), SongListResponse.serializer())

    /**
     * 拉取**全部**歌曲（自动翻页）。
     *
     * 后端 `/songs` 的 limit 上限被夹在 50（`Math.min(50, ...)`），所以一次请求最多 50 首；
     * 只取第一页就会出现「全部歌曲只显示 20/50 首」。这里按 page 逐页取完为止。
     *
     * @param onProgress 每页回来时回调 (已累计条数, 总数)，用于边加载边刷新列表
     */
    suspend fun listAllSongs(
        q: String? = null,
        genre: String? = null,
        pageSize: Int = 50,
        onProgress: ((songs: List<Song>, total: Int) -> Unit)? = null,
    ): SongListResponse = withContext(Dispatchers.IO) {
        val collected = mutableListOf<Song>()
        var page = 1
        var total = 0
        while (true) {
            val res = listSongs(q = q, genre = genre, page = page, limit = pageSize)
            total = res.total
            if (res.songs.isEmpty()) break
            collected += res.songs
            onProgress?.let { cb ->
                withContext(Dispatchers.Main) { cb(collected.toList(), total) }
            }
            // 取够了 / 没有更多了
            if (collected.size >= total) break
            if (res.songs.size < pageSize) break
            page++
            // 保险：避免后端 total 异常导致无限翻页
            if (page > 200) break
        }
        SongListResponse(songs = collected, total = total)
    }

    // ---------- 首屏秒出：同步读缓存（可能为 null，为 null 时照常走网络） ----------

    private fun <T> cacheDecode(path: String, d: DeserializationStrategy<T>): T? =
        DataCache.peek(path)?.let { runCatching { AppJson.instance.decodeFromString(d, it) }.getOrNull() }

    fun cachedSongs(q: String? = null, genre: String? = null, page: Int = 1, limit: Int = 20): SongListResponse? =
        cacheDecode(songsPath(q, genre, page, limit), SongListResponse.serializer())

    fun cachedGenres(): GenreListResponse? = cacheDecode("/songs/genres", GenreListResponse.serializer())

    fun cachedFavorites(): SongListResponse? = cacheDecode("/songs/favorites", SongListResponse.serializer())

    /** 我的歌单缓存（60s 有效）：切回「歌单」tab 先渲染再后台刷新，不闪白 */
    fun cachedPlaylists(): PlaylistListResponse? =
        cacheDecode("/playlists/mine", PlaylistListResponse.serializer())

    fun cachedLyrics(songId: Int): String? = DataCache.peek("/songs/$songId/lyrics")

    suspend fun songDetail(id: Int): SongDetailResponse = getDecoded("/songs/$id", SongDetailResponse.serializer())

    suspend fun lyrics(songId: Int): String = getRaw("/songs/$songId/lyrics")

    /**
     * 歌词候选来源（内嵌 ID3/FLAC / 网易云 / 网易云·翻译 / 当前使用）。
     * 登录用户即可调用；服务端会尽力而为，网易云不可达时只是少几条候选。
     */
    suspend fun lyricCandidates(songId: Int): LyricCandidatesResponse =
        getDecoded("/songs/$songId/lyric-candidates", LyricCandidatesResponse.serializer())

    suspend fun genres(): GenreListResponse = getDecoded("/songs/genres", GenreListResponse.serializer())

    suspend fun favorites(): SongListResponse = getDecoded("/songs/favorites", SongListResponse.serializer())

    suspend fun favorite(id: Int): FavoriteResponse =
        decodeOnly("POST", "/songs/$id/favorite", FavoriteResponse.serializer())

    suspend fun unfavorite(id: Int): FavoriteResponse =
        decodeOnly("DELETE", "/songs/$id/favorite", FavoriteResponse.serializer())

    suspend fun deleteSong(id: Int): OkResponse =
        decodeOnly("DELETE", "/songs/$id", OkResponse.serializer())

    suspend fun presign(req: PresignRequest): PresignResponse =
        sendDecoded("POST", "/songs/presign", req, PresignRequest.serializer(), PresignResponse.serializer())

    suspend fun complete(req: CompleteRequest): CompleteResponse =
        sendDecoded("POST", "/songs/complete", req, CompleteRequest.serializer(), CompleteResponse.serializer())

    // ---------- 歌单 ----------

    suspend fun myPlaylists(): PlaylistListResponse = getDecoded("/playlists/mine", PlaylistListResponse.serializer())

    suspend fun createPlaylist(name: String): CreateIdResponse =
        sendDecoded("POST", "/playlists", CreatePlaylistRequest(name), CreatePlaylistRequest.serializer(), CreateIdResponse.serializer())

    suspend fun playlistDetail(id: Int): PlaylistDetailResponse =
        getDecoded("/playlists/$id", PlaylistDetailResponse.serializer())

    suspend fun addSongToPlaylist(playlistId: Int, songId: Int): OkResponse =
        sendDecoded(
            "POST", "/playlists/$playlistId/songs",
            AddSongRequest(songId), AddSongRequest.serializer(), OkResponse.serializer()
        )

    suspend fun removeSongFromPlaylist(playlistId: Int, songId: Int): OkResponse =
        decodeOnly("DELETE", "/playlists/$playlistId/songs/$songId", OkResponse.serializer())

    suspend fun deletePlaylist(id: Int): OkResponse =
        decodeOnly("DELETE", "/playlists/$id", OkResponse.serializer())

    // ---------- 评论 ----------

    suspend fun comments(songId: Int): CommentListResponse =
        getDecoded("/comments/song/$songId", CommentListResponse.serializer())

    suspend fun createComment(songId: Int, content: String): CommentCreateResponse =
        sendDecoded(
            "POST", "/comments",
            CreateCommentRequest(songId, content), CreateCommentRequest.serializer(), CommentCreateResponse.serializer()
        )

    suspend fun deleteComment(id: Int): OkResponse =
        decodeOnly("DELETE", "/comments/$id", OkResponse.serializer())

    // ---------- 管理员 ----------

    suspend fun adminUsers(): AdminUserListResponse = getDecoded("/admin/users", AdminUserListResponse.serializer())

    suspend fun adminUpdateUser(id: Int, req: AdminUpdateUserRequest): AdminUpdateResponse =
        sendDecoded(
            "PATCH", "/admin/users/$id", req,
            AdminUpdateUserRequest.serializer(), AdminUpdateResponse.serializer()
        )

    suspend fun adminDeleteUser(id: Int): OkResponse =
        decodeOnly("DELETE", "/admin/users/$id", OkResponse.serializer())

    // ---------- 管理员：服务端标签 ----------

    /** 管理员歌曲列表（标签工具/管理面板备用；主流程只需要单曲的 fetch-tags） */
    suspend fun adminSongs(page: Int = 1, limit: Int = 20, q: String? = null): AdminSongListResponse {
        val params = buildList {
            add("page=$page")
            add("limit=$limit")
            if (!q.isNullOrBlank()) add("q=" + urlEncode(q))
        }
        return getDecoded("/admin/songs?" + params.joinToString("&"), AdminSongListResponse.serializer())
    }

    /**
     * 让服务端从音频文件里解析标签并暂存封面到 OSS。
     * 服务端要 Range 读 512KB + 可能上传封面，比较慢（OkHttp callTimeout 120s 足够）。
     */
    suspend fun adminFetchTags(id: Int): AdminFetchTagsResponse =
        decodeOnly("POST", "/admin/songs/$id/fetch-tags", AdminFetchTagsResponse.serializer())

    /** 应用勾选的标签字段（只更新非空的那些） */
    suspend fun adminUpdateTags(id: Int, req: AdminUpdateTagsRequest): AdminUpdateTagsResponse =
        sendDecoded(
            "PATCH", "/admin/songs/$id/tags", req,
            AdminUpdateTagsRequest.serializer(), AdminUpdateTagsResponse.serializer()
        )

    // ---------- 管理员：联网（网易云）标签 ----------

    /**
     * 联网搜索标签候选（服务端代理网易云：先搜索再补详情/封面，自带 8s 超时）。
     * keyword 为空时服务端用「标题 + 歌手」自动拼。
     */
    suspend fun adminFetchOnlineTags(id: Int, keyword: String? = null): AdminOnlineTagsResponse =
        sendDecoded(
            "POST", "/admin/songs/$id/fetch-online-tags",
            AdminFetchOnlineTagsRequest(keyword = keyword?.trim()?.takeIf { it.isNotEmpty() }),
            AdminFetchOnlineTagsRequest.serializer(), AdminOnlineTagsResponse.serializer()
        )

    /** 应用选中的网易云候选字段；响应结构（success + 更新后整行）与本地标签一致 */
    suspend fun adminApplyOnlineTags(id: Int, req: AdminApplyOnlineTagsRequest): AdminUpdateTagsResponse =
        sendDecoded(
            "POST", "/admin/songs/$id/apply-online-tags", req,
            AdminApplyOnlineTagsRequest.serializer(), AdminUpdateTagsResponse.serializer()
        )

    // ---------- 管理员：保存歌词 ----------

    /**
     * 把选中的歌词文本保存为服务器歌词（服务端上传 OSS + 写 lyrics_key）。
     * 成功后 sendRaw 会清空 DataCache，所以随后 `lyrics(id)` 拉到的必然是刚保存的新内容。
     */
    suspend fun adminSaveLyric(id: Int, lrc: String): AdminUpdateTagsResponse =
        sendDecoded(
            "POST", "/admin/songs/$id/lyric",
            LyricSaveRequest(lrc), LyricSaveRequest.serializer(), AdminUpdateTagsResponse.serializer()
        )

    // ---------- 管理员：导入在线歌曲 ----------

    /** 搜索在线音源候选（服务端代理音乐源 API，固定 20 条/页）。GET → 走幂等重试 */
    suspend fun adminImportSearch(q: String, source: String = "netease", page: Int = 1): ImportSearchResponse {
        val params = buildList {
            add("q=" + urlEncode(q))
            add("source=" + urlEncode(source))
            add("page=$page")
        }
        return getDecoded("/admin/import/search?" + params.joinToString("&"), ImportSearchResponse.serializer())
    }

    /**
     * 预览：取音源直链 + 是否已在曲库（不落库）。
     * 虽然用 POST，但服务端只读不写，属于幂等查询 → 网络层失败自动重试一次。
     */
    suspend fun adminImportPreview(source: String, sourceId: Long): ImportPreviewResponse =
        retryIdempotent {
            sendDecoded(
                "POST", "/admin/import/preview",
                ImportPreviewRequest(source, sourceId),
                ImportPreviewRequest.serializer(), ImportPreviewResponse.serializer()
            )
        }

    /**
     * 保存入库：服务端要下载音频（上限 100MB）+ 封面 + 歌词再上传 OSS，可能比较慢，
     * OkHttp 的 callTimeout 120s 是兜底；失败会返回可读中文 error（422/409 等）。
     */
    suspend fun adminImportSave(source: String, sourceId: Long, saveLyric: Boolean = true): ImportSaveResponse =
        sendDecoded(
            "POST", "/admin/import/save",
            ImportSaveRequest(source, sourceId, saveLyric),
            ImportSaveRequest.serializer(), ImportSaveResponse.serializer()
        )

    /**
     * 直传第 1 步：解析音源直链 + 生成音频的 OSS 预签名 PUT（15 分钟有效）。
     * 旧版后端没有这个接口会返回 404 → 调用方回退到 [adminImportSave]（Worker 中转）。
     */
    suspend fun adminImportPrepare(source: String, sourceId: Long): ImportPrepareResponse =
        sendDecoded(
            "POST", "/admin/import/prepare",
            ImportPrepareRequest(source, sourceId),
            ImportPrepareRequest.serializer(), ImportPrepareResponse.serializer()
        )

    /** 直传第 3 步：音频已经由客户端直接 PUT 到 OSS，这里只提交入库（写操作，不自动重试） */
    suspend fun adminImportCommit(req: ImportCommitRequest): ImportSaveResponse =
        sendDecoded(
            "POST", "/admin/import/commit", req,
            ImportCommitRequest.serializer(), ImportSaveResponse.serializer()
        )

    // ---------- 资源地址 ----------

    fun streamUrl(songId: Int): String = "$BASE/songs/$songId/stream"

    fun lyricsUrl(songId: Int): String = "$BASE/songs/$songId/lyrics"

    /**
     * 封面地址。
     *
     * 带 `?v=<cover_key>`：封面被换掉后（管理员标签工具应用解析封面 / 重新上传）URL 才会变，
     * 否则 Coil 会按同一个 URL 命中原图的磁盘缓存，界面上看起来「换了封面却没变」。
     * 后端 `/songs/{id}/cover` 只按 id 查库，多余的 query 参数会被忽略。
     */
    fun coverUrl(song: Song): String? =
        if (song.coverKey.isNullOrBlank()) null
        else "$BASE/songs/${song.id}/cover?v=" + urlEncode(song.coverKey)

    fun avatarUrl(user: User): String =
        "$BASE/users/${user.id}/avatar?v=" + urlEncode(user.avatarKey ?: "default")

    fun avatarUrl(userId: Int, avatarKey: String?): String =
        "$BASE/users/$userId/avatar?v=" + urlEncode(avatarKey ?: "default")

    private fun urlEncode(s: String): String =
        java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
