using System.Text.Json.Serialization;

namespace FamousMusic.Desktop.Data;

// ============================================================
// 管理员接口的请求 / 响应 DTO。
// 字段名严格对照服务端实现：
//   api/src/routes/admin.ts（标签） · api/src/routes/import.ts（联网导入）
// 说明：数据库列（cover_key 等）是 snake_case，业务字段（sourceId/coverUrl 等）是
// camelCase；这里逐字段用 JsonPropertyName 标注，不做任何猜测。
// ============================================================

// ---------- 歌曲标签：本地文件解析 ----------

public sealed class AdminTagCurrent
{
    [JsonPropertyName("title")] public string Title { get; set; } = "";
    [JsonPropertyName("artist")] public string Artist { get; set; } = "";
    [JsonPropertyName("genre")] public string Genre { get; set; } = "";
    [JsonPropertyName("cover_key")] public string? CoverKey { get; set; }
}

public sealed class ParsedTags
{
    [JsonPropertyName("title")] public string? Title { get; set; }
    [JsonPropertyName("artist")] public string? Artist { get; set; }
    [JsonPropertyName("album")] public string? Album { get; set; }
    [JsonPropertyName("genre")] public string? Genre { get; set; }
    [JsonPropertyName("year")] public string? Year { get; set; }
    [JsonPropertyName("track")] public string? Track { get; set; }
    [JsonPropertyName("coverMime")] public string? CoverMime { get; set; }
    /// <summary>转存到 OSS 的封面 key（应用时回传给 PATCH）</summary>
    [JsonPropertyName("coverKey")] public string? CoverKey { get; set; }
    /// <summary>封面的预签名 GET 地址（应用前预览用，有时效）</summary>
    [JsonPropertyName("coverUrl")] public string? CoverUrl { get; set; }
}

public sealed class FetchTagsResponse
{
    [JsonPropertyName("success")] public bool Success { get; set; }
    [JsonPropertyName("current")] public AdminTagCurrent? Current { get; set; }
    [JsonPropertyName("parsed")] public ParsedTags? Parsed { get; set; }
}

/// <summary>PATCH /admin/songs/:id/tags 请求体：只发送出现的字段（null 不序列化）</summary>
public sealed class PatchSongTagsRequest
{
    [JsonPropertyName("title"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? Title { get; set; }

    [JsonPropertyName("artist"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? Artist { get; set; }

    [JsonPropertyName("genre"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? Genre { get; set; }

    [JsonPropertyName("coverKey"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? CoverKey { get; set; }
}

// ---------- 歌曲标签：网易云 ----------

/// <summary>网易云搜索候选（fetch-online-tags 与 import/search 共用同一形状）</summary>
public sealed class NeteaseCandidateDto
{
    [JsonPropertyName("sourceId")] public long SourceId { get; set; }
    [JsonPropertyName("title")] public string Title { get; set; } = "";
    [JsonPropertyName("artist")] public string Artist { get; set; } = "";
    [JsonPropertyName("album")] public string? Album { get; set; }
    [JsonPropertyName("durationMs")] public long? DurationMs { get; set; }
    [JsonPropertyName("coverUrl")] public string? CoverUrl { get; set; }
}

public sealed class FetchOnlineTagsRequest
{
    [JsonPropertyName("source")] public string Source { get; set; } = "netease";
    [JsonPropertyName("keyword"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? Keyword { get; set; }
}

public sealed class FetchOnlineTagsResponse
{
    [JsonPropertyName("success")] public bool Success { get; set; }
    [JsonPropertyName("source")] public string Source { get; set; } = "netease";
    [JsonPropertyName("query")] public string Query { get; set; } = "";
    [JsonPropertyName("candidates")] public List<NeteaseCandidateDto> Candidates { get; set; } = new();
}

public sealed class ApplyOnlineTagsFlags
{
    [JsonPropertyName("title")] public bool Title { get; set; }
    [JsonPropertyName("artist")] public bool Artist { get; set; }
    [JsonPropertyName("cover")] public bool Cover { get; set; }
}

public sealed class ApplyOnlineTagsRequest
{
    [JsonPropertyName("source")] public string Source { get; set; } = "netease";
    [JsonPropertyName("sourceId")] public long SourceId { get; set; }
    [JsonPropertyName("apply")] public ApplyOnlineTagsFlags Apply { get; set; } = new();
}

public sealed class AppliedOnlineTags
{
    [JsonPropertyName("title")] public string? Title { get; set; }
    [JsonPropertyName("artist")] public string? Artist { get; set; }
    [JsonPropertyName("coverKey")] public string? CoverKey { get; set; }
}

public sealed class ApplyOnlineTagsResponse
{
    [JsonPropertyName("success")] public bool Success { get; set; }
    [JsonPropertyName("song")] public Song? Song { get; set; }
    [JsonPropertyName("applied")] public AppliedOnlineTags? Applied { get; set; }
}

// ---------- 联网导入 ----------

public sealed class ImportSearchResponse
{
    [JsonPropertyName("success")] public bool Success { get; set; }
    [JsonPropertyName("source")] public string Source { get; set; } = "netease";
    /// <summary>gdstudio | netease（服务端搜索兜底来源，仅展示用）</summary>
    [JsonPropertyName("provider")] public string? Provider { get; set; }
    [JsonPropertyName("query")] public string Query { get; set; } = "";
    [JsonPropertyName("candidates")] public List<NeteaseCandidateDto> Candidates { get; set; } = new();
}

public sealed class ImportPreviewRequest
{
    [JsonPropertyName("source")] public string Source { get; set; } = "netease";
    [JsonPropertyName("sourceId")] public long SourceId { get; set; }
}

public sealed class ImportPreviewResponse
{
    [JsonPropertyName("success")] public bool Success { get; set; }
    [JsonPropertyName("source")] public string Source { get; set; } = "netease";
    [JsonPropertyName("sourceId")] public long SourceId { get; set; }
    [JsonPropertyName("title")] public string Title { get; set; } = "";
    [JsonPropertyName("artist")] public string Artist { get; set; } = "";
    [JsonPropertyName("album")] public string? Album { get; set; }
    [JsonPropertyName("durationMs")] public long? DurationMs { get; set; }
    [JsonPropertyName("coverUrl")] public string? CoverUrl { get; set; }
    [JsonPropertyName("audioUrl")] public string? AudioUrl { get; set; }
    /// <summary>ok | unavailable | error（旧后端可能没有该字段，按 audioUrl 兜底）</summary>
    [JsonPropertyName("audioStatus")] public string? AudioStatus { get; set; }
    [JsonPropertyName("audioError")] public string? AudioError { get; set; }
    [JsonPropertyName("br")] public int? Br { get; set; }
    [JsonPropertyName("sizeBytes")] public long? SizeBytes { get; set; }
    [JsonPropertyName("existingSongId")] public int? ExistingSongId { get; set; }
}

public sealed class ImportPrepareResponse
{
    [JsonPropertyName("success")] public bool Success { get; set; }
    [JsonPropertyName("source")] public string Source { get; set; } = "netease";
    [JsonPropertyName("sourceId")] public long SourceId { get; set; }
    [JsonPropertyName("title")] public string Title { get; set; } = "";
    [JsonPropertyName("artist")] public string Artist { get; set; } = "";
    [JsonPropertyName("album")] public string? Album { get; set; }
    [JsonPropertyName("durationMs")] public long? DurationMs { get; set; }
    [JsonPropertyName("coverUrl")] public string? CoverUrl { get; set; }
    /// <summary>音源直链（客户端下载用）</summary>
    [JsonPropertyName("audioUrl")] public string AudioUrl { get; set; } = "";
    /// <summary>音频在 OSS 的目标 key（commit 时回传）</summary>
    [JsonPropertyName("audioKey")] public string AudioKey { get; set; } = "";
    /// <summary>15 分钟有效的预签名 PUT 地址（客户端直传）</summary>
    [JsonPropertyName("uploadUrl")] public string UploadUrl { get; set; } = "";
    [JsonPropertyName("uploadContentType")] public string UploadContentType { get; set; } = "audio/mpeg";
    [JsonPropertyName("br")] public int? Br { get; set; }
    [JsonPropertyName("sizeBytes")] public long? SizeBytes { get; set; }
    [JsonPropertyName("coverKey")] public string? CoverKey { get; set; }
    [JsonPropertyName("lyricsKey")] public string? LyricsKey { get; set; }
}

public sealed class ImportCommitRequest
{
    [JsonPropertyName("source")] public string Source { get; set; } = "netease";
    [JsonPropertyName("sourceId")] public long SourceId { get; set; }
    [JsonPropertyName("audioKey")] public string AudioKey { get; set; } = "";
    [JsonPropertyName("coverKey"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? CoverKey { get; set; }
    [JsonPropertyName("lyricsKey"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? LyricsKey { get; set; }
    [JsonPropertyName("sizeBytes"), JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public long? SizeBytes { get; set; }
}

public sealed class ImportSaveRequest
{
    [JsonPropertyName("source")] public string Source { get; set; } = "netease";
    [JsonPropertyName("sourceId")] public long SourceId { get; set; }
    [JsonPropertyName("saveLyric")] public bool SaveLyric { get; set; } = true;
}
