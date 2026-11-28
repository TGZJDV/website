# 客户端共享契约（Android / Windows / Web）

> 本文件是**跨端唯一的格式真源**。改动格式必须同时更新本文档，并通知另外两端。
> 最后更新：2026-11-28

## 1. 歌词：逐行 / 逐字

### 1.1 存储格式（数据库 lyrics_key → OSS 文本文件，统一 `.lrc`）
只有一种文件格式：**Enhanced LRC**。逐行歌词是它的退化情况。

逐行（普通）：
```
[00:12.34]这一行歌词
[00:18.00]下一行
```

逐字（Enhanced LRC）：每行在行时间标签后，用 `<mm:ss.xx>` 标注**每个片段（字/词）**的开始时间。
```
[00:12.34]<00:12.34>这<00:12.50>一<00:12.62>行<00:12.80>歌<00:12.95>词
[00:18.00]<00:18.00>下<00:18.20>一<00:18.45>行
```

规则（三端必须一致）：
- 时间格式统一 `mm:ss.xx`（两位小数，毫秒截断）；行标签 `[..]`，字标签 `<..>`
- 行标签必须存在；“逐字”行内至少 1 个字标签；字标签后的文本直到下一个 `<` 或行尾属于该片段
- 客户端判定：**行内出现 `<数字:数字` 即视为逐字行**，否则按逐行渲染（同一文件可混合，逐行处理即可）
- 解析容错：字标签解析失败时，整行退化为逐行显示
- 保存到服务器时：原样上传文本（服务端不再做格式转换），客户端负责把 yrc 转成 Enhanced LRC

### 1.2 候选接口的类型标记
`GET /api/songs/:id/lyric-candidates`（登录可用）返回的 `candidates[]` 每项含：
```jsonc
{
  "id": "netease-1901371647",
  "source": "stored" | "embedded" | "netease" | "netease-translation",
  "type": "word" | "line",        // word=逐字（Enhanced LRC），line=逐行
  "title": "...", "subtitle": "...",
  "lrc": "<Enhanced LRC 文本>",
  "synced": true                  // 是否带时间轴
}
```
- 客户端列表上要给 `type` 显示标签：`逐字` / `逐行`
- `netease-translation` 的候选永远是 `line`
- 保存：`POST /api/admin/songs/:id/lyric` body `{lrc:"<文本>"}` —— 不区分逐字/逐行，原样存储

### 1.3 服务端 yrc（网易云逐字）原始格式（仅服务端解析用）
`GET https://music.163.com/api/song/lyric?id=<id>&lv=-1&kv=-1&tv=-1&rv=1&yv=1`
```json
{"yrc":{"lyric":"[0,0](0,0,0) 作词 : 唐恬\n[12000,3200](12000,400,0)这(12400,300,0)一 ..."}}
```
每行 `[行起始ms,行时长ms](首字起始ms,首字时长ms,?)字号片段*`，片段之间**没有分隔符**，紧跟 `(start,dur,tag)` 后是该片段文本。
服务端负责把它转成 1.1 的 Enhanced LRC，客户端不做 yrc 解析。

## 2. 播放层歌词接口（保持不变）
- `GET /api/songs/:id/lyrics` → 纯文本（Enhanced LRC 原样）；无歌词返回 404 或空
- 客户端按 1.1 规则解析

## 3. 音乐标签（管理员）
- `GET  /api/admin/songs?page=&limit=&q=` → 歌曲列表
- `POST /api/admin/songs/:id/fetch-tags` → 本地文件 ID3/FLAC 解析
- `PATCH /api/admin/songs/:id/tags` → 应用勾选字段
- `POST /api/admin/songs/:id/fetch-online-tags` → 网易云搜索候选
- `POST /api/admin/songs/:id/apply-online-tags` → 应用网易云标签

## 4. 联网导入（管理员）
- `GET  /api/admin/import/search?q=&source=netease&page=1`
  → `{success,source,query,provider,candidates:[{sourceId,title,artist,album,durationMs,coverUrl}]}`
- `POST /api/admin/import/preview` `{source,sourceId}`
  → `{success,...,audioUrl,audioStatus:"ok"|"unavailable"|"error",audioError,existingSongId}`
- `POST /api/admin/import/prepare` `{source,sourceId}`
  → `{success,audioUrl,audioKey,uploadUrl,uploadContentType,coverKey?,lyricsKey?,sizeBytes?}`
- 客户端：下载 `audioUrl` → PUT `uploadUrl`（预签名，15 分钟有效）→
- `POST /api/admin/import/commit` `{source,sourceId,audioKey,coverKey?,lyricsKey?,sizeBytes?}` → `{success,song}`
- 旧接口 `POST /api/admin/import/save`（服务端中转下载）保留，仅作兜底

## 5. 深链（NFC / 外部打开）
- `tgzjdvmusic://song/<id>`（自定义 scheme，必进 App）
- `https://music.tgzjdv.cn/song/<id>`（App Links；未安装则网页版）
- 行为：打开 App → 加载该歌曲 → 播放 → 跳播放页

## 6. 鉴权
- 除 `/api/health`、`/api/songs*` 的 GET、`/api/download/*` 外，其余需要 `Authorization: Bearer <JWT>`
- 管理员接口额外要求 `user.is_admin == 1`
