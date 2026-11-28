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
/// 歌曲标签工具页（仅管理员）。三段能力：
///   1. 管理端歌曲列表（GET /admin/songs，分页 + 关键词）
///   2. 本地文件解析：POST /admin/songs/:id/fetch-tags → 勾选字段 → PATCH /admin/songs/:id/tags
///   3. 网易云搜索：POST /admin/songs/:id/fetch-online-tags → 选候选 → POST /admin/songs/:id/apply-online-tags
///
/// 两种模式共用「应用前效果预览」：封面左右对比（当前 / 应用后）+ 字段前后对照表，
/// 勾选变化实时刷新；应用按钮文案带上将要改动的字段数。
/// </summary>
public sealed partial class AdminTagsPage : PageBase
{
    private enum TagMode
    {
        Local = 0,
        Online = 1,
    }

    private const int PageSize = 20;

    private static readonly Windows.UI.Text.FontWeight WeightNormal = new() { Weight = 400 };
    private static readonly Windows.UI.Text.FontWeight WeightSemiBold = new() { Weight = 600 };

    private readonly ObservableCollection<Song> _songs = new();
    private readonly ObservableCollection<NeteaseCandidateVm> _onlineCandidates = new();

    private Song? _selected;
    private FetchTagsResponse? _local;
    private NeteaseCandidateVm? _onlineCandidate;
    private TagMode _mode = TagMode.Local;

    private int _page = 1;
    private int _total;
    private bool _busy;
    private bool _suppressCheckEvents;
    private bool _loadedOnce;

    public AdminTagsPage()
    {
        InitializeComponent();
        SongList.ItemsSource = _songs;
        OnlineList.ItemsSource = _onlineCandidates;
    }

    private bool IsAdmin => Session.User?.IsAdmin == 1;

    private static Brush Res(string key) => (Brush)Application.Current.Resources[key];

    private static Brush Muted => Res("AppMutedBrush");
    private static Brush TextBrush => Res("AppTextBrush");
    private static Brush Primary => Res("AppPrimaryBrush");
    private static Brush Surface3 => Res("AppSurface3Brush");

    private static readonly Brush WhiteBrush = new SolidColorBrush(Microsoft.UI.Colors.White);
    private static readonly Brush TransparentBrush = new SolidColorBrush(Microsoft.UI.Colors.Transparent);

    // ================= 生命周期 =================

    public override void OnNavigatedTo()
    {
        if (!IsAdmin)
        {
            EmptyHint.Text = "需要管理员权限才能使用标签工具（当前账号不是管理员）";
            EmptyHint.Visibility = Visibility.Visible;
            EditorPanel.Visibility = Visibility.Collapsed;
            SongListStatus.Text = "无权限";
            return;
        }

        EmptyHint.Text = "在左侧选择一首歌曲开始编辑标签";
        if (!_loadedOnce)
        {
            _loadedOnce = true;
            _ = LoadSongsAsync();
        }
    }

    // ================= 歌曲列表 =================

    private async Task LoadSongsAsync()
    {
        if (!IsAdmin) return;

        SongListStatus.Text = "正在加载歌曲列表…";
        try
        {
            var res = await Session.Api.AdminSongsAsync(SearchBox.Text.Trim(), _page, PageSize);
            _total = res.Total;

            _songs.Clear();
            foreach (var song in res.Songs) _songs.Add(song);

            PrevPageButton.IsEnabled = _page > 1;
            NextPageButton.IsEnabled = (long)_page * PageSize < _total;
            PageText.Text = $"第 {_page} 页 · 共 {_total} 首";
            SongListStatus.Text = _total == 0 ? "没有找到歌曲" : $"共 {_total} 首 · 点一行开始";

            // 刷新后恢复选中项（找不到就清空编辑区）
            var keep = _selected == null ? null : _songs.FirstOrDefault(s => s.Id == _selected.Id);
            if (keep != null) SongList.SelectedItem = keep;
            else ClearEditor();
        }
        catch (Exception ex)
        {
            SongListStatus.Text = "";
            ShowError(Info, DescribeError(ex));
        }
    }

    private void ClearEditor()
    {
        SongList.SelectedItem = null;
        _selected = null;
        _local = null;
        _onlineCandidate = null;
        _onlineCandidates.Clear();
        EditorPanel.Visibility = Visibility.Collapsed;
        EmptyHint.Visibility = Visibility.Visible;
        PreviewCard.Visibility = Visibility.Collapsed;
        ChecksPanel.Visibility = Visibility.Collapsed;
        ParsedInfoText.Text = "";
        OnlineStatusText.Text = "";
    }

    private void SongList_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        _selected = SongList.SelectedItem as Song;
        RenderSelected();
    }

    private void RenderSelected()
    {
        if (_selected == null)
        {
            EditorPanel.Visibility = Visibility.Collapsed;
            EmptyHint.Visibility = Visibility.Visible;
            return;
        }

        EmptyHint.Visibility = Visibility.Collapsed;
        EditorPanel.Visibility = Visibility.Visible;

        SelectedTitle.Text = _selected.Title;
        SelectedMeta.Text = $"{_selected.DisplayArtist} · {_selected.Genre} · " + Format.Duration(_selected.Duration);
        SelectedKeys.Text = $"id {_selected.Id} · cover {_selected.CoverKey ?? "无"}";
        SelectedCoverBorder.Background = CoverBrushes.ForSong(_selected, 128) ?? TransparentBrush;

        _local = null;
        _onlineCandidate = null;
        _onlineCandidates.Clear();
        OnlineList.SelectedItem = null;
        ParsedInfoText.Text = "";
        OnlineStatusText.Text = "";
        OnlineKeywordBox.Text = $"{_selected.Title} {_selected.DisplayArtist}".Trim();
        ResetChecks();
        ChecksPanel.Visibility = Visibility.Collapsed;
        PreviewCard.Visibility = Visibility.Collapsed;
        SetMode(TagMode.Local);
    }

    private void SearchBox_KeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key != Windows.System.VirtualKey.Enter) return;
        e.Handled = true;
        DoSearch();
    }

    private void SearchButton_Click(object sender, RoutedEventArgs e) => DoSearch();

    private void DoSearch()
    {
        _page = 1;
        _ = LoadSongsAsync();
    }

    private void RefreshButton_Click(object sender, RoutedEventArgs e) => _ = LoadSongsAsync();

    private void PrevPageButton_Click(object sender, RoutedEventArgs e)
    {
        if (_page <= 1) return;
        _page--;
        _ = LoadSongsAsync();
    }

    private void NextPageButton_Click(object sender, RoutedEventArgs e)
    {
        if ((long)_page * PageSize >= _total) return;
        _page++;
        _ = LoadSongsAsync();
    }

    // ================= 模式切换 =================

    private void LocalModeButton_Click(object sender, RoutedEventArgs e) => SetMode(TagMode.Local);

    private void OnlineModeButton_Click(object sender, RoutedEventArgs e) => SetMode(TagMode.Online);

    private void SetMode(TagMode mode)
    {
        _mode = mode;
        LocalSection.Visibility = mode == TagMode.Local ? Visibility.Visible : Visibility.Collapsed;
        OnlineSection.Visibility = mode == TagMode.Online ? Visibility.Visible : Visibility.Collapsed;

        LocalModeButton.Background = mode == TagMode.Local ? Primary : Surface3;
        LocalModeButton.Foreground = mode == TagMode.Local ? WhiteBrush : TextBrush;
        OnlineModeButton.Background = mode == TagMode.Online ? Primary : Surface3;
        OnlineModeButton.Foreground = mode == TagMode.Online ? WhiteBrush : TextBrush;

        ResetChecks();
        ChecksPanel.Visibility = Visibility.Collapsed;
        PreviewCard.Visibility = Visibility.Collapsed;
    }

    private void ResetChecks()
    {
        _suppressCheckEvents = true;
        foreach (var box in new[] { TitleCheck, ArtistCheck, GenreCheck, CoverCheck })
        {
            box.IsChecked = false;
            box.IsEnabled = false;
        }
        _suppressCheckEvents = false;
    }

    // ================= 本地文件解析 =================

    private async void FetchLocalButton_Click(object sender, RoutedEventArgs e)
    {
        if (_selected == null || _busy) return;

        _busy = true;
        FetchLocalButton.IsEnabled = false;
        Info.IsOpen = false;
        ParsedInfoText.Text = "正在读取音频标签（服务端取音频前 512KB 解析）…";

        try
        {
            var res = await Session.Api.AdminFetchTagsAsync(_selected.Id);
            _local = res;
            var parsed = res.Parsed;

            if (parsed == null)
            {
                ParsedInfoText.Text = "没有解析到可用标签（音频可能没有 ID3/FLAC 元数据）";
                ChecksPanel.Visibility = Visibility.Collapsed;
                PreviewCard.Visibility = Visibility.Collapsed;
                return;
            }

            ParsedInfoText.Text =
                $"解析结果：\n" +
                $"标题：{Show(parsed.Title)}\n" +
                $"歌手：{Show(parsed.Artist)}\n" +
                $"专辑：{Show(parsed.Album)}\n" +
                $"流派：{Show(parsed.Genre)}　年份：{Show(parsed.Year)}　音轨：{Show(parsed.Track)}\n" +
                $"封面：{(string.IsNullOrWhiteSpace(parsed.CoverKey) ? "未解析到" : "已解析并转存 OSS")}";

            ChecksPanel.Visibility = Visibility.Visible;
            _suppressCheckEvents = true;
            TitleCheck.IsEnabled = !string.IsNullOrWhiteSpace(parsed.Title);
            TitleCheck.IsChecked = TitleCheck.IsEnabled;
            ArtistCheck.IsEnabled = !string.IsNullOrWhiteSpace(parsed.Artist);
            ArtistCheck.IsChecked = ArtistCheck.IsEnabled;
            GenreCheck.IsEnabled = !string.IsNullOrWhiteSpace(parsed.Genre);
            GenreCheck.IsChecked = GenreCheck.IsEnabled;
            CoverCheck.IsEnabled = !string.IsNullOrWhiteSpace(parsed.CoverKey);
            CoverCheck.IsChecked = CoverCheck.IsEnabled;
            _suppressCheckEvents = false;

            UpdatePreview();
        }
        catch (Exception ex)
        {
            ParsedInfoText.Text = "";
            ShowError(Info, DescribeError(ex));
        }
        finally
        {
            _busy = false;
            FetchLocalButton.IsEnabled = true;
        }
    }

    // ================= 网易云搜索 =================

    private void OnlineKeywordBox_KeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key != Windows.System.VirtualKey.Enter) return;
        e.Handled = true;
        _ = LoadOnlineTagsAsync();
    }

    private void FetchOnlineButton_Click(object sender, RoutedEventArgs e) => _ = LoadOnlineTagsAsync();

    private async Task LoadOnlineTagsAsync()
    {
        if (_selected == null || _busy) return;

        _busy = true;
        FetchOnlineButton.IsEnabled = false;
        Info.IsOpen = false;
        OnlineStatusText.Text = "正在搜索网易云…";
        OnlineKeywordBox.Text = OnlineKeywordBox.Text.Trim();

        try
        {
            var keyword = OnlineKeywordBox.Text;
            var res = await Session.Api.AdminFetchOnlineTagsAsync(_selected.Id,
                string.IsNullOrWhiteSpace(keyword) ? null : keyword);

            _onlineCandidates.Clear();
            _onlineCandidate = null;
            var index = 0;
            foreach (var candidate in res.Candidates)
                _onlineCandidates.Add(new NeteaseCandidateVm(candidate, index++));

            OnlineStatusText.Text = _onlineCandidates.Count == 0
                ? $"没有找到「{res.Query}」的候选，可以改关键词再搜"
                : $"「{res.Query}」· {_onlineCandidates.Count} 条候选 · 选一条后勾选要应用的字段";

            ChecksPanel.Visibility = Visibility.Collapsed;
            PreviewCard.Visibility = Visibility.Collapsed;
            ResetChecks();

            if (_onlineCandidates.Count > 0) OnlineList.SelectedItem = _onlineCandidates[0];
        }
        catch (Exception ex)
        {
            OnlineStatusText.Text = "";
            ShowError(Info, DescribeError(ex));
        }
        finally
        {
            _busy = false;
            FetchOnlineButton.IsEnabled = true;
        }
    }

    private void OnlineList_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        _onlineCandidate = OnlineList.SelectedItem as NeteaseCandidateVm;
        if (_onlineCandidate == null) return;

        ChecksPanel.Visibility = Visibility.Visible;
        _suppressCheckEvents = true;
        TitleCheck.IsEnabled = !string.IsNullOrWhiteSpace(_onlineCandidate.Dto.Title);
        TitleCheck.IsChecked = TitleCheck.IsEnabled;
        ArtistCheck.IsEnabled = !string.IsNullOrWhiteSpace(_onlineCandidate.Dto.Artist);
        ArtistCheck.IsChecked = ArtistCheck.IsEnabled;
        GenreCheck.IsEnabled = false;
        GenreCheck.IsChecked = false;
        CoverCheck.IsEnabled = !string.IsNullOrWhiteSpace(_onlineCandidate.Dto.CoverUrl);
        CoverCheck.IsChecked = CoverCheck.IsEnabled;
        _suppressCheckEvents = false;

        UpdatePreview();
    }

    // ================= 应用前预览 =================

    private void FieldCheck_Changed(object sender, RoutedEventArgs e)
    {
        if (_suppressCheckEvents) return;
        UpdatePreview();
    }

    private void UpdatePreview()
    {
        if (_selected == null) return;

        if (_mode == TagMode.Local && _local?.Parsed == null)
        {
            PreviewCard.Visibility = Visibility.Collapsed;
            return;
        }
        if (_mode == TagMode.Online && _onlineCandidate == null)
        {
            PreviewCard.Visibility = Visibility.Collapsed;
            return;
        }

        PreviewCard.Visibility = Visibility.Visible;

        // ---------- 封面对比 ----------
        CurrentCoverBorder.Background = CoverBrushes.ForSong(_selected, 220) ?? TransparentBrush;

        Brush? newCover = null;
        if (CoverCheck.IsChecked == true)
        {
            var url = _mode == TagMode.Local ? _local?.Parsed?.CoverUrl : _onlineCandidate?.Dto.CoverUrl;
            newCover = CoverBrushes.ForUrl(url, 220);
        }

        NewCoverBorder.Background = newCover ?? TransparentBrush;
        NewCoverOverlay.Visibility = newCover == null ? Visibility.Visible : Visibility.Collapsed;
        NewCoverHint.Text = !CoverCheck.IsEnabled
            ? "无新封面"
            : CoverCheck.IsChecked == true ? "封面不可用" : "不修改";

        // ---------- 字段对照表 ----------
        PreviewFieldsPanel.Children.Clear();
        var changes = 0;

        if (_mode == TagMode.Local)
        {
            if (AddFieldRow("标题", _selected.Title, TitleCheck, _local?.Parsed?.Title)) changes++;
            if (AddFieldRow("歌手", _selected.Artist, ArtistCheck, _local?.Parsed?.Artist)) changes++;
            if (AddFieldRow("流派", _selected.Genre, GenreCheck, _local?.Parsed?.Genre)) changes++;
        }
        else
        {
            if (AddFieldRow("标题", _selected.Title, TitleCheck, _onlineCandidate?.Dto.Title)) changes++;
            if (AddFieldRow("歌手", _selected.Artist, ArtistCheck, _onlineCandidate?.Dto.Artist)) changes++;
            AddFieldRow("流派", _selected.Genre, null, null);
        }

        if (CoverCheck.IsChecked == true && newCover != null) changes++;

        ApplyButton.Content = changes > 0 ? $"应用 {changes} 项修改" : "没有需要修改的字段";
        ApplyButton.IsEnabled = changes > 0 && !_busy;
    }

    /// <summary>加一行「字段名 | 当前值 | 新值」，返回该字段是否真的会变化</summary>
    private bool AddFieldRow(string label, string current, CheckBox? check, string? newValue)
    {
        var checkedOn = check?.IsChecked == true && !string.IsNullOrWhiteSpace(newValue);
        var same = checkedOn &&
                   string.Equals((newValue ?? "").Trim(), (current ?? "").Trim(), StringComparison.Ordinal);
        var willChange = checkedOn && !same;

        var grid = new Grid { ColumnSpacing = 10 };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(58) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });

        var labelBlock = new TextBlock
        {
            Text = label,
            FontSize = 11.5,
            Foreground = Muted,
            VerticalAlignment = VerticalAlignment.Center,
        };

        var currentBlock = new TextBlock
        {
            Text = string.IsNullOrWhiteSpace(current) ? "（空）" : current,
            FontSize = 12,
            Foreground = Muted,
            TextTrimming = TextTrimming.CharacterEllipsis,
            MaxLines = 1,
            VerticalAlignment = VerticalAlignment.Center,
        };

        var newBlock = new TextBlock
        {
            Text = !checkedOn ? "保持不变" : same ? "相同（不变）" : newValue!.Trim(),
            FontSize = 12,
            FontWeight = willChange ? WeightSemiBold : WeightNormal,
            Foreground = willChange ? Primary : Muted,
            TextTrimming = TextTrimming.CharacterEllipsis,
            MaxLines = 1,
            VerticalAlignment = VerticalAlignment.Center,
        };

        Grid.SetColumn(labelBlock, 0);
        Grid.SetColumn(currentBlock, 1);
        Grid.SetColumn(newBlock, 2);
        grid.Children.Add(labelBlock);
        grid.Children.Add(currentBlock);
        grid.Children.Add(newBlock);
        PreviewFieldsPanel.Children.Add(grid);

        return willChange;
    }

    // ================= 应用 =================

    private async void ApplyButton_Click(object sender, RoutedEventArgs e)
    {
        if (_selected == null || _busy) return;

        Info.IsOpen = false;
        _busy = true;
        ApplyButton.IsEnabled = false;

        try
        {
            Song? updated;

            if (_mode == TagMode.Local)
            {
                var parsed = _local?.Parsed;
                var req = new PatchSongTagsRequest
                {
                    Title = TitleCheck.IsChecked == true ? parsed?.Title?.Trim() : null,
                    Artist = ArtistCheck.IsChecked == true ? parsed?.Artist?.Trim() : null,
                    Genre = GenreCheck.IsChecked == true ? parsed?.Genre?.Trim() : null,
                    CoverKey = CoverCheck.IsChecked == true ? parsed?.CoverKey : null,
                };

                if (string.IsNullOrEmpty(req.Title) && string.IsNullOrEmpty(req.Artist)
                    && string.IsNullOrEmpty(req.Genre) && string.IsNullOrEmpty(req.CoverKey))
                {
                    ShowInfo(Info, "请先勾选要修改的字段");
                    return;
                }

                var res = await Session.Api.AdminPatchTagsAsync(_selected.Id, req);
                updated = res.Song;
                ShowInfo(Info, "已应用勾选的标签字段", "成功");
            }
            else
            {
                var candidate = _onlineCandidate;
                if (candidate == null)
                {
                    ShowInfo(Info, "请先选择一个网易云候选");
                    return;
                }

                var flags = new ApplyOnlineTagsFlags
                {
                    Title = TitleCheck.IsChecked == true,
                    Artist = ArtistCheck.IsChecked == true,
                    Cover = CoverCheck.IsChecked == true,
                };
                if (!flags.Title && !flags.Artist && !flags.Cover)
                {
                    ShowInfo(Info, "请先勾选要应用的字段");
                    return;
                }

                var res = await Session.Api.AdminApplyOnlineTagsAsync(_selected.Id,
                    new ApplyOnlineTagsRequest { SourceId = candidate.Dto.SourceId, Apply = flags });
                updated = res.Song;
                ShowInfo(Info, "已应用网易云标签", "成功");
            }

            if (updated != null) ReplaceSong(updated);
        }
        catch (Exception ex)
        {
            ShowError(Info, DescribeError(ex));
        }
        finally
        {
            _busy = false;
            UpdatePreview();
        }
    }

    /// <summary>用服务器返回的新行替换列表里的旧行（封面 URL 带 cover_key 缓存戳，会自动刷新）</summary>
    private void ReplaceSong(Song updated)
    {
        var index = -1;
        for (var i = 0; i < _songs.Count; i++)
        {
            if (_songs[i].Id != updated.Id) continue;
            index = i;
            break;
        }
        if (index < 0) return;

        _songs[index] = updated;
        _selected = updated;
        SongList.SelectedItem = updated;

        SelectedTitle.Text = updated.Title;
        SelectedMeta.Text = $"{updated.DisplayArtist} · {updated.Genre} · " + Format.Duration(updated.Duration);
        SelectedKeys.Text = $"id {updated.Id} · cover {updated.CoverKey ?? "无"}";
        SelectedCoverBorder.Background = CoverBrushes.ForSong(updated, 128) ?? TransparentBrush;

        // 应用完清掉解析/候选状态，避免重复点到旧数据
        _local = null;
        _onlineCandidate = null;
        _onlineCandidates.Clear();
        OnlineList.SelectedItem = null;
        ParsedInfoText.Text = "";
        OnlineStatusText.Text = "";
        ResetChecks();
        ChecksPanel.Visibility = Visibility.Collapsed;
        PreviewCard.Visibility = Visibility.Collapsed;
    }

    private static string Show(string? value) => string.IsNullOrWhiteSpace(value) ? "—" : value!.Trim();
}
