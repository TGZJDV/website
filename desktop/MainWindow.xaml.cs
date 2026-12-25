using System.IO;
using FamousMusic.Desktop.Pages;
using FamousMusic.Desktop.Services;
using Microsoft.UI.Composition.SystemBackdrops;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.Graphics;

namespace FamousMusic.Desktop;

/// <summary>
/// 主窗口 code-behind。
/// 重构后这里只剩「事件处理 + 页面导航 + 播放条刷新」，
/// 所有布局与控件属性都在 MainWindow.xaml 里声明。
/// </summary>
public sealed partial class MainWindow : Window
{
    private bool _userSeeking;
    /// <summary>seek 刚提交后的短暂保护期（防止旧位置的回调把滑块弹回去）</summary>
    private DateTime _seekHoldUntil;
    private string _currentKey = "";

    /// <summary>页面缓存：同一 key 复用实例，避免来回切换反复请求接口</summary>
    private readonly Dictionary<string, PageBase> _pages = new();

    public MainWindow()
    {
        InitializeComponent();

        Title = "TGZJDV's Music";
        TrySetAppIcon();
        TrySetBackdrop();
        TryResize();
        ApplyDarkTitleBar();
        HookSeekSlider();

        Session.Current.Load();
        // 睡眠定时器的 1 秒计时器跑在 UI 队列上（必须先注入，播放页才能用）
        SleepTimerService.Attach(DispatcherQueue);
        PlayerService.Current.SetVolume(VolumeSlider.Value);

        WirePlayer();
        UpdateUserBadge();
        Session.Current.Changed += UpdateUserBadge;

        // 默认选中「发现」
        NavView.SelectedItem = NavDiscover;
        Navigate("discover");

        _ = Session.Current.RefreshMeAsync();
    }

    // ================= 窗口外观 =================

    /// <summary>
    /// 给窗口 / 任务栏设置应用图标（exe 图标由 csproj 的 ApplicationIcon 嵌入；
    /// 这里再显式设一次，确保未打包（WindowsPackageType=None）运行时窗口与任务栏也显示）。
    /// </summary>
    private void TrySetAppIcon()
    {
        try
        {
            var ico = Path.Combine(AppContext.BaseDirectory, "Assets", "AppIcon.ico");
            if (File.Exists(ico)) AppWindow.SetIcon(ico);
        }
        catch { }
    }

    /// <summary>
    /// 修「窗口标题栏白色」：WinUI 3 的非客户区（标题栏）不跟随 Application.RequestedTheme，
    /// 系统是浅色主题时会画出白条，和深色界面割裂。这里强制把标题栏所有状态染成深色。
    /// </summary>
    private void ApplyDarkTitleBar()
    {
        try
        {
            var tb = this.AppWindow.TitleBar;
            var bg = Windows.UI.Color.FromArgb(255, 0x12, 0x12, 0x12);     // AppSurface
            var fg = Windows.UI.Color.FromArgb(255, 0xF5, 0xF5, 0xF5);     // AppText
            var dim = Windows.UI.Color.FromArgb(255, 0x8A, 0x8A, 0x8A);
            var hover = Windows.UI.Color.FromArgb(255, 0x2A, 0x2A, 0x2A);  // AppSurface3
            var pressed = Windows.UI.Color.FromArgb(255, 0x3A, 0x3A, 0x3A);

            tb.BackgroundColor = bg;
            tb.ForegroundColor = fg;
            tb.InactiveBackgroundColor = bg;
            tb.InactiveForegroundColor = dim;
            tb.ButtonBackgroundColor = bg;
            tb.ButtonForegroundColor = fg;
            tb.ButtonHoverBackgroundColor = hover;
            tb.ButtonHoverForegroundColor = fg;
            tb.ButtonPressedBackgroundColor = pressed;
            tb.ButtonPressedForegroundColor = fg;
            tb.ButtonInactiveBackgroundColor = bg;
            tb.ButtonInactiveForegroundColor = dim;
        }
        catch { }
    }

    /// <summary>
    /// 修「进度条拖不动」：Slider 的 Thumb 会把 PointerPressed 标 Handled，
    /// 且拖动中捕获指针会触发 PointerCaptureLost；处理见 <see cref="SeekSliderHook"/>。
    /// </summary>
    private void HookSeekSlider()
    {
        SeekSliderHook.Attach(ProgressSlider, () => _userSeeking = true, EndSeek);
    }
    /// <summary>松开 / 取消拖动：把最终值提交成一次 seek，并短暂抑制自动回写，避免回弹</summary>
    private void EndSeek()
    {
        if (!_userSeeking) return;
        _userSeeking = false;
        _seekHoldUntil = DateTime.UtcNow.AddMilliseconds(700);
        PlayerService.Current.SeekToFraction(ProgressSlider.Value / 1000.0);
    }
    private void TrySetBackdrop()
    {
        try { SystemBackdrop = new MicaBackdrop { Kind = MicaKind.BaseAlt }; }
        catch
        {
            try { SystemBackdrop = new DesktopAcrylicBackdrop(); } catch { }
        }
    }

    private void TryResize()
    {
        try
        {
            var appWindow = this.AppWindow;
            appWindow.Resize(new SizeInt32(1280, 840));
            var area = DisplayArea.GetFromWindowId(appWindow.Id, DisplayAreaFallback.Primary);
            var work = area.WorkArea;
            appWindow.Move(new PointInt32(
                work.X + Math.Max(0, (work.Width - 1280) / 2),
                work.Y + Math.Max(0, (work.Height - 840) / 2)));
        }
        catch { }
    }

    // ================= 导航 =================

    private void NavView_SelectionChanged(NavigationView sender, NavigationViewSelectionChangedEventArgs args)
    {
        if (args.SelectedItem is NavigationViewItem { Tag: string key }) Navigate(key);
    }

    /// <summary>切换页面。页面实例缓存起来复用，每次进入调用 OnNavigatedTo 刷新。</summary>
    private void Navigate(string key)
    {
        if (_currentKey == key && ContentFrame.Content is PageBase) return;

        // 页面实例是复用的：切走前先退订全局事件，避免隐藏页面继续空转刷新
        if (ContentFrame.Content is PageBase previous) previous.OnNavigatedFrom();

        _currentKey = key;

        if (!_pages.TryGetValue(key, out var page))
        {
            page = CreatePage(key);
            page.Host = this;
            _pages[key] = page;
        }

        ContentFrame.Content = page;
        page.OnNavigatedTo();
    }

    private static PageBase CreatePage(string key) => key switch
    {
        "search" => new SearchPage(),
        "genres" => new GenresPage(),
        "playlists" => new PlaylistsPage(),
        "me" => new MePage(),
        "nowplaying" => new NowPlayingPage(),
        "admintags" => new AdminTagsPage(),
        "adminimport" => new ImportSongPage(),
        _ => new DiscoverPage(),
    };

    // ================= 播放器绑定 =================

    private void WirePlayer()
    {
        var player = PlayerService.Current;

        player.TrackChanged += song =>
        {
            BarTitle.Text = song.Title;
            BarArtist.Text = song.DisplayArtist;
            DurationText.Text = Format.Duration(song.Duration);

            var url = Data.ApiClient.CoverUrl(song);
            if (string.IsNullOrWhiteSpace(url))
            {
                BarCoverImage.Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent);
            }
            else
            {
                try
                {
                    var bmp = new BitmapImage { DecodePixelWidth = 96, UriSource = new Uri(url) };
                    BarCoverImage.Background = new ImageBrush { ImageSource = bmp, Stretch = Stretch.UniformToFill };
                }
                catch
                {
                    BarCoverImage.Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent);
                }
            }
            UpdateLoopIcon();
        };

        player.PlayingChanged += playing => PlayPauseIcon.Glyph = playing ? "\uE769" : "\uE768";

        player.PositionChanged += (pos, total) =>
        {
            if (!_userSeeking && DateTime.UtcNow >= _seekHoldUntil && total > TimeSpan.Zero)
                ProgressSlider.Value = Math.Clamp(pos.TotalMilliseconds / total.TotalMilliseconds * 1000.0, 0, 1000);
            PositionText.Text = Format.Clock(pos);
            if (total > TimeSpan.Zero) DurationText.Text = Format.Clock(total);
        };

        player.Failed += msg => BarArtist.Text = "播放失败：" + msg;

        UpdateLoopIcon();
    }

    // ---- 播放条事件 ----

    private void PreviousButton_Click(object sender, RoutedEventArgs e) => PlayerService.Current.Previous();

    private void NextButton_Click(object sender, RoutedEventArgs e) => PlayerService.Current.Next();

    private void PlayPauseButton_Click(object sender, RoutedEventArgs e) => PlayerService.Current.TogglePlay();

    private void LoopButton_Click(object sender, RoutedEventArgs e)
    {
        PlayerService.Current.CycleLoopMode();
        UpdateLoopIcon();
    }

    /// <summary>循环按钮字形 / 提示语跟随 PlayerService 的三态模式（列表 / 单曲 / 随机）</summary>
    private void UpdateLoopIcon()
    {
        var player = PlayerService.Current;
        LoopIcon.Glyph = player.LoopGlyph;
        ToolTipService.SetToolTip(LoopButton, player.LoopTip);

        // 只有「列表循环」是默认态时用静音色，其余两态高亮
        LoopIcon.Foreground = player.LoopMode == LoopMode.List
            ? (Brush)Application.Current.Resources["AppMutedBrush"]
            : (Brush)Application.Current.Resources["AppPrimaryBrush"];
    }

    private void ProgressSlider_ValueChanged(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
    {
        // 拖动过程中实时 seek（_userSeeking 由 HookSeekSlider 的 handledEventsToo 处理器维护）
        if (!_userSeeking) return;
        PlayerService.Current.SeekToFraction(e.NewValue / 1000.0);
    }

    // 下面三个 XAML 事件保留为空实现：真正的按下 / 松开捕获改由 HookSeekSlider 负责
    // （Thumb 会把 PointerPressed 标为 Handled，普通事件处理收不到）。
    private void ProgressSlider_PointerPressed(object sender, Microsoft.UI.Xaml.Input.PointerRoutedEventArgs e) { }

    private void ProgressSlider_PointerReleased(object sender, Microsoft.UI.Xaml.Input.PointerRoutedEventArgs e) { }

    private void ProgressSlider_PointerCaptureLost(object sender, Microsoft.UI.Xaml.Input.PointerRoutedEventArgs e) { }

    private void VolumeSlider_ValueChanged(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
        => PlayerService.Current.SetVolume(e.NewValue);

    // ================= 用户信息 =================

    private void RefreshMeButton_Click(object sender, RoutedEventArgs e) => _ = RefreshMeAsync();

    private async Task RefreshMeAsync()
    {
        await Session.Current.RefreshMeAsync();
        UpdateUserBadge();
    }

    private void UpdateUserBadge()
    {
        var s = Session.Current;
        var isAdmin = s.IsLoggedIn && s.User?.IsAdmin == 1;

        // 管理员入口只对管理员显示（未登录 / 普通用户不出现）
        NavAdminTags.Visibility = isAdmin ? Visibility.Visible : Visibility.Collapsed;
        NavAdminImport.Visibility = isAdmin ? Visibility.Visible : Visibility.Collapsed;

        if (s.IsLoggedIn && s.User != null)
        {
            NavUserName.Text = s.User.Username;
            NavUserSub.Text = string.IsNullOrWhiteSpace(s.User.Title) ? s.User.Email : s.User.Title!;
        }
        else
        {
            NavUserName.Text = "未登录";
            NavUserSub.Text = "登录后可收藏 / 歌单";
        }

        // 掉权限 / 登出时不要停在管理员页面
        if (!isAdmin && (_currentKey == "admintags" || _currentKey == "adminimport"))
            NavigateTo("discover");
    }

    /// <summary>供页面在登录 / 登出后刷新左下角用户信息</summary>
    public void UpdateUserBadgePublic() => UpdateUserBadge();

    /// <summary>供页面跳转到其它页（如歌单页提示去「我的」登录）</summary>
    public void NavigateTo(string key)
    {
        var item = key switch
        {
            "search" => NavSearch,
            "genres" => NavGenres,
            "playlists" => NavPlaylists,
            "me" => NavMe,
            "nowplaying" => NavNowPlaying,
            "admintags" => NavAdminTags,
            "adminimport" => NavAdminImport,
            _ => NavDiscover,
        };
        NavView.SelectedItem = item;
        Navigate(key);
    }

    /// <summary>点击底部播放条左侧（封面 / 歌名）打开播放页</summary>
    private void OpenNowPlayingButton_Click(object sender, RoutedEventArgs e) => NavigateTo("nowplaying");
}
