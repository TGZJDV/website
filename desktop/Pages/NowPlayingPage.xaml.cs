using System.Collections.ObjectModel;
using System.Runtime.InteropServices.WindowsRuntime;
using FamousMusic.Desktop.Controls;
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
    /// <summary>当前 LyricsArea 显示的歌词属于哪首歌（防切歌后上一首的歌词残留）</summary>
    private int _lyricsSongId = -1;
    private bool _savingLyric;
    private bool _candidatesLoading;
    private int _candidatesSongId = -1;

    /// <summary>当前预览中的候选（null = 正在看服务器上的歌词）</summary>
    private LyricCandidateVm? _preview;

    private int _lyricLoadToken;

    // ---- 频谱（低分辨率 WriteableBitmap → 放大自带模糊，藏在页面底部） ----
    private const int SpecBitmapW = 288;
    private const int SpecBitmapH = 64;
    private Microsoft.UI.Dispatching.DispatcherQueueTimer? _spectrumTimer;
    private Microsoft.UI.Xaml.Media.Imaging.WriteableBitmap? _specBitmap;
    private byte[]? _specPixels;
    private byte[]? _specBlurTmp;
    private int _specLogCounter;
    private int _specGen;

    // ---- 背景 ----
    private int _backdropSongId = -1;

    // ---- 均衡器滑块 ----
    private readonly List<Slider> _eqSliders = new();
    private readonly List<TextBlock> _eqValueTexts = new();
    private bool _eqSlidersBuilding;

    public NowPlayingPage()
    {
        InitializeComponent();
        CandidateList.ItemsSource = _candidates;
    }

    private bool IsAdmin => Session.User?.IsAdmin == 1;

    // ================= 生命周期 =================

    public override void OnNavigatedTo()
    {
        Wire();
        RenderSong(Player.CurrentSong);
        UpdateSleepUi();
        _ = LoadLyricsForCurrentAsync();
        StartSpectrum();
        UpdateToolChipStates();
    }

    public override void OnNavigatedFrom()
    {
        Host?.SetWindowBackdrop(null);
        Host?.SetWindowSpectrum(null);
        StopSpectrum();
        Unwire();
    }

    private void Wire()
    {
        if (_wired) return;
        _wired = true;
        Player.TrackChanged += OnTrackChanged;
        Player.PositionChanged += OnPositionChanged;
        SleepTimerService.Current.Changed += UpdateSleepUi;
        SleepTimerService.Current.Fired += OnSleepFired;
    }

    private void Unwire()
    {
        if (!_wired) return;
        _wired = false;
        Player.TrackChanged -= OnTrackChanged;
        Player.PositionChanged -= OnPositionChanged;
        SleepTimerService.Current.Changed -= UpdateSleepUi;
        SleepTimerService.Current.Fired -= OnSleepFired;
    }

    // ================= 播放器事件 =================

    private void OnTrackChanged(Song song)
    {
        TranslationToggleButton.Visibility = Visibility.Collapsed;
        RenderSong(song);
        _ = LoadLyricsForCurrentAsync();
        _ = RestartSpectrumAsync();
    }

    private void OnPositionChanged(TimeSpan position, TimeSpan total)
    {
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
            BackdropImage.Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent);
            Host?.SetWindowBackdrop(null);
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

        var brush = CoverBrushes.ForSong(song, 600);
        CoverImage.Background = brush ?? new SolidColorBrush(Microsoft.UI.Colors.Transparent);
        _ = LoadBackdropAsync(song);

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
            UpdateTranslationToggleVisibility();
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

            // memory 缓存命中时 GetAsync 返回的是同一个对象 → 不要再重建一遍视觉树（切歌卡顿优化）
            if (!ReferenceEquals(lyrics, cached)) LyricsArea.SetLyrics(lyrics, "这首歌还没有歌词");
            UpdateTranslationToggleVisibility();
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

    // ================= 睡眠定时器 =================

    private void SleepButton_Click(object sender, RoutedEventArgs e)
    {
        PalettePanel.Visibility = Visibility.Collapsed;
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
    // ================= 背景：模糊封面 =================

    private async Task LoadBackdropAsync(Song song)
    {
        _backdropSongId = song.Id;
        try
        {
            var bmp = await CoverBackdrop.GetAsync(song);
            if (bmp == null || _backdropSongId != song.Id) return;
            var brush = new ImageBrush { ImageSource = bmp, Stretch = Stretch.UniformToFill };
            BackdropImage.Background = brush;
            Host?.SetWindowBackdrop(brush);
        }
        catch { }
    }

    // ================= 工具按钮状态 =================

    private void UpdateTranslationToggleVisibility()
    {
        TranslationToggleButton.Visibility = LyricsArea.HasTranslation ? Visibility.Visible : Visibility.Collapsed;
    }

    private void UpdateToolChipStates()
    {
        EqButtonText.Text = Player.EqIsCustom ? "均衡器 · 手动"
            : (Player.EqPresetKey == "flat" ? "均衡器" : "均衡器 · " + Player.EqPresetName);
        TranslationToggleText.Text = LyricsArea.ShowTranslation ? "译文 开" : "译文 关";
    }

    // ================= 译文 / 歌词配色 =================

    private void TranslationToggle_Click(object sender, RoutedEventArgs e)
    {
        var on = LyricsArea.ToggleTranslation();
        TranslationToggleText.Text = on ? "译文 开" : "译文 关";
    }

    private void ColorButton_Click(object sender, RoutedEventArgs e)
    {
        SleepPanel.Visibility = Visibility.Collapsed;
        PalettePanel.Visibility = PalettePanel.Visibility == Visibility.Visible ? Visibility.Collapsed : Visibility.Visible;
        if (PalettePanel.Visibility == Visibility.Visible) BuildPaletteButtons();
    }

    private void BuildPaletteButtons()
    {
        PaletteButtons.Children.Clear();
        var style = LookupPageStyle("SleepOptionButtonStyle");
        foreach (var p in LyricsView.Palettes)
        {
            var btn = new Button { Content = p.Name, Tag = p.Key };
            if (style != null) btn.Style = style;
            if (p.Key == LyricsArea.PaletteKey)
            {
                btn.Background = (Brush)Application.Current.Resources["AppPrimarySoftBrush"];
                btn.Foreground = (Brush)Application.Current.Resources["AppPrimaryBrush"];
                btn.FontWeight = new Windows.UI.Text.FontWeight { Weight = 600 };
            }
            btn.Click += Palette_Click;
            PaletteButtons.Children.Add(btn);
        }
    }

    private void Palette_Click(object sender, RoutedEventArgs e)
    {
        if (sender is Button { Tag: string key })
        {
            LyricsArea.ApplyPaletteKey(key);
            BuildPaletteButtons();
        }
    }

    private Style? LookupPageStyle(string key)
    {
        Style? s = null;
        try { s = Resources[key] as Style; } catch { }
        if (s == null) { try { s = Application.Current.Resources[key] as Style; } catch { } }
        return s;
    }

    // ================= 均衡器（主窗口内浮层小窗 + 手动调节） =================

    private void EqButton_Click(object sender, RoutedEventArgs e)
    {
        SleepPanel.Visibility = Visibility.Collapsed;
        PalettePanel.Visibility = Visibility.Collapsed;
        EqOverlay.Visibility = Visibility.Visible;
        BuildEqButtons();
        BuildEqSliders();
    }

    private void EqClose_Click(object sender, RoutedEventArgs e)
    {
        EqOverlay.Visibility = Visibility.Collapsed;
        UpdateToolChipStates();
    }

    private void EqReset_Click(object sender, RoutedEventArgs e)
    {
        Player.SetEqPreset("flat");
        BuildEqButtons();
        BuildEqSliders();
        UpdateToolChipStates();
    }

    private void BuildEqButtons()
    {
        EqPresetPanel.Children.Clear();
        var style = LookupPageStyle("SleepOptionButtonStyle");
        var active = Player.EqIsCustom ? "" : Player.EqPresetKey;
        foreach (var p in PlayerService.EqPresets)
        {
            var btn = new Button { Content = p.Name, Tag = p.Key };
            if (style != null) btn.Style = style;
            if (p.Key == active)
            {
                btn.Background = (Brush)Application.Current.Resources["AppPrimarySoftBrush"];
                btn.Foreground = (Brush)Application.Current.Resources["AppPrimaryBrush"];
                btn.FontWeight = new Windows.UI.Text.FontWeight { Weight = 600 };
            }
            btn.Click += EqPreset_Click;
            EqPresetPanel.Children.Add(btn);
        }
    }

    private void EqPreset_Click(object sender, RoutedEventArgs e)
    {
        if (sender is Button { Tag: string key })
        {
            Player.SetEqPreset(key);
            BuildEqButtons();
            BuildEqSliders();
            UpdateToolChipStates();
        }
    }

    private static string DbText(double db) => (db >= 0 ? "+" : "") + db.ToString("0.0") + " dB";

    private void BuildEqSliders()
    {
        _eqSlidersBuilding = true;
        try
        {
            EqSlidersPanel.Children.Clear();
            _eqSliders.Clear();
            _eqValueTexts.Clear();
            var gains = Player.CurrentEqGains();

            for (var i = 0; i < 4; i++)
            {
                var freq = PlayerService.EqBandFreqs[i];
                var db = Math.Clamp(20 * Math.Log10(Math.Max(0.01, gains[i])), -12, 12);

                var row = new Grid { ColumnSpacing = 8 };
                row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(56) });
                row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
                row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(62) });

                var lab = new TextBlock
                {
                    Text = freq >= 1000 ? (freq / 1000).ToString("0.#") + " kHz" : freq.ToString("0") + " Hz",
                    FontSize = 12,
                    Foreground = (Brush)Application.Current.Resources["AppMutedBrush"],
                    VerticalAlignment = VerticalAlignment.Center,
                };
                var sl = new Slider
                {
                    Minimum = -12, Maximum = 12, StepFrequency = 0.5,
                    Value = db,
                    VerticalAlignment = VerticalAlignment.Center,
                    IsThumbToolTipEnabled = false,
                };
                var val = new TextBlock
                {
                    Text = DbText(db),
                    FontSize = 12,
                    Foreground = (Brush)Application.Current.Resources["AppTextBrush"],
                    VerticalAlignment = VerticalAlignment.Center,
                    HorizontalAlignment = HorizontalAlignment.Right,
                };
                Grid.SetColumn(sl, 1);
                Grid.SetColumn(val, 2);
                row.Children.Add(lab);
                row.Children.Add(sl);
                row.Children.Add(val);

                _eqSliders.Add(sl);
                _eqValueTexts.Add(val);
                sl.ValueChanged += EqSlider_ValueChanged;
                EqSlidersPanel.Children.Add(row);
            }
        }
        finally
        {
            _eqSlidersBuilding = false;
        }
    }

    private void EqSlider_ValueChanged(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
    {
        if (_eqSlidersBuilding || _eqSliders.Count < 4) return;
        var gains = new double[4];
        for (var i = 0; i < 4; i++)
        {
            var v = _eqSliders[i].Value;
            gains[i] = Math.Pow(10, v / 20.0);
            if (i < _eqValueTexts.Count) _eqValueTexts[i].Text = DbText(v);
        }
        Player.SetEqCustomGains(gains);
        BuildEqButtons(); // 手动模式下预设不再高亮
        UpdateToolChipStates();
    }

    // ================= 频谱：真实 FFT → 低分辨率位图（放大后自带模糊） =================

    private void EnsureSpectrumBitmap()
    {
        if (_specBitmap != null) return;
        _specBitmap = new Microsoft.UI.Xaml.Media.Imaging.WriteableBitmap(SpecBitmapW, SpecBitmapH);
        SpectrumImage.Source = _specBitmap;
        Host?.SetWindowSpectrum(_specBitmap);
    }

    private void StartSpectrum()
    {
        _specGen++;
        EnsureSpectrumBitmap();
        if (_spectrumTimer == null)
        {
            _spectrumTimer = DispatcherQueue.CreateTimer();
            _spectrumTimer.Interval = TimeSpan.FromMilliseconds(30);
            _spectrumTimer.IsRepeating = true;
            _spectrumTimer.Tick += (_, _) => UpdateSpectrumFrame();
        }
        _spectrumTimer.Start();
        _ = RestartSpectrumAsync();
    }

    /// <summary>
    /// 停止频谱。AudioGraph 的 Stop/Dispose 是同步的，直接在 UI 线程做会让「退出播放页」卡顿 →
    /// 延后 400ms 在 UI 线程上回收（期间如果又回到播放页，用 _specGen 取消）。
    /// </summary>
    private void StopSpectrum()
    {
        _spectrumTimer?.Stop();
        var gen = ++_specGen;
        var dq = DispatcherQueue;
        _ = Task.Delay(400).ContinueWith(_ =>
        {
            dq.TryEnqueue(() =>
            {
                if (gen != _specGen) return;
                _ = Task.Run(() => SpectrumService.Current.StopAsync());
            });
        });
    }

    private async Task RestartSpectrumAsync()
    {
        var uri = Player.CurrentUri;
        if (uri == null) return;
        // 稍微延后：先让播放与歌词渲染完成，避免切歌瞬间两个 AudioGraph 同时创建造成卡顿
        await Task.Delay(600);
        if (Player.CurrentUri != uri) return;
        // 放到后台线程建图（在 UI 线程建 AudioGraph 会卡住界面）
        try { await Task.Run(() => SpectrumService.Current.StartAsync(uri)); }
        catch (Exception ex) { Diag.Log("spectrum start failed: " + ex.Message); }
    }

    private void UpdateSpectrumFrame()
    {
        if (_specBitmap == null) return;
        var frame = SpectrumService.Current.ReadBars(Player.Position, Player.IsPlaying);
        var w = SpecBitmapW;
        var h = SpecBitmapH;
        if (_specPixels == null) _specPixels = new byte[w * h * 4];
        if (_specBlurTmp == null) _specBlurTmp = new byte[w * h * 4];
        var px = _specPixels;
        Array.Clear(px, 0, px.Length);

        var (colFrom, colTo) = LyricsArea.CurrentPaletteColors();
        var n = SpectrumService.BarCount;                     // 72
        var nb = Math.Min(n, frame.Bars.Length);
        const float barWFactor = 2.2f;
        var barW = Math.Max(1.0, w / (n * barWFactor));
        var gap = (w - barW * n) / (n + 1);

        // 移动端：外层光晕(2.8×宽, α0→0.26) + 内层细条(α0→0.9), 均竖向渐变; 条间留 gap
        for (var bi = 0; bi < nb; bi++)
        {
            var v = Math.Clamp(frame.Bars[bi], 0f, 1f);
            var hh = Math.Max(1.5, h * (0.04f + 0.96f * v));
            var x = gap + bi * (barW + gap);
            var t = n <= 1 ? 0f : (float)bi / (n - 1);
            var cr = (byte)(colFrom.R + (colTo.R - colFrom.R) * t);
            var cg = (byte)(colFrom.G + (colTo.G - colFrom.G) * t);
            var cb = (byte)(colFrom.B + (colTo.B - colFrom.B) * t);

            var yTop = (int)Math.Round(h - hh);

            // 外层光晕：x-0.9barW .. +2.8barW
            var ox0 = (int)Math.Round(x - barW * 0.9f);
            var ox1 = (int)Math.Round(x + barW * 2.8f);
            var ix0 = (int)Math.Round(x);
            var ix1 = (int)Math.Round(x + barW);
            for (var y = yTop; y < h; y++)
            {
                var tt = (float)(y - yTop) / Math.Max(1f, (h - 1 - yTop));   // 0顶 → 1底
                for (var xx = Math.Max(0, ox0); xx < Math.Min(w, ox1); xx++)
                {
                    var inner = xx >= ix0 && xx < ix1;
                    var a = inner ? tt * 0.9f : tt * 0.26f;
                    if (a <= 0.004f) continue;
                    var idx = (y * w + xx) * 4;
                    // 取较亮（叠加）的结果
                    var na = Math.Min(1f, a);
                    var pr = (byte)(cb * na); var pg = (byte)(cg * na); var pb = (byte)(cr * na);
                    if (pb > px[idx]) px[idx] = pb;
                    if (pg > px[idx + 1]) px[idx + 1] = pg;
                    if (pr > px[idx + 2]) px[idx + 2] = pr;
                    var pa = (byte)(na * 255);
                    if (pa > px[idx + 3]) px[idx + 3] = pa;
                }
            }
        }

        // 整层模糊（模拟移动端 blur 14dp）：box blur 3×3 两遍
        var tmp = _specBlurTmp;
        for (var pass = 0; pass < 2; pass++)
        {
            for (var y = 0; y < h; y++)
                for (var x = 0; x < w; x++)
                    for (var cch = 0; cch < 4; cch++)
                    {
                        int s2 = 0, cnt = 0;
                        for (var dx = -1; dx <= 1; dx++)
                        {
                            var xx = Math.Clamp(x + dx, 0, w - 1);
                            s2 += px[(y * w + xx) * 4 + cch]; cnt++;
                        }
                        tmp[(y * w + x) * 4 + cch] = (byte)(s2 / cnt);
                    }
            for (var y = 0; y < h; y++)
                for (var x = 0; x < w; x++)
                    for (var cch = 0; cch < 4; cch++)
                    {
                        int s2 = 0, cnt = 0;
                        for (var dy = -1; dy <= 1; dy++)
                        {
                            var yy = Math.Clamp(y + dy, 0, h - 1);
                            s2 += tmp[(yy * w + x) * 4 + cch]; cnt++;
                        }
                        px[(y * w + x) * 4 + cch] = (byte)(s2 / cnt);
                    }
        }

        try
        {
            using var stream = _specBitmap.PixelBuffer.AsStream();
            stream.Write(px, 0, px.Length);
            _specBitmap.Invalidate();
        }
        catch { }

        if ((_specLogCounter++ % 100) == 0)
        {
            var mx = 0f; var sum = 0f; var cnt2 = 0;
            for (var k = 0; k < nb; k++) { if (frame.Bars[k] > mx) mx = frame.Bars[k]; sum += frame.Bars[k]; if (frame.Bars[k] > 0.25f) cnt2++; }
            Diag.Log("Spec bars max=" + mx.ToString("0.00") + " avg=" + (sum / Math.Max(1, nb)).ToString("0.00") + " active=" + cnt2 + "/" + nb + " real=" + frame.IsReal);
        }
    }
}