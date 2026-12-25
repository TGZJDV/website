using System.IO;
using FamousMusic.Desktop.Services;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Windows.Foundation;

namespace FamousMusic.Desktop.Controls;

/// <summary>
/// 歌词渲染控件（逐行 + 逐字 + 译文）。
///
/// 动效与手机端（Android NowPlayingScreen.kt · KaraokeWordLine）保持一致：
///  * 当前逐字行：每个词独立渲染（双层文本：底色 + 主色），主色**按时间比例从左到右填充**；
///    正在唱的词平滑放大 1.0 → 1.12（easeOutBack 弹出 + easeOutCubic 回落），换词时回弹；
///  * 已唱完的词保持主色，未唱的词保持正文色；非当前行不缩放、不填充；
///  * 逐字行每个词独立换行、整行水平居中（WrapPanel）；
///  * 当前行自动居中滚动；用户滚轮/拖动后 4 秒恢复跟随；
///  * 译文显示在原文下方（更小、更淡），不参与计时；
///  * 末词结束时间：下一句 5 秒内用下一句开始，否则本行开始 +5 秒（同手机端 1.1.53）。
///  * 纯文本歌词（无时间轴）整段换行展示，不做同步。
/// </summary>
public sealed partial class LyricsView : UserControl
{
    /// <summary>一个词（逐字片段）的运行时视觉对象</summary>
    private sealed class WordCell
    {
        public required Grid Root { get; init; }
        public required TextBlock Base { get; init; }
        public required TextBlock Fill { get; init; }
        public required RectangleGeometry Clip { get; init; }
        public required ScaleTransform Scale { get; init; }
    }

    /// <summary>一行的运行时视觉对象</summary>
    private sealed class LineVisual
    {
        /// <summary>整行的容器（原文 + 可选的译文）</summary>
        public required StackPanel Root { get; init; }

        /// <summary>非逐字行的文本块（逐字行为 null）</summary>
        public TextBlock? Block { get; init; }
        /// <summary>逐行行的缩放变换（激活时 pop 动效）</summary>
        public ScaleTransform? BlockScale { get; init; }
        /// <summary>最近一次成为当前行的时刻（TickCount64，逐行动效用）</summary>
        public long ActiveSinceTicks { get; set; }

        /// <summary>逐字行的词容器（非逐字行为 null）</summary>
        public WrapPanel? Wrap { get; init; }

        public List<WordCell> Cells { get; } = new();
        public TextBlock? TranslationBlock { get; init; }
        public required LyricLine Line { get; init; }
        public bool IsActive { get; set; }
    }

    // 字体粗细：直接构造 Windows.UI.Text.FontWeight，避免不同命名空间下的 FontWeights 类歧义
    private static readonly Windows.UI.Text.FontWeight WeightNormal = new() { Weight = 400 };
    private static readonly Windows.UI.Text.FontWeight WeightMedium = new() { Weight = 500 };
    private static readonly Windows.UI.Text.FontWeight WeightSemiBold = new() { Weight = 600 };
    private static readonly Windows.UI.Text.FontWeight WeightBold = new() { Weight = 700 };

    private const double NormalFontSize = 16;
    private const double CurrentFontSize = 21;
    private const double PlainFontSize = 15;
    private const double TranslationFontSize = 14;
    private const double CurrentTranslationFontSize = 16;

    // 逐词动效参数（与手机端 KaraokeWordLine 完全一致的常量）
    private const double WordScaleAmount = 0.18;
    private const double WordPopInMs = 160;        // 进入该词的弹出时长
    private const double WordPopOutMs = 200;       // 该词唱完后的回落时长

    private static readonly TimeSpan ResumeDelay = TimeSpan.FromSeconds(4);

    private readonly List<LineVisual> _visuals = new();
    private readonly DispatcherQueue? _ui;
    private readonly DispatcherQueueTimer? _resumeTimer;
    private readonly DispatcherQueueTimer? _frameTimer;

    private Brush _primary;
    private Brush _text;
    private readonly SolidColorBrush _muted;

    private Lyrics _lyrics = new() { Lines = new List<LyricLine>(), Raw = "" };
    private int _currentIndex = -2;
    private bool _programmaticScroll;
    private bool _userScrolling;
    private DateTimeOffset _resumeAt;
    private bool _showTranslation = true;
    private string _paletteKey = "default";

    public LyricsView()
    {
        InitializeComponent();

        _ui = DispatcherQueue.GetForCurrentThread();
        _resumeTimer = _ui?.CreateTimer();
        if (_resumeTimer != null)
        {
            _resumeTimer.Interval = TimeSpan.FromMilliseconds(500);
            _resumeTimer.IsRepeating = true;
            _resumeTimer.Tick += (_, _) => ResumeFollowIfDue();
        }

        // 逐词动效需要帧级刷新（手机端是 60fps 的 draw 阶段读取位置）；
        // 桌面端用 16ms 的 DispatcherQueueTimer 驱动当前逐字行。
        _frameTimer = _ui?.CreateTimer();
        if (_frameTimer != null)
        {
            _frameTimer.Interval = TimeSpan.FromMilliseconds(16);
            _frameTimer.IsRepeating = true;
            _frameTimer.Tick += (_, _) => OnFrame();
            _frameTimer.Start();
        }

        _primary = LookupBrush("AppPrimaryBrush", Microsoft.UI.Colors.DodgerBlue);
        _text = LookupBrush("AppTextBrush", Microsoft.UI.Colors.WhiteSmoke);
        _muted = LookupBrush("AppMutedBrush", Microsoft.UI.Colors.Gray);

        // 恢复上次的歌词配色
        try
        {
            if (File.Exists(PaletteStorePath))
            {
                var saved = File.ReadAllText(PaletteStorePath).Trim();
                var p = Palettes.FirstOrDefault(x => x.Key == saved);
                if (p != null) { _paletteKey = p.Key; _primary = BuildPaletteBrush(p); }
                if (File.Exists(TranslationStorePath))
                    _showTranslation = File.ReadAllText(TranslationStorePath).Trim() != "0";
            }
        }
        catch { }
    }

    // ================= 歌词配色（含渐变色） =================

    /// <summary>一个歌词配色预设；From/To 相同 = 纯色，不同 = 线性渐变</summary>
    public sealed record LyricPalette(string Key, string Name, string From, string To);

    public static readonly LyricPalette[] Palettes =
    {
        new("default", "默认蓝", "#0EA5E9", "#0EA5E9"),
        new("grad-blue-violet", "渐变 · 蓝→紫", "#38BDF8", "#A78BFA"),
        new("grad-pink-orange", "渐变 · 粉→橙", "#F472B6", "#FB923C"),
        new("grad-cyan-green", "渐变 · 青→绿", "#22D3EE", "#34D399"),
        new("rose", "玫红", "#F43F5E", "#F43F5E"),
        new("gold", "金色", "#F59E0B", "#F59E0B"),
        new("mint", "薄荷", "#2DD4BF", "#2DD4BF"),
        new("grad-violet-pink", "渐变 · 紫→粉", "#8B5CF6", "#EC4899"),
        new("grad-orange-gold", "渐变 · 橙→金", "#FB923C", "#FACC15"),
        new("grad-blue-cyan", "渐变 · 蓝→青", "#3B82F6", "#22D3EE"),
        new("grad-emerald-lime", "渐变 · 绿→黄", "#10B981", "#A3E635"),
    };

    private static string PaletteStorePath =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "FamousMusic", "lyrics_palette.txt");
    private static string TranslationStorePath =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "FamousMusic", "lyrics_translation.txt");

    public string PaletteKey => _paletteKey;

    /// <summary>当前配色的两个色值（光谱 / 频谱取色用）</summary>
    public (Windows.UI.Color From, Windows.UI.Color To) CurrentPaletteColors()
    {
        var p = Palettes.FirstOrDefault(x => x.Key == _paletteKey) ?? Palettes[0];
        return (ParseHex(p.From), ParseHex(p.To));
    }

    /// <summary>当前歌词是否带译文（没有就不显示「译文」开关）</summary>
    public bool HasTranslation => _lyrics.Lines.Any(l => !string.IsNullOrWhiteSpace(l.Translation));

    private static Windows.UI.Color ParseHex(string hex)
    {
        var h = hex.TrimStart('#');
        return Windows.UI.Color.FromArgb(255,
            Convert.ToByte(h.Substring(0, 2), 16),
            Convert.ToByte(h.Substring(2, 2), 16),
            Convert.ToByte(h.Substring(4, 2), 16));
    }

    private static Brush BuildPaletteBrush(LyricPalette p)
    {
        if (string.Equals(p.From, p.To, StringComparison.OrdinalIgnoreCase))
            return new SolidColorBrush(ParseHex(p.From));
        var g = new LinearGradientBrush
        {
            StartPoint = new Point(0, 0),
            EndPoint = new Point(1, 0.35),
        };
        g.GradientStops.Add(new GradientStop { Color = ParseHex(p.From), Offset = 0 });
        g.GradientStops.Add(new GradientStop { Color = ParseHex(p.To), Offset = 1 });
        return g;
    }

    /// <summary>
    /// 整行共享一个渐变的取色：第 index / count 个词只取整条渐变里对应的那一段
    /// （[index/count, (index+1)/count]）。这样一行里的所有词拼起来就是一条连续渐变，
    /// 而不是每个词各自从头渐变。
    /// </summary>
    private Brush BrushForCell(int index, int count)
    {
        var p = Palettes.FirstOrDefault(x => x.Key == _paletteKey) ?? Palettes[0];
        var c0 = ParseHex(p.From);
        var c1 = ParseHex(p.To);
        if (string.Equals(p.From, p.To, StringComparison.OrdinalIgnoreCase)) return new SolidColorBrush(c0);
        Windows.UI.Color Lerp(Windows.UI.Color a, Windows.UI.Color b, double t) => Windows.UI.Color.FromArgb(255,
            (byte)(a.R + (b.R - a.R) * t), (byte)(a.G + (b.G - a.G) * t), (byte)(a.B + (b.B - a.B) * t));
        // 整行共享一条渐变：第 index/count 个词只取整条渐变的 [i/n, (i+1)/n] 色段（拼起来 = 一整条）
        var g = new LinearGradientBrush { StartPoint = new Point(0, 0), EndPoint = new Point(1, 1) };
        if (count <= 1)
        {
            g.GradientStops.Add(new GradientStop { Color = c0, Offset = 0 });
            g.GradientStops.Add(new GradientStop { Color = c1, Offset = 1 });
        }
        else
        {
            double t0 = (double)index / count, t1 = (double)(index + 1) / count;
            g.GradientStops.Add(new GradientStop { Color = Lerp(c0, c1, t0), Offset = 0 });
            g.GradientStops.Add(new GradientStop { Color = Lerp(c0, c1, t1), Offset = 1 });
        }
        return g;
    }

    /// <summary>把当前配色的「整行渐变」套到所有行上</summary>
    private void ApplyPaletteToAll()
    {
        foreach (var v in _visuals)
        {
            for (var i = 0; i < v.Cells.Count; i++)
                v.Cells[i].Fill.Foreground = BrushForCell(i, v.Cells.Count);
            if (v.Block != null && v.IsActive) v.Block.Foreground = _primary;
        }
    }
    /// <summary>切换歌词配色（含渐变色），立即生效并持久化</summary>
    public void ApplyPaletteKey(string key)
    {
        var p = Palettes.FirstOrDefault(x => x.Key == key);
        if (p == null) return;
        _paletteKey = p.Key;
        _primary = BuildPaletteBrush(p);
        ApplyPaletteToAll();
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(PaletteStorePath)!);
            File.WriteAllText(PaletteStorePath, p.Key);
        }
        catch { }
    }

    // ================= 译文显示开关 =================

    public bool ShowTranslation => _showTranslation;

    /// <summary>显示 / 隐藏译文（立即生效并持久化）；返回切换后的状态</summary>
    public bool ToggleTranslation()
    {
        _showTranslation = !_showTranslation;
        ApplyTranslationVisibility();
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(TranslationStorePath)!);
            File.WriteAllText(TranslationStorePath, _showTranslation ? "1" : "0");
        }
        catch { }
        return _showTranslation;
    }

    private void ApplyTranslationVisibility()
    {
        foreach (var v in _visuals)
        {
            if (v.TranslationBlock != null)
                v.TranslationBlock.Visibility = _showTranslation ? Visibility.Visible : Visibility.Collapsed;
        }
    }

    private static SolidColorBrush LookupBrush(string key, Windows.UI.Color fallback)
    {
        if (Application.Current?.Resources != null
            && Application.Current.Resources.TryGetValue(key, out var value)
            && value is SolidColorBrush brush)
        {
            return brush;
        }
        return new SolidColorBrush(fallback);
    }

    /// <summary>当前渲染的歌词文档</summary>
    public Lyrics CurrentLyrics => _lyrics;

    /// <summary>当前歌词是否含逐字行</summary>
    public bool HasWordTiming => _lyrics.HasWordTiming;

    /// <summary>当前高亮行下标（-1 = 还没到第一句）</summary>
    public int CurrentIndex => _currentIndex;

    /// <summary>设置歌词并重建视觉树。<paramref name="emptyHint"/> 在无歌词时显示。</summary>
    public void SetLyrics(Lyrics? lyrics, string emptyHint = "暂无歌词")
    {
        _lyrics = lyrics ?? new Lyrics { Lines = new List<LyricLine>(), Raw = "" };
        _currentIndex = -2;
        _userScrolling = false;
        _resumeTimer?.Stop();
        BuildVisuals(emptyHint);
    }

    /// <summary>只显示一句提示（加载中 / 加载失败 / 未在播放）</summary>
    public void ShowHint(string hint)
    {
        _lyrics = new Lyrics { Lines = new List<LyricLine>(), Raw = "" };
        _currentIndex = -2;
        BuildVisuals(hint);
    }

    private void BuildVisuals(string emptyHint)
    {
        LinesPanel.Children.Clear();
        _visuals.Clear();
        Scroller.ChangeView(null, 0, null, true);

        var timed = _lyrics.Lines.Where(l => l.IsTimed).ToList();
        var plain = _lyrics.Lines.FirstOrDefault(l => !l.IsTimed);

        if (timed.Count == 0 && plain == null)
        {
            EmptyText.Text = emptyHint;
            EmptyText.Visibility = Visibility.Visible;
            Scroller.Visibility = Visibility.Collapsed;
            return;
        }

        EmptyText.Visibility = Visibility.Collapsed;
        Scroller.Visibility = Visibility.Visible;

        // 纯文本歌词：整段换行展示（不做同步、不高亮）
        if (timed.Count == 0 && plain != null)
        {
            var block = new TextBlock
            {
                Text = plain.Text,
                TextWrapping = TextWrapping.Wrap,
                FontSize = PlainFontSize,
                Foreground = _text,
                Opacity = 0.92,
                LineHeight = 27,
                TextAlignment = TextAlignment.Left,
                HorizontalAlignment = HorizontalAlignment.Left,
            };
            LinesPanel.Children.Add(block);
            return;
        }

        foreach (var line in timed)
        {
            // 译文：显示在原文下面（更小、更淡）。融合歌词合并后 line.Translation 非空。
            TextBlock? translationBlock = null;
            if (!string.IsNullOrWhiteSpace(line.Translation))
            {
                translationBlock = new TextBlock
                {
                    Text = line.Translation,
                    TextWrapping = TextWrapping.Wrap,
                    MaxLines = 3,
                    TextTrimming = TextTrimming.None,
                    TextAlignment = TextAlignment.Center,
                    HorizontalAlignment = HorizontalAlignment.Stretch,
                    FontSize = TranslationFontSize,
                    Foreground = _text,
                    Opacity = 0.72,
                    Margin = new Thickness(0, 2, 0, 0),
                    Visibility = _showTranslation ? Visibility.Visible : Visibility.Collapsed,
                };
            }

            var root = new StackPanel
            {
                HorizontalAlignment = HorizontalAlignment.Stretch,
                Margin = new Thickness(0, 3, 0, 3),
            };

            TextBlock? block = null;
            ScaleTransform? blockScale = null;
            WrapPanel? wrap = null;
            var cells = new List<WordCell>();

            if (line.IsWordTimed)
            {
                // 逐字行：**每个词一个 Grid**（双层 TextBlock 叠放：底色 + 主色裁切填充）→
                // 这样每个词可以独立缩放（ScaleTransform）与独立填充（Clip 宽度）。
                wrap = new WrapPanel
                {
                    HorizontalAlignment = HorizontalAlignment.Stretch,
                    HorizontalSpacing = 0,
                    VerticalSpacing = 0,
                };

                foreach (var seg in line.Segments)
                {
                    var baseText = new TextBlock
                    {
                        Text = seg.Text,
                        Foreground = _text,
                        FontSize = NormalFontSize,
                        FontWeight = WeightNormal,
                    };
                    var fillText = new TextBlock
                    {
                        Text = seg.Text,
                        Foreground = _primary,
                        FontSize = NormalFontSize,
                        FontWeight = WeightNormal,
                        IsHitTestVisible = false,
                    };
                    var clip = new RectangleGeometry { Rect = new Rect(0, 0, 0, 0) };
                    fillText.Clip = clip;

                    var scale = new ScaleTransform { ScaleX = 1, ScaleY = 1 };
                    var cell = new Grid
                    {
                        RenderTransformOrigin = new Point(0.5, 0.5),
                        RenderTransform = scale,
                    };
                    // TextBlock 的 DesiredSize 会吃掉尾随空格 → 按片段是否以空白结尾补一个间隔，
                    // 否则会出现 "Lovingindanger" 这种词粘在一起的情况。
                    var endsWithSpace = seg.Text.Length > 0 && char.IsWhiteSpace(seg.Text[^1]);
                    cell.Margin = new Thickness(0, 0, endsWithSpace ? 6 : 2, 0);
                    cell.Children.Add(baseText);
                    cell.Children.Add(fillText);
                    wrap.Children.Add(cell);
                    cells.Add(new WordCell
                    {
                        Root = cell,
                        Base = baseText,
                        Fill = fillText,
                        Clip = clip,
                        Scale = scale,
                    });
                }
                root.Children.Add(wrap);
            }
            else
            {
                // 逐行（无逐字时间轴）：整行当成一个「大词」——
                // 底色层 + 主色层叠放，按行内时间比例从左到右裁切填充，并带轻弹入缩放。
                // 两个 TextBlock 都按文字实际宽度居中（MaxWidth 限宽换行），
                // 这样 Clip 的宽度 = 文字宽度，填充才跟文字对得上（居中铺满整列会偏）。
                var maxW = LinesPanel.ActualWidth > 100 ? Math.Max(200, LinesPanel.ActualWidth - 30) : 620;
                var baseText = new TextBlock
                {
                    Text = line.Text,
                    TextWrapping = TextWrapping.Wrap,
                    MaxLines = 2,
                    TextTrimming = TextTrimming.None,
                    TextAlignment = TextAlignment.Center,
                    HorizontalAlignment = HorizontalAlignment.Center,
                    MaxWidth = maxW,
                    FontSize = NormalFontSize,
                    Foreground = _text,
                };
                var fillText = new TextBlock
                {
                    Text = line.Text,
                    TextWrapping = TextWrapping.Wrap,
                    MaxLines = 2,
                    TextTrimming = TextTrimming.None,
                    TextAlignment = TextAlignment.Center,
                    HorizontalAlignment = HorizontalAlignment.Center,
                    MaxWidth = maxW,
                    FontSize = NormalFontSize,
                    Foreground = _primary,
                    IsHitTestVisible = false,
                };
                var clip = new RectangleGeometry { Rect = new Rect(0, 0, 0, 0) };
                fillText.Clip = clip;
                var scale = new ScaleTransform { ScaleX = 1, ScaleY = 1 };
                var cell = new Grid
                {
                    RenderTransformOrigin = new Point(0.5, 0.5),
                    RenderTransform = scale,
                    HorizontalAlignment = HorizontalAlignment.Center,
                };
                cell.Children.Add(baseText);
                cell.Children.Add(fillText);
                cells.Add(new WordCell
                {
                    Root = cell,
                    Base = baseText,
                    Fill = fillText,
                    Clip = clip,
                    Scale = scale,
                });
                root.Children.Add(cell);
            }

            if (translationBlock != null) root.Children.Add(translationBlock);

            var visual = new LineVisual
            {
                Root = root,
                Block = block,
                BlockScale = blockScale,
                Wrap = wrap,
                TranslationBlock = translationBlock,
                Line = line,
            };
            visual.Cells.AddRange(cells);

            ApplyLineStyle(visual, isCurrent: false); for (var ci = 0; ci < visual.Cells.Count; ci++) visual.Cells[ci].Fill.Foreground = BrushForCell(ci, visual.Cells.Count);
            LinesPanel.Children.Add(root);
            _visuals.Add(visual);
        }
    }

    /// <summary>
    /// 由播放进度驱动（页面 250ms 回调；逐字行另有 16ms 帧定时器）。
    /// </summary>
    public void UpdatePosition(TimeSpan position)
    {
        if (_visuals.Count == 0) return;
        ApplyPosition(position);
    }

    /// <summary>帧定时器：读取播放器实时位置，逐帧更新当前逐字行的填充与缩放</summary>
    private void OnFrame()
    {
        if (!IsLoaded || _visuals.Count == 0) return;
        TimeSpan pos;
        try { pos = PlayerService.Current.Position; }
        catch { return; }
        ApplyPosition(pos);
    }

    private int _dbgFrames;
    private void ApplyPosition(TimeSpan position)
    {
        var idx = _lyrics.IndexAt(position);
        if (idx != _currentIndex)
        {
            var old = _currentIndex;
            _currentIndex = idx;

            if (old >= 0 && old < _visuals.Count) ApplyLineStyle(_visuals[old], isCurrent: false);
            if (idx >= 0 && idx < _visuals.Count)
            {
                ApplyLineStyle(_visuals[idx], isCurrent: true);
                if (!_userScrolling) RequestCenterOn(idx);
            }
        }

        if (idx >= 0 && idx < _visuals.Count)
        {
            var v = _visuals[idx];
            if (v.Cells.Count > 0) UpdateKaraoke(v, position, LineEndFor(idx));
            else UpdateLineAnim(v);
        }
    }

    /// <summary>
    /// 一行「逐字填充」的结束时间（与手机端 1.1.53 同步的规则）：
    ///   下一句在 5 秒内 → 用下一句的开始时间；
    ///   下一句超过 5 秒（间奏 / 结尾）→ 本行开始 +5 秒。
    /// </summary>
    private TimeSpan LineEndFor(int idx)
    {
        var line = _lyrics.Lines[idx];
        var limit = line.Time + TimeSpan.FromSeconds(5);
        if (idx + 1 < _lyrics.Lines.Count)
        {
            var next = _lyrics.Lines[idx + 1];
            if (next.IsTimed && next.Time > line.Time && next.Time < limit) limit = next.Time;
        }
        return limit;
    }

    // ---------------- 逐词卡拉OK动效（对齐手机端 KaraokeWordLine） ----------------

    /// <summary>easeOutBack：先冲过头再回弹（q 弹的关键，c1=1.70158）</summary>
    private static float EaseOutBack(float t)
    {
        if (t <= 0f) return 0f;
        if (t >= 1f) return 1f;
        const float c1 = 1.70158f;
        const float c3 = c1 + 1f;
        var p = t - 1f;
        return 1f + c3 * p * p * p + c1 * p * p;
    }

    /// <summary>easeOutCubic：平滑回落</summary>
    private static float EaseOutCubic(float t)
    {
        if (t <= 0f) return 0f;
        if (t >= 1f) return 1f;
        var p = 1f - t;
        return 1f - p * p * p;
    }

    private void UpdateKaraoke(LineVisual visual, TimeSpan position, TimeSpan lineEnd)
    {
        // 逐行行：整行作为一个整体 —— 按「行开始 → 行结束」比例填充，进入时轻 pop
        if (!visual.Line.IsWordTimed)
        {
            if (visual.Cells.Count == 0) return;
            var cell = visual.Cells[0];
            var s0 = visual.Line.Time.TotalMilliseconds;
            var e0 = lineEnd.TotalMilliseconds;
            var frac = e0 <= s0
                ? (position.TotalMilliseconds >= s0 ? 1.0 : 0.0)
                : Math.Clamp((position.TotalMilliseconds - s0) / (e0 - s0), 0.0, 1.0);
            // 轻弹入：进入该行后的前 300ms 缩放 0.955 → 1（easeOutBack 轻微过冲 +2%）
            var t = (float)Math.Clamp((position.TotalMilliseconds - s0) / 300.0, 0.0, 1.0);
            var sc = 0.955f + 0.045f * EaseOutBack(t);
            if (Math.Abs(cell.Scale.ScaleX - sc) > 0.0005)
            {
                cell.Scale.ScaleX = sc;
                cell.Scale.ScaleY = sc;
            }
            var w0 = cell.Root.ActualWidth;
            var h0 = cell.Root.ActualHeight;
            if (w0 <= 0 || h0 <= 0) return;
            var cw = w0 * frac;
            var r0 = cell.Clip.Rect;
            if (Math.Abs(r0.Width - cw) > 0.01 || Math.Abs(r0.Height - h0) > 0.01)
                cell.Clip.Rect = new Rect(0, 0, cw, h0);
            return;
        }

        var words = visual.Line.Segments;
        var posMs = position.TotalMilliseconds;
        var lineEndMs = lineEnd.TotalMilliseconds;

        for (var i = 0; i < visual.Cells.Count && i < words.Count; i++)
        {
            var cell = visual.Cells[i];
            var startMs = words[i].Time.TotalMilliseconds;
            // 最后一个词的结束 = 行结束时间（下一行开始 / 本行+5s），不再是一到就算唱完
            var endMs = i + 1 < words.Count ? words[i + 1].Time.TotalMilliseconds : lineEndMs;

            // ① 词内填充进度：按时间比例从左到右
            var fraction = endMs <= startMs
                ? (posMs >= startMs ? 1.0 : 0.0)
                : Math.Clamp((posMs - startMs) / (endMs - startMs), 0.0, 1.0);

            // ② 正在唱的词放大：进入该词 easeOutBack 弹出，唱完 easeOutCubic 回落
            var into = (float)Math.Clamp((posMs - startMs) / WordPopInMs, 0.0, 1.0);
            var leave = (float)Math.Clamp((posMs - endMs) / WordPopOutMs, 0.0, 1.0);
            var pop = EaseOutBack(into) * (1f - EaseOutCubic(leave));
            var scale = 1f + (float)WordScaleAmount * pop;

            if (Math.Abs(cell.Scale.ScaleX - scale) > 0.0005)
            {
                cell.Scale.ScaleX = scale;
                cell.Scale.ScaleY = scale;
            }

            // ③ 主色层按 fraction 裁切（词内填充）
            var w = cell.Root.ActualWidth;
            var h = cell.Root.ActualHeight;
            if (w <= 0 || h <= 0)
            {
                // 刚切换行、字体变化尚未重新布局：等下一帧
                continue;
            }
            var clipW = w * fraction;
            var rect = cell.Clip.Rect;
            if (Math.Abs(rect.Width - clipW) > 0.01 || Math.Abs(rect.Height - h) > 0.01)
                cell.Clip.Rect = new Rect(0, 0, clipW, h);
        }
    }

    /// <summary>
    /// 逐行（非逐字）行的动效：成为当前行时 easeOutBack 弹入（0.94→1，轻微过冲）+ 透明度渐显。
    /// 与逐字行的卡拉OK动效对应 —— 没有逐字时间轴时，整行作为一个整体做入场动画。
    /// </summary>
    private void UpdateLineAnim(LineVisual visual)
    {
        if (visual.Block == null || visual.BlockScale == null) return;
        var elapsed = (Environment.TickCount64 - visual.ActiveSinceTicks) / 1000.0; // ms
        var t = (float)Math.Clamp(elapsed / 300.0, 0.0, 1.0);
        var pop = easeOutBackLocal(t); // 0 → 1（带过冲）
        var scale = 0.94f + 0.06f * pop;   // 0.94 → 1.0（过冲时略 >1）
        if (Math.Abs(visual.BlockScale.ScaleX - scale) > 0.0005)
        {
            visual.BlockScale.ScaleX = scale;
            visual.BlockScale.ScaleY = scale;
        }
        var op = 0.45 + 0.55 * Math.Min(1.0, elapsed / 220.0);
        if (Math.Abs(visual.Block.Opacity - op) > 0.01) visual.Block.Opacity = op;
    }

    private static float easeOutBackLocal(float t)
    {
        if (t <= 0f) return 0f;
        if (t >= 1f) return 1f;
        const float c1 = 1.70158f;
        const float c3 = c1 + 1f;
        var p = t - 1f;
        return 1f + c3 * p * p * p + c1 * p * p;
    }
    // ---------------- 行样式 ----------------

    private void ApplyLineStyle(LineVisual visual, bool isCurrent)
    {
        visual.IsActive = isCurrent;
        if (isCurrent) visual.ActiveSinceTicks = Environment.TickCount64;

        if (visual.Cells.Count > 0)
        {
            var fs = isCurrent ? CurrentFontSize : NormalFontSize;
            var weight = isCurrent ? (visual.Line.IsWordTimed ? WeightBold : WeightSemiBold) : WeightNormal;
            foreach (var c in visual.Cells)
            {
                c.Base.FontSize = fs;
                c.Fill.FontSize = fs;
                c.Base.FontWeight = weight;
                c.Fill.FontWeight = weight;
                c.Root.Opacity = isCurrent ? 1.0 : 0.32;
                if (!isCurrent)
                {
                    // 非当前行：不缩放、不填充
                    c.Scale.ScaleX = 1;
                    c.Scale.ScaleY = 1;
                    c.Clip.Rect = new Rect(0, 0, 0, 0);
                }
            }
        }
        else if (visual.Block != null)
        {
            visual.Block.FontSize = isCurrent ? CurrentFontSize : NormalFontSize;
            visual.Block.FontWeight = isCurrent ? WeightSemiBold : WeightNormal;
            visual.Block.Opacity = isCurrent ? 1.0 : 0.45;
            visual.Block.Foreground = isCurrent ? _primary : _text;
        }

        if (visual.TranslationBlock != null)
        {
            visual.TranslationBlock.FontSize = isCurrent ? CurrentTranslationFontSize : TranslationFontSize;
            visual.TranslationBlock.FontWeight = isCurrent ? WeightMedium : WeightNormal;
            visual.TranslationBlock.Opacity = isCurrent ? 0.95 : 0.5;
        }
    }

    // ---------------- 自动居中滚动 ----------------

    private void RequestCenterOn(int index)
    {
        // 等一次布局（当前行字号刚变过），再算滚动位置
        _ui?.TryEnqueue(() => CenterOn(index));
    }

    private void CenterOn(int index)
    {
        if (index < 0 || index >= _visuals.Count) return;
        var block = _visuals[index].Root;
        try
        {
            var pos = block.TransformToVisual(LinesPanel).TransformPoint(new Windows.Foundation.Point(0, 0));
            var viewport = Scroller.ViewportHeight > 0 ? Scroller.ViewportHeight : Scroller.ActualHeight;
            if (viewport <= 0) return;
            var target = pos.Y + block.ActualHeight / 2 - viewport / 2;
            if (target < 0) target = 0;
            _programmaticScroll = true;
            Scroller.ChangeView(null, target, null, false);
        }
        catch (Exception ex)
        {
            Diag.Log("LyricsView.CenterOn 失败: " + ex.Message);
        }
    }

    private void Scroller_ViewChanged(object sender, ScrollViewerViewChangedEventArgs e)
    {
        if (_programmaticScroll)
        {
            if (!e.IsIntermediate) _programmaticScroll = false;
            return;
        }

        // 用户手动滚动：暂停跟随，4 秒后恢复
        _userScrolling = true;
        _resumeAt = DateTimeOffset.Now.Add(ResumeDelay);
        _resumeTimer?.Start();
    }

    private void ResumeFollowIfDue()
    {
        if (!_userScrolling)
        {
            _resumeTimer?.Stop();
            return;
        }
        if (DateTimeOffset.Now < _resumeAt) return;

        _userScrolling = false;
        _resumeTimer?.Stop();
        if (_currentIndex >= 0) CenterOn(_currentIndex);
    }
}
