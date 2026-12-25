using FamousMusic.Desktop.Services;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Documents;
using Microsoft.UI.Xaml.Media;

namespace FamousMusic.Desktop.Controls;

/// <summary>
/// 歌词渲染控件（逐行 + 逐字）。
///
/// 设计要点（对照 docs/client-contracts.md 1.1）：
///  * <see cref="LyricLine.IsWordTimed"/> 的行用 <see cref="Run"/> 逐片段上色：
///    已唱完的片段主色（#0EA5E9）、当前片段加粗、未唱的保持正文色。
///  * 逐行行按行高亮：当前行字号放大 + 主色，上下行半透明。
///  * 当前行自动居中滚动；用户滚轮/拖动后 4 秒恢复跟随。
///  * 长行 <c>MaxLines=2 + TextTrimming=None</c>：两行内换行，超出裁切、不显示省略号。
///  * 纯文本歌词（无时间轴）整段换行展示，不做同步。
/// </summary>
public sealed partial class LyricsView : UserControl
{
    /// <summary>一行的运行时视觉对象</summary>
    private sealed class LineVisual
    {
        public required TextBlock Block { get; init; }
        public required LyricLine Line { get; init; }
        public List<Run> Runs { get; } = new();
        /// <summary>上一次高亮的片段下标（-2 = 尚未应用，-1 = 行还没开始唱）</summary>
        public int LastSegment { get; set; } = -2;
    }

    // 字体粗细：直接构造 Windows.UI.Text.FontWeight，避免不同命名空间下的 FontWeights 类歧义
    private static readonly Windows.UI.Text.FontWeight WeightNormal = new() { Weight = 400 };
    private static readonly Windows.UI.Text.FontWeight WeightMedium = new() { Weight = 500 };
    private static readonly Windows.UI.Text.FontWeight WeightSemiBold = new() { Weight = 600 };
    private static readonly Windows.UI.Text.FontWeight WeightBold = new() { Weight = 700 };

    private const double NormalFontSize = 16;
    private const double CurrentFontSize = 21;
    private const double PlainFontSize = 15;

    private static readonly TimeSpan ResumeDelay = TimeSpan.FromSeconds(4);

    private readonly List<LineVisual> _visuals = new();
    private readonly DispatcherQueue? _ui;
    private readonly DispatcherQueueTimer? _resumeTimer;

    private readonly SolidColorBrush _primary;
    private readonly SolidColorBrush _text;
    private readonly SolidColorBrush _muted;

    private Lyrics _lyrics = new() { Lines = new List<LyricLine>(), Raw = "" };
    private int _currentIndex = -2;
    private bool _programmaticScroll;
    private bool _userScrolling;
    private DateTimeOffset _resumeAt;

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

        _primary = LookupBrush("AppPrimaryBrush", Microsoft.UI.Colors.DodgerBlue);
        _text = LookupBrush("AppTextBrush", Microsoft.UI.Colors.WhiteSmoke);
        _muted = LookupBrush("AppMutedBrush", Microsoft.UI.Colors.Gray);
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
            var block = new TextBlock
            {
                TextWrapping = TextWrapping.Wrap,
                MaxLines = 2,
                // 超过两行直接裁切，不要省略号（手机端也是两行内换行）
                TextTrimming = TextTrimming.None,
                TextAlignment = TextAlignment.Left,
                HorizontalAlignment = HorizontalAlignment.Left,
                FontSize = NormalFontSize,
                Foreground = _text,
            };

            var visual = new LineVisual { Block = block, Line = line };

            if (line.IsWordTimed)
            {
                // 逐字行：每个片段一个 Run，后续按播放进度改颜色/粗细
                foreach (var seg in line.Segments)
                {
                    var run = new Run { Text = seg.Text, Foreground = _text, FontWeight = WeightNormal };
                    block.Inlines.Add(run);
                    visual.Runs.Add(run);
                }
            }
            else
            {
                block.Text = line.Text;
            }

            ApplyLineStyle(visual, isCurrent: false);
            LinesPanel.Children.Add(block);
            _visuals.Add(visual);
        }
    }

    /// <summary>
    /// 由播放进度驱动：找当前行 → 换高亮 / 逐字上色 / 自动居中滚动。
    /// 由页面在 PlayerService.PositionChanged 里调用（250ms 一次）。
    /// </summary>
    public void UpdatePosition(TimeSpan position)
    {
        if (_visuals.Count == 0) return;

        var idx = _lyrics.IndexAt(position);
        if (idx != _currentIndex)
        {
            var old = _currentIndex;
            _currentIndex = idx;

            if (old >= 0 && old < _visuals.Count) ApplyLineStyle(_visuals[old], isCurrent: false);
            if (idx >= 0 && idx < _visuals.Count)
            {
                var visual = _visuals[idx];
                ApplyLineStyle(visual, isCurrent: true);
                ApplyWordColors(visual, position, LineEndFor(idx), force: true);
                if (!_userScrolling) RequestCenterOn(idx);
            }
        }
        else if (idx >= 0 && idx < _visuals.Count)
        {
            ApplyWordColors(_visuals[idx], position, LineEndFor(idx), force: false);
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

    // ---------------- 行样式 / 逐字样式 ----------------

    private void ApplyLineStyle(LineVisual visual, bool isCurrent)
    {
        visual.Block.FontSize = isCurrent ? CurrentFontSize : NormalFontSize;
        visual.Block.FontWeight = isCurrent ? WeightSemiBold : WeightNormal;
        visual.Block.Opacity = isCurrent ? 1.0 : 0.45;

        if (visual.Runs.Count > 0)
        {
            // 逐字行：非当前行统一回正文色；当前行交给 ApplyWordColors
            if (!isCurrent)
            {
                foreach (var run in visual.Runs)
                {
                    run.Foreground = _text;
                    run.FontWeight = WeightNormal;
                }
                visual.LastSegment = -2;
            }
            return;
        }

        visual.Block.Foreground = isCurrent ? _primary : _text;
    }

    private void ApplyWordColors(LineVisual visual, TimeSpan position, TimeSpan lineEnd, bool force)
    {
        if (visual.Runs.Count == 0) return;

        // 到达该行结束时间 → 全部片段视为「已唱完」（主色、不加粗），不再把最后一个词一直当"当前词"
        var finished = position >= lineEnd;
        var current = finished ? visual.Runs.Count : visual.Line.SegmentIndexAt(position);
        if (!force && current == visual.LastSegment) return;
        visual.LastSegment = current;

        for (var i = 0; i < visual.Runs.Count && i < visual.Line.Segments.Count; i++)
        {
            var run = visual.Runs[i];
            if (i < current)
            {
                // 已唱完：主色
                run.Foreground = _primary;
                run.FontWeight = WeightMedium;
            }
            else if (i == current)
            {
                // 当前片段：主色 + 加粗
                run.Foreground = _primary;
                run.FontWeight = WeightBold;
            }
            else
            {
                // 还没唱：正文色
                run.Foreground = _text;
                run.FontWeight = WeightNormal;
            }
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
        var block = _visuals[index].Block;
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
