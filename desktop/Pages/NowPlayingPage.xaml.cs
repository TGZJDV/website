using System.Collections.ObjectModel;
using FamousMusic.Desktop.Data;
using FamousMusic.Desktop.Services;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;

namespace FamousMusic.Desktop.Pages;

/// <summary>
/// 播放页（桌面版「正在播放」）：大封面 + 播放控制 + 歌词（逐行 / 逐字）+ 歌词来源切换
/// + 睡眠定时器。
///
/// 歌词区完全由 <see cref="Controls.LyricsView"/> 渲染，本页只负责：
///   * 跟随 PlayerService 的切歌 / 播放状态 / 进度事件刷新界面
///   * 拉歌词（LyricsService 带缓存）与歌词候选（GET /songs/:id/lyric-candidates）
///   * 预览态与管理员保存（POST /admin/songs/:id/lyric）
///   * 睡眠定时器（SleepTimerService）的交互与剩余时间显示
/// </summary>
public sealed partial class NowPlayingPage : PageBase
{
    private readonly ObservableCollection<LyricCandidateVm> _candidates = new();

    private bool _wired;
    private bool _userSeeking;
    /// <summary>seek 刚提交后的短暂保护期（防止旧位置的回调把滑块弹回去）</summary>
    private DateTime _seekHoldUntil;
    /// <summary>当前 LyricsArea 显示的歌词属于哪首歌（防切歌后上一首的歌词残留）</summary>
    private int _lyricsSongId = -1;
    private bool _savingLyric;
    private bool _candidatesLoading;
    private int _candidatesSongId = -1;

    /// <summary>当前预览中的候选（null = 正在看服务器上的歌词）</summary>
    private LyricCandidateVm? _preview;

    private int _lyricLoadToken;

    public NowPlayingPage()
    {
        InitializeComponent();
        CandidateList.ItemsSource = _candidates;
        HookSeekSlider();
    }

    private bool IsAdmin => Session.User?.IsAdmin == 1;

    // ================= 生命周期 =================

    public override void OnNavigatedTo()
    {
        Wire();
        RenderSong(Player.CurrentSong);
        UpdateLoopIcon();
        UpdateSleepUi();
        _ = LoadLyricsForCurrentAsync();
    }

    public override void OnNavigatedFrom() => Unwire();

    private void Wire()
    {
        if (_wired) return;
        _wired = true;
        Player.TrackChanged += OnTrackChanged;
        Player.PlayingChanged += OnPlayingChanged;
        Player.PositionChanged += OnPositionChanged;
        SleepTimerService.Current.Changed += UpdateSleepUi;
        SleepTimerService.Current.Fired += OnSleepFired;
    }

    private void Unwire()
    {
        if (!_wired) return;
        _wired = false;
        Player.TrackChanged -= OnTrackChanged;
        Player.PlayingChanged -= OnPlayingChanged;
        Player.PositionChanged -= OnPositionChanged;
        SleepTimerService.Current.Changed -= UpdateSleepUi;
        SleepTimerService.Current.Fired -= OnSleepFired;
    }

    // ================= 播放器事件 =================

    private void OnTrackChanged(Song song)
    {
        RenderSong(song);
        _ = LoadLyricsForCurrentAsync();
    }

    private void OnPlayingChanged(bool playing)
    {
        PlayPauseIcon.Glyph = playing ? "\uE769" : "\uE768";
    }

    private void OnPositionChanged(TimeSpan position, TimeSpan total)
    {
        if (!_userSeeking && DateTime.UtcNow >= _seekHoldUntil && total > TimeSpan.Zero)
            SeekSlider.Value = Math.Clamp(position.TotalMilliseconds / total.TotalMilliseconds * 1000.0, 0, 1000);
        PositionText.Text = Format.Clock(position);
        if (total > TimeSpan.Zero) DurationText.Text = Format.Clock(total);
        // 只让「属于当前歌」的歌词跟随进度（切歌瞬间不拿旧歌词跑位置）
        if (_lyricsSongId == (Player.CurrentSong?.Id ?? -1)) LyricsArea.UpdatePosition(position);
    }

    // ================= 歌曲信息 =================

    private void RenderSong(Song? song)
    {
        if (song == null)
        {
            SongTitleText.Text = "未在播放";
            SongArtistText.Text = "从发现 / 搜索页选一首开始";
            GenreText.Text = "—";
            CoverImage.Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent);
            DurationText.Text = "0:00";
            PositionText.Text = "0:00";
            SeekSlider.Value = 0;
            LyricMetaText.Text = "";
            _candidatesSongId = -1;
            _candidates.Clear();
            CloseCandidatePanel();
            ExitPreviewUi();
            return;
        }

        SongTitleText.Text = song.Title;
        SongArtistText.Text = song.DisplayArtist;
        GenreText.Text = string.IsNullOrWhiteSpace(song.Genre) ? "其他" : song.Genre;
        DurationText.Text = Format.Duration(song.Duration);

        var brush = CoverBrushes.ForSong(song, 600);
        CoverImage.Background = brush ?? new SolidColorBrush(Microsoft.UI.Colors.Transparent);

        if (song.Id != _candidatesSongId)
        {
            _candidates.Clear();
            _candidatesSongId = -1;
            CandidateStatusText.Text = "";
            CloseCandidatePanel();
        }
    }

    // ================= 歌词加载 =================

    private Task LoadLyricsForCurrentAsync() => LoadLyricsAsync(Player.CurrentSong);

    private async Task LoadLyricsAsync(Song? song)
    {
        var token = ++_lyricLoadToken;
        ExitPreviewUi();

        if (song == null)
        {
            _lyricsSongId = -1;
            LyricsArea.ShowHint("未在播放");
            LyricMetaText.Text = "";
            return;
        }

        _lyricsSongId = song.Id;

        // ① 先拿「内存 / 磁盘」缓存：有就立刻铺上（秒开，离线也能看），不再闪"暂无歌词"
        var cached = LyricsService.TryGetCached(song.Id);
        if (cached != null)
        {
            LyricsArea.SetLyrics(cached, "这首歌还没有歌词");
            LyricsArea.UpdatePosition(Player.Position);
            LyricMetaText.Text = cached.IsEmpty
                ? "无歌词"
                : $"{cached.Lines.Count(l => l.IsTimed)} 行" + (cached.HasWordTiming ? " · 逐字" : "");
        }
        else
        {
            LyricsArea.ShowHint("歌词加载中…");
            LyricMetaText.Text = "加载中…";
        }

        try
        {
            var lyrics = await LyricsService.GetAsync(song.Id);
            // ② 竞态保护：回来时如果已经切到别的歌，直接丢弃（否则会显示成另一首）
            if (token != _lyricLoadToken || Player.CurrentSong?.Id != song.Id) return;

            LyricsArea.SetLyrics(lyrics, "这首歌还没有歌词");
            LyricsArea.UpdatePosition(Player.Position);
            LyricMetaText.Text = lyrics.IsEmpty
                ? "无歌词"
                : $"{lyrics.Lines.Count(l => l.IsTimed)} 行" + (lyrics.HasWordTiming ? " · 逐字" : "");
        }
        catch (Exception ex)
        {
            if (token != _lyricLoadToken || Player.CurrentSong?.Id != song.Id) return;
            // 有缓存时不要用报错盖掉已显示的内容（离线也能看）
            if (cached == null)
            {
                LyricsArea.ShowHint("歌词加载失败：" + DescribeError(ex));
                LyricMetaText.Text = "";
            }
        }
    }

    // ================= 歌词来源面板 =================

    private void LyricSourceButton_Click(object sender, RoutedEventArgs e)
    {
        if (CandidatePanel.Visibility == Visibility.Visible)
        {
            CloseCandidatePanel();
            return;
        }

        CandidatePanel.Visibility = Visibility.Visible;
        if (_candidatesSongId != (Player.CurrentSong?.Id ?? -1) || _candidates.Count == 0)
            _ = LoadCandidatesAsync();
    }

    private void CloseCandidatePanel()
    {
        CandidatePanel.Visibility = Visibility.Collapsed;
        CandidateLoadingPanel.Visibility = Visibility.Collapsed;
    }

    private void CloseCandidatePanelButton_Click(object sender, RoutedEventArgs e) => CloseCandidatePanel();

    private void RefreshCandidatesButton_Click(object sender, RoutedEventArgs e) => _ = LoadCandidatesAsync();

    private async Task LoadCandidatesAsync()
    {
        var song = Player.CurrentSong;
        if (song == null)
        {
            CandidateStatusText.Text = "没有正在播放的歌曲";
            return;
        }

        if (!Session.IsLoggedIn)
        {
            _candidates.Clear();
            CandidateStatusText.Text = "登录后才能切换歌词来源（歌词预览需要登录）";
            return;
        }

        if (_candidatesLoading) return;
        _candidatesLoading = true;
        _candidates.Clear();
        CandidateStatusText.Text = "";
        CandidateLoadingPanel.Visibility = Visibility.Visible;
        CandidatePanel.Visibility = Visibility.Visible;

        try
        {
            var res = await Session.Api.LyricCandidatesAsync(song.Id);
            _candidatesSongId = song.Id;

            _candidates.Clear();
            foreach (var dto in res.Candidates)
                _candidates.Add(new LyricCandidateVm(dto));

            CandidateStatusText.Text = _candidates.Count == 0
                ? "没有找到可切换的歌词来源"
                : $"共 {_candidates.Count} 个来源 · 点一条即可预览（不会修改服务器）";
        }
        catch (ApiException ex) when (ex.Status == 401)
        {
            CandidateStatusText.Text = "登录状态已失效，请重新登录";
        }
        catch (Exception ex)
        {
            CandidateStatusText.Text = "获取歌词来源失败：" + DescribeError(ex);
        }
        finally
        {
            _candidatesLoading = false;
            CandidateLoadingPanel.Visibility = Visibility.Collapsed;
        }
    }

    private void CandidateList_ItemClick(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is not LyricCandidateVm vm) return;

        _preview = vm;
        var lyrics = LyricsService.Parse(vm.Dto.Lrc);
        LyricsArea.SetLyrics(lyrics, "该候选没有歌词内容");
        LyricsArea.UpdatePosition(Player.Position);

        CloseCandidatePanel();
        PreviewBanner.Visibility = Visibility.Visible;
        PreviewText.Text = $"预览中：{vm.SourceBadge} · {vm.Title}（{(vm.IsWord ? "逐字" : "逐行")}）";
        PreviewSaveButton.Visibility = IsAdmin ? Visibility.Visible : Visibility.Collapsed;

        LyricMetaText.Text = lyrics.IsEmpty
            ? "该候选没有歌词"
            : $"{lyrics.Lines.Count(l => l.IsTimed)} 行 · {(vm.IsWord ? "逐字" : "逐行")} · 预览中";
    }

    private void ExitPreviewUi()
    {
        _preview = null;
        PreviewBanner.Visibility = Visibility.Collapsed;
        PreviewSaveButton.Visibility = Visibility.Collapsed;
    }

    private void ExitPreviewButton_Click(object sender, RoutedEventArgs e)
    {
        ExitPreviewUi();
        _ = LoadLyricsAsync(Player.CurrentSong);
    }

    private async void SaveLyricButton_Click(object sender, RoutedEventArgs e)
    {
        if (_savingLyric) return;
        var song = Player.CurrentSong;
        if (song == null)
        {
            ShowInfo(Info, "没有正在播放的歌曲");
            return;
        }
        if (_preview == null)
        {
            ShowInfo(Info, "请先选择一个歌词来源预览后再保存");
            return;
        }
        if (!IsAdmin)
        {
            ShowInfo(Info, "只有管理员可以保存歌词到服务器");
            return;
        }
        if (string.IsNullOrWhiteSpace(_preview.Dto.Lrc))
        {
            ShowInfo(Info, "该候选没有歌词内容，不能保存");
            return;
        }

        _savingLyric = true;
        Info.IsOpen = false;
        var originalContent = PreviewSaveButton.Content;
        PreviewSaveButton.Content = "保存中…";
        PreviewSaveButton.IsEnabled = false;

        try
        {
            await Session.Api.AdminSaveLyricAsync(song.Id, _preview.Dto.Lrc);
            LyricsService.ClearCache();
            ShowInfo(Info, "歌词已保存到服务器", "成功");
            // 保存后当前使用歌词变了，候选列表需要重新拉
            _candidatesSongId = -1;
            await LoadLyricsAsync(song);
        }
        catch (Exception ex)
        {
            ShowError(Info, DescribeError(ex));
        }
        finally
        {
            _savingLyric = false;
            PreviewSaveButton.Content = originalContent;
            PreviewSaveButton.IsEnabled = true;
        }
    }

    // ================= 播放控制 =================

    private void PlayPauseButton_Click(object sender, RoutedEventArgs e) => Player.TogglePlay();

    private void PreviousButton_Click(object sender, RoutedEventArgs e) => Player.Previous();

    private void NextButton_Click(object sender, RoutedEventArgs e) => Player.Next();

    private void LoopButton_Click(object sender, RoutedEventArgs e)
    {
        Player.CycleLoopMode();
        UpdateLoopIcon();
    }

    private void UpdateLoopIcon()
    {
        LoopIcon.Glyph = Player.LoopGlyph;
        ToolTipService.SetToolTip(LoopButton, Player.LoopTip);
        LoopIcon.Foreground = Player.LoopMode == LoopMode.List
            ? (Brush)Application.Current.Resources["AppMutedBrush"]
            : (Brush)Application.Current.Resources["AppPrimaryBrush"];
    }

    /// <summary>
    /// 修「进度条拖不动」：Slider 的 Thumb 会把 PointerPressed 标 Handled，
    /// 且拖动中捕获指针会触发 PointerCaptureLost；处理见 <see cref="SeekSliderHook"/>。
    /// </summary>
    private void HookSeekSlider()
    {
        SeekSliderHook.Attach(SeekSlider, () => _userSeeking = true, EndSeek);
    }
    private void EndSeek()
    {
        if (!_userSeeking) return;
        _userSeeking = false;
        _seekHoldUntil = DateTime.UtcNow.AddMilliseconds(700);
        Player.SeekToFraction(SeekSlider.Value / 1000.0);
    }

    // 下面三个 XAML 事件保留为空实现：真正捕获由 HookSeekSlider 负责
    private void SeekSlider_PointerPressed(object sender, PointerRoutedEventArgs e) { }

    private void SeekSlider_PointerReleased(object sender, PointerRoutedEventArgs e) { }

    private void SeekSlider_PointerCaptureLost(object sender, PointerRoutedEventArgs e) { }

    private void SeekSlider_ValueChanged(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
    {
        if (_userSeeking) Player.SeekToFraction(e.NewValue / 1000.0);
    }

    // ================= 睡眠定时器 =================

    private void SleepButton_Click(object sender, RoutedEventArgs e)
    {
        SleepPanel.Visibility = SleepPanel.Visibility == Visibility.Visible
            ? Visibility.Collapsed
            : Visibility.Visible;
    }

    private void SleepMinutesButton_Click(object sender, RoutedEventArgs e)
    {
        if (sender is Button { Tag: string tag } && int.TryParse(tag, out var minutes))
        {
            SleepTimerService.Current.StartMinutes(minutes);
            SleepPanel.Visibility = Visibility.Collapsed;
            ShowInfo(Info, $"将在 {minutes} 分钟后暂停播放", "睡眠定时");
        }
    }

    private void SleepEndOfTrackButton_Click(object sender, RoutedEventArgs e)
    {
        SleepTimerService.Current.StartEndOfTrack();
        SleepPanel.Visibility = Visibility.Collapsed;
        ShowInfo(Info, "播完当前曲目后暂停播放", "睡眠定时");
    }

    private void SleepCancelButton_Click(object sender, RoutedEventArgs e)
    {
        SleepTimerService.Current.Cancel();
        ShowInfo(Info, "睡眠定时已取消");
    }

    private void UpdateSleepUi()
    {
        var timer = SleepTimerService.Current;
        switch (timer.Mode)
        {
            case SleepTimerMode.Countdown:
                SleepStatusRow.Visibility = Visibility.Visible;
                SleepStatusText.Text = $"⏳ 还剩 {timer.RemainingText}";
                break;
            case SleepTimerMode.EndOfTrack:
                SleepStatusRow.Visibility = Visibility.Visible;
                SleepStatusText.Text = "⏳ 播完当前曲目后停止";
                break;
            default:
                SleepStatusRow.Visibility = Visibility.Collapsed;
                SleepStatusText.Text = "";
                break;
        }
    }

    private void OnSleepFired()
    {
        UpdateSleepUi();
        ShowInfo(Info, "睡眠定时已生效，播放已暂停", "睡眠定时");
    }
}
