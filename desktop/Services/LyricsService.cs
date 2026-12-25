using System.IO;
using System.Text;
using System.Text.RegularExpressions;
using FamousMusic.Desktop.Data;

namespace FamousMusic.Desktop.Services;

/// <summary>
/// 逐字歌词的一个片段（字 / 词），<see cref="Time"/> 是该片段的开始时间。
/// 只有 Enhanced LRC 的逐字行才会有片段列表（见 docs/client-contracts.md 1.1）。
/// </summary>
public sealed class LyricSegment
{
    public TimeSpan Time { get; init; }
    public string Text { get; init; } = "";
    public override string ToString() => $"<{Time:mm\\:ss\\.ff}>{Text}";
}

/// <summary>
/// 一行歌词。<see cref="Time"/> 为 <see cref="TimeSpan.Zero"/> 且 <see cref="IsTimed"/> 为 false
/// 时表示「无时间轴的纯文本歌词」（只有一行整段文本）。
///
/// 逐字行：<see cref="Segments"/> 非空，且 <see cref="Text"/> 是各片段拼接出的显示文本
/// （**不含** &lt;mm:ss.xx&gt; 标签）。逐行行：Segments 为空。
/// </summary>
public sealed class LyricLine
{
    public TimeSpan Time { get; init; }
    public string Text { get; init; } = "";

    /// <summary>该行是否是纯文本歌词（没有时间轴）</summary>
    public bool IsTimed { get; init; } = true;

    /// <summary>逐字片段（空 = 逐行行 / 纯文本行）</summary>
    public IReadOnlyList<LyricSegment> Segments { get; init; } = Array.Empty<LyricSegment>();

    /// <summary>
    /// 译文（可选）。融合歌词里「原文行 + 同时间戳的译文行」解析后合并到这里；
    /// 译文只显示在原文下方，不参与逐字/高亮计时（对齐 Android LrcLine.translation）。
    /// </summary>
    public string? Translation { get; init; }

    /// <summary>该行是否是逐字行（至少一个片段）</summary>
    public bool IsWordTimed => Segments.Count > 0;

    /// <summary>
    /// 按播放位置找当前唱到的片段下标（-1 = 该行还没开始唱）。
    /// 只对逐字行有意义。
    /// </summary>
    public int SegmentIndexAt(TimeSpan position)
    {
        var idx = -1;
        for (var i = 0; i < Segments.Count; i++)
        {
            if (Segments[i].Time <= position) idx = i;
            else break;
        }
        return idx;
    }

    public override string ToString() => $"[{Time:mm\\:ss\\.ff}] {Text}";
}

/// <summary>一个歌词文档</summary>
public sealed class Lyrics
{
    public List<LyricLine> Lines { get; init; } = new();

    /// <summary>原始 LRC 文本（解析失败时可用于直接展示或排查）</summary>
    public string Raw { get; init; } = "";

    /// <summary>是否带时间轴。纯文本歌词（无 [mm:ss] 标签）时为 false。</summary>
    public bool IsTimed => Lines.Any(l => l.IsTimed);

    /// <summary>是否含逐字行（任一行为 Enhanced LRC 逐字行）</summary>
    public bool HasWordTiming => Lines.Any(l => l.IsWordTimed);

    public bool IsEmpty => Lines.Count == 0;

    /// <summary>
    /// 按播放位置找当前应高亮的行索引。
    /// 返回 -1 表示「还没到第一句」或「纯文本歌词」。逐行线性扫描即可（歌词最多几百行）。
    /// </summary>
    public int IndexAt(TimeSpan position)
    {
        if (!IsTimed || Lines.Count == 0) return -1;
        var idx = -1;
        for (var i = 0; i < Lines.Count; i++)
        {
            if (Lines[i].IsTimed && Lines[i].Time <= position) idx = i;
            else if (Lines[i].IsTimed) break;
        }
        return idx;
    }
}

/// <summary>
/// 歌词服务：拉 LRC 文本 → 解析成 <see cref="Lyrics"/>。
///
/// 格式真源见 <c>docs/client-contracts.md</c> 第 1 节（三端共用）：
///   * 逐行：<c>[00:12.34]这一行歌词</c>
///   * 逐字（Enhanced LRC）：<c>[00:12.34]&lt;00:12.34&gt;这&lt;00:12.50&gt;一...</c>
///   * 客户端判定：行内出现 <c>&lt;数字:数字</c> 即视为逐字行，否则逐行渲染（同一文件可混合）
///   * 字标签解析失败时，整行退化为逐行显示（去掉标签文本）
///
/// 其它解析规则（对照 Android 端 Lrc.kt）：
///   - 时间标签 <c>[mm:ss]</c> / <c>[mm:ss.xx]</c> / <c>[mm:ss.xxx]</c> / <c>[mm:ss:xx]</c>
///   - **一行多标签**：<c>[00:12.00][01:20.00]同一句</c> 展开成多行
///   - 无时间标签的行：整段没有标签时当作纯文本歌词；混在带标签文件里则丢弃
///   - 元信息行 <c>[ti:]</c> <c>[ar:]</c> <c>[al:]</c> <c>[by:]</c> <c>[offset:]</c> 忽略
/// 纯文本歌词与带时间轴歌词分别缓存；接口 404（无歌词）返回空 <see cref="Lyrics"/> 且缓存住，
/// 避免反复对同一首歌打 404（后端对无歌词歌曲直接返回 404 "暂无歌词"）。
/// </summary>
public static class LyricsService
{
    // [mm:ss] / [mm:ss.xx] / [mm:ss:xx] / [mm:ss.xxx]；分秒允许 1-2 位，参考实现用固定 2 位，这里放宽
    private static readonly Regex TimeTag =
        new(@"\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\]", RegexOptions.Compiled);

    // 逐字标签 <mm:ss.xx>（契约 1.1：行标签 [..]，字标签 <..>）
    private static readonly Regex WordTag =
        new(@"<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>", RegexOptions.Compiled);

    // 契约判定：行内出现 <数字:数字 即视为逐字行（用于后端未返回 type 时的兜底）
    private static readonly Regex WordTagProbe = new(@"<\d{1,3}:\d{1,2}", RegexOptions.Compiled);

    // 参考实现 MusicPlayer.cs 用的整行正则（保留以对齐行为，实际用 TimeTag 支持一行多标签）
    private static readonly Regex StrictLine =
        new(@"^\[(\d{2}):(\d{2})[\.\:](\d{2})\]\s*(.*)$", RegexOptions.Compiled);

    private static readonly Regex MetaTag =
        new(@"^\[(ti|ar|al|au|by|offset|length|re|ve):.*\]$", RegexOptions.Compiled | RegexOptions.IgnoreCase);

    /// <summary>歌词缓存：songId → Lyrics（含「确认无歌词」的负缓存）</summary>
    private static readonly Dictionary<int, Lyrics> Cache = new();

    private static readonly SemaphoreSlim Gate = new(1, 1);

    private static readonly Lyrics Empty = new() { Lines = new List<LyricLine>(), Raw = "" };

    /// <summary>歌词**磁盘**缓存目录：%LOCALAPPDATA%\FamousMusic\lyrics_cache\&lt;songId&gt;.lrc</summary>
    private static readonly string CacheDir = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "FamousMusic", "lyrics_cache");

    private static string CacheFile(int songId) => Path.Combine(CacheDir, songId + ".lrc");

    private static string? ReadDisk(int songId)
    {
        try
        {
            var f = CacheFile(songId);
            return File.Exists(f) ? File.ReadAllText(f) : null;
        }
        catch { return null; }
    }

    private static void WriteDisk(int songId, string raw)
    {
        try
        {
            Directory.CreateDirectory(CacheDir);
            var f = CacheFile(songId);
            var tmp = f + ".tmp";
            File.WriteAllText(tmp, raw);
            File.Move(tmp, f, overwrite: true);
        }
        catch { /* 磁盘缓存失败不影响主流程 */ }
    }

    /// <summary>
    /// 只读本地缓存（内存 → 磁盘）。没有则返回 null。
    /// 用于界面「秒开」：切歌 / 冷启动先用缓存把歌词铺上，再静默刷新。
    /// 空 Lyrics（确认无歌词）也是有效缓存。
    /// </summary>
    public static Lyrics? TryGetCached(int songId)
    {
        lock (Cache)
        {
            if (Cache.TryGetValue(songId, out var hit)) return hit;
        }
        var raw = ReadDisk(songId);
        if (raw == null) return null;
        var parsed = Parse(raw);
        lock (Cache) Cache[songId] = parsed;
        return parsed;
    }

    /// <summary>清空缓存（重新登录 / 上传新歌 / 保存新歌词后必须调用）——内存 + 磁盘一起清</summary>
    public static void ClearCache()
    {
        lock (Cache) Cache.Clear();
        try
        {
            if (Directory.Exists(CacheDir))
                foreach (var f in Directory.GetFiles(CacheDir)) File.Delete(f);
        }
        catch { }
    }

    /// <summary>
    /// 取歌词。命中缓存直接返回；404（无歌词）返回空 Lyrics 并缓存；
    /// 其它错误（网络 / 5xx）**不缓存**，下次可重试。
    /// </summary>
    public static async Task<Lyrics> GetAsync(int songId, bool forceReload = false)
    {
        // ① 内存 / 磁盘缓存命中直接返回（离线也能看）
        if (!forceReload)
        {
            var hit = TryGetCached(songId);
            if (hit != null) return hit;
        }

        await Gate.WaitAsync();
        try
        {
            if (!forceReload)
            {
                var hit = TryGetCached(songId);
                if (hit != null) return hit;
            }

            Lyrics result;
            try
            {
                var raw = await Session.Current.Api.LyricsAsync(songId);
                result = Parse(raw);
                WriteDisk(songId, raw);          // 持久化（纯文本几 KB，很便宜）
            }
            catch (ApiException ex) when (ex.Status == 404)
            {
                // 后端对「没有 lyrics_key」的歌返回 404 {"error":"暂无歌词"}：这是正常状态，不算错误
                result = Empty;
                WriteDisk(songId, "");           // 负缓存也落盘，避免反复 404
            }

            lock (Cache) Cache[songId] = result;
            return result;
        }
        finally
        {
            Gate.Release();
        }
    }

    /// <summary>预取（不抛异常，后台调用用）</summary>
    public static void Prefetch(int songId)
    {
        _ = Task.Run(async () =>
        {
            try { await GetAsync(songId); }
            catch (Exception ex) { Diag.Log($"lyrics prefetch {songId} failed: {ex.Message}"); }
        });
    }

    /// <summary>整段文本是否含逐字标签（契约 1.1 的客户端判定）</summary>
    public static bool HasWordTags(string? lrc) =>
        !string.IsNullOrEmpty(lrc) && WordTagProbe.IsMatch(lrc);

    /// <summary>统计 LRC 文本的「有效歌词行数」（候选列表展示用，跳过元信息行与空行）</summary>
    public static int CountLines(string? lrc)
    {
        if (string.IsNullOrWhiteSpace(lrc)) return 0;
        var n = 0;
        foreach (var line in lrc.Split('\n'))
        {
            var t = line.Trim().TrimEnd('\r');
            if (t.Length == 0) continue;
            if (MetaTag.IsMatch(t)) continue;
            if (t.StartsWith('[') && !TimeTag.IsMatch(t)) continue;
            // 去掉时间标签 / 字标签后还有内容才算一行
            var body = WordTag.Replace(TimeTag.Replace(t, ""), "");
            if (body.Trim().Length > 0) n++;
            else if (TimeTag.IsMatch(t)) n++; // 纯空行也计入（间奏）
        }
        return n;
    }

    /// <summary>
    /// 合并同一时间戳的「原文行 + 译文行」（对齐 Android Lrc.kt mergeTranslations）：
    ///   * 主行 = 有逐字标签的那行（否则取更长的）；
    ///   * 其余行的文本拼成 <see cref="LyricLine.Translation"/>。
    /// 这样「带翻译的逐字歌词」= 原文逐字 + 译文显示在下方，高亮/滚动只认原文这一条。
    /// </summary>
    private static List<LyricLine> MergeSameTimeTranslations(List<LyricLine> sorted)
    {
        if (sorted.Count < 2) return sorted;
        var output = new List<LyricLine>(sorted.Count);
        var i = 0;
        while (i < sorted.Count)
        {
            var cur = sorted[i];
            var j = i + 1;
            while (j < sorted.Count && sorted[j].Time == cur.Time) j++;
            if (j == i + 1)
            {
                output.Add(cur);
                i = j;
                continue;
            }

            var main = cur;
            var best = (cur.IsWordTimed ? 10000 : 0) + cur.Text.Length;
            for (var k = i + 1; k < j; k++)
            {
                var score = (sorted[k].IsWordTimed ? 10000 : 0) + sorted[k].Text.Length;
                if (score > best) { best = score; main = sorted[k]; }
            }

            var parts = new List<string>();
            for (var k = i; k < j; k++)
            {
                if (ReferenceEquals(sorted[k], main)) continue;
                var piece = sorted[k].Text.Trim();
                if (piece.Length > 0) parts.Add(piece);
            }
            var translation = parts.Count > 0 ? string.Join("\n", parts) : null;

            output.Add(new LyricLine
            {
                Time = main.Time,
                Text = main.Text,
                IsTimed = main.IsTimed,
                Segments = main.Segments,
                Translation = translation,
            });
            i = j;
        }
        return output;
    }
    /// <summary>
    /// 解析 LRC 文本（含 Enhanced LRC 逐字标签）。永不抛异常（脏数据最多解析出空列表）。
    /// </summary>
    public static Lyrics Parse(string? raw)
    {
        if (string.IsNullOrWhiteSpace(raw)) return Empty;

        var timed = new List<LyricLine>();
        var plain = new List<string>();

        foreach (var line in raw.Split('\n'))
        {
            var trimmed = line.Trim().TrimEnd('\r');
            if (trimmed.Length == 0) continue;

            var matches = TimeTag.Matches(trimmed);
            if (matches.Count == 0)
            {
                if (MetaTag.IsMatch(trimmed)) continue;
                // 无时间轴：当作纯文本歌词（若混入孤立字标签，展示时去掉）
                var text = WordTag.Replace(trimmed, "").Trim();
                if (text.Length > 0 && !text.StartsWith('[') && !text.EndsWith(']'))
                    plain.Add(text);
                continue;
            }

            // 文本 = 最后一个时间标签之后的内容
            var last = matches[^1];
            var body = trimmed[(last.Index + last.Length)..].Trim();
            if (body.Length == 0) continue;

            var lineTime = ParseTagTime(matches[^1]);
            var segments = ParseWordSegments(body, lineTime);

            // 逐字行：显示文本 = 片段拼接；逐行行：原文（若有残留字标签失败则去掉）
            var display = segments.Count > 0
                ? string.Concat(segments.Select(s => s.Text))
                : WordTag.Replace(body, "").Trim();
            if (display.Length == 0) continue;

            foreach (Match m in matches)
            {
                var time = ParseTagTime(m);
                if (time == null) continue;
                timed.Add(new LyricLine
                {
                    Time = time.Value,
                    Text = display,
                    IsTimed = true,
                    Segments = segments,
                });
            }
        }

        if (timed.Count > 0)
        {
            // 稳定排序：同一时间点的多行保持原顺序
            var sorted = timed.OrderBy(l => l.Time.Ticks).ToList();
            // 同时间戳合并成「原文 + 译文」一行（对齐手机端 Lrc.kt 的 mergeTranslations）。
            // 不合并的话：融合歌词里原文行与译文行是同一时间戳的两条独立行，
            // 高亮会在原文 / 译文之间来回跳，还会多出一条纯中文的"当前行"。
            return new Lyrics { Lines = MergeSameTimeTranslations(sorted), Raw = raw };
        }

        if (plain.Count > 0)
        {
            // 纯文本歌词：合并成一行整段（UI 直接按 TextWrapping 展示）
            return new Lyrics
            {
                Lines = new List<LyricLine> { new() { Time = TimeSpan.Zero, Text = string.Join("\n", plain), IsTimed = false } },
                Raw = raw,
            };
        }

        return new Lyrics { Lines = new List<LyricLine>(), Raw = raw };
    }

    /// <summary>
    /// 解析一行正文里的字标签，得到逐字片段。
    /// 规则（契约 1.1）：标签后的文本直到下一个 &lt; 或行尾属于该片段。
    /// 任意标签解析失败 → 返回空列表（调用方退化为逐行显示）。
    /// </summary>
    private static List<LyricSegment> ParseWordSegments(string body, TimeSpan? lineTime)
    {
        var tags = WordTag.Matches(body);
        if (tags.Count == 0) return new List<LyricSegment>();

        var result = new List<LyricSegment>(tags.Count);

        // 第一个字标签之前若还有文本，挂到行时间上（罕见，避免丢字）
        if (tags[0].Index > 0)
        {
            var lead = body[..tags[0].Index].Trim();
            if (lead.Length > 0)
            {
                result.Add(new LyricSegment { Time = lineTime ?? TimeSpan.Zero, Text = lead });
            }
        }

        for (var i = 0; i < tags.Count; i++)
        {
            var tag = tags[i];
            var time = ParseTagTime(tag);
            if (time == null) return new List<LyricSegment>(); // 容错：整行退化逐行

            var start = tag.Index + tag.Length;
            var end = i + 1 < tags.Count ? tags[i + 1].Index : body.Length;
            var text = body[start..end];

            // 空片段（连续字标签）跳过：没有可高亮的字符，保留会让 run/segment 下标错位
            if (text.Length == 0) continue;
            result.Add(new LyricSegment { Time = time.Value, Text = text });
        }

        return result;
    }

    /// <summary>把一个 [mm:ss(.xx)] 或 &lt;mm:ss.xx&gt; 匹配解析成时间；失败返回 null</summary>
    private static TimeSpan? ParseTagTime(Match m)
    {
        if (!int.TryParse(m.Groups[1].Value, out var min)) return null;
        if (!int.TryParse(m.Groups[2].Value, out var sec)) return null;
        if (sec is < 0 or > 59) return null;

        var ms = 0;
        var frac = m.Groups[3].Value;
        if (frac.Length > 0 && int.TryParse(frac, out var f))
        {
            // 1 位 = 100ms，2 位 = 10ms，3 位 = 1ms（与 Lrc.kt 一致）
            ms = frac.Length switch
            {
                1 => f * 100,
                2 => f * 10,
                _ => f,
            };
        }

        return TimeSpan.FromMilliseconds(min * 60_000L + sec * 1000L + ms);
    }

    /// <summary>
    /// 从 LRC 里读 <c>[offset:+/-123]</c>（毫秒）。正数表示歌词应延后。
    /// 解析不出返回 0。需要的话把结果加到每行 Time 上（本服务默认不自动应用）。
    /// </summary>
    public static int ParseOffsetMs(string? raw)
    {
        if (string.IsNullOrWhiteSpace(raw)) return 0;
        var m = Regex.Match(raw, @"\[offset:([+-]?\d+)\]", RegexOptions.IgnoreCase);
        return m.Success && int.TryParse(m.Groups[1].Value, out var v) ? v : 0;
    }

    /// <summary>严格模式解析（与参考实现 MusicPlayer.cs 的 ParseLyrics 完全一致，供回归比对用）</summary>
    public static List<LyricLine> ParseStrict(string? raw)
    {
        var result = new List<LyricLine>();
        if (string.IsNullOrWhiteSpace(raw)) return result;

        foreach (var line in raw.Split('\n', StringSplitOptions.RemoveEmptyEntries))
        {
            var trimmed = line.Trim();
            if (trimmed.Length == 0) continue;

            var match = StrictLine.Match(trimmed);
            if (match.Success)
            {
                var min = int.Parse(match.Groups[1].Value);
                var sec = int.Parse(match.Groups[2].Value);
                var cs = int.Parse(match.Groups[3].Value); // 百分秒
                var text = match.Groups[4].Value.Trim();
                if (text.Length > 0)
                {
                    result.Add(new LyricLine
                    {
                        Time = TimeSpan.FromMilliseconds(min * 60_000 + sec * 1000 + cs * 10),
                        Text = text,
                        IsTimed = true,
                    });
                }
            }
            else
            {
                var clean = Regex.Replace(trimmed, @"\[By:.+\]", "").Trim();
                if (clean.Length > 0 && !clean.StartsWith('[') && !clean.EndsWith(']'))
                    result.Add(new LyricLine { Time = TimeSpan.Zero, Text = clean, IsTimed = false });
            }
        }
        return result;
    }

    /// <summary>调试用：把解析结果打成一行摘要（Diag 日志用）</summary>
    internal static string Describe(Lyrics lyrics)
    {
        if (lyrics.IsEmpty) return "empty";
        var sb = new StringBuilder();
        sb.Append(lyrics.Lines.Count).Append(" lines, word=").Append(lyrics.HasWordTiming);
        return sb.ToString();
    }
}
