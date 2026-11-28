using System.Collections.ObjectModel;
using FamousMusic.Desktop.Data;
using FamousMusic.Desktop.Services;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Windows.Media.Core;
using Windows.Media.Playback;

namespace FamousMusic.Desktop.Pages;

/// <summary>
/// 联网导入歌曲页（仅管理员）。
///
/// 链路（对照 api/src/routes/import.ts 与 docs/client-contracts.md 第 4 节）：
///   GET  /admin/import/search   → 候选列表
///   POST /admin/import/preview  → 元数据 + 音源三态（ok / unavailable / error）+ 是否已在曲库
///   POST /admin/import/prepare  → 音源直链 + 预签名 PUT + 封面/歌词 key
///   客户端：流式下载音频（进度）→ PUT 直传 OSS（进度）
///   POST /admin/import/commit   → 登记入库
/// 旧后端（/prepare 返回 404）自动回退到 POST /admin/import/save（服务端中转下载）。
///
/// 试听用独立 <see cref="MediaPlayer"/>，不触碰 PlayerService，避免打断正在播放的歌。
/// </summary>
public sealed partial class ImportSongPage : PageBase
{
    private const long MaxAudioBytes = ImportTransferService.MaxAudioBytes;

    private readonly ObservableCollection<NeteaseCandidateVm> _candidates = new();
    private readonly DispatcherQueue _ui = DispatcherQueue.GetForCurrentThread();

    private NeteaseCandidateVm? _selectedCandidate;
    private ImportPreviewResponse? _preview;
    private string _lastQuery = "";

    private MediaPlayer? _listenPlayer;
    private DispatcherQueueTimer? _listenTimer;
    private bool _listening;

    private int _previewToken;
    private bool _saving;
    private CancellationTokenSource? _saveCts;

    private static readonly Brush WhiteBrush = new SolidColorBrush(Microsoft.UI.Colors.White);
    private static readonly Brush TransparentBrush = new SolidColorBrush(Microsoft.UI.Colors.Transparent);

    public ImportSongPage()
    {
        InitializeComponent();
        ResultList.ItemsSource = _candidates;
    }

    private bool IsAdmin => Session.User?.IsAdmin == 1;

    private static Brush Res(string key) => (Brush)Application.Current.Resources[key];
    private static Brush Muted => Res("AppMutedBrush");
    private static Brush Primary => Res("AppPrimaryBrush");
    private static Brush Accent => Res("AppAccentBrush");

    // ================= 生命周期 =================

    public override void OnNavigatedTo()
    {
        if (!IsAdmin)
        {
            PreviewEmptyHint.Text = "需要管理员权限才能联网导入歌曲（当前账号不是管理员）";
        }
    }

    public override void OnNavigatedFrom()
    {
        StopListening();
        try { _saveCts?.Cancel(); } catch { }
    }

    // ================= 搜索 =================

    private void SearchBox_KeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key != Windows.System.VirtualKey.Enter) return;
        e.Handled = true;
        _ = SearchAsync();
    }

    private void SearchButton_Click(object sender, RoutedEventArgs e) => _ = SearchAsync();

    private void RefreshButton_Click(object sender, RoutedEventArgs e)
    {
        if (string.IsNullOrWhiteSpace(_lastQuery))
        {
            ShowInfo(Info, "还没有搜索过，先输入关键词");
            return;
        }
        SearchBox.Text = _lastQuery;
        _ = SearchAsync();
    }

    private async Task SearchAsync()
    {
        if (!IsAdmin)
        {
            ShowInfo(Info, "需要管理员权限");
            return;
        }

        var query = SearchBox.Text.Trim();
        if (query.Length == 0)
        {
            ShowInfo(Info, "请输入搜索关键词");
            return;
        }

        _lastQuery = query;
        Info.IsOpen = false;
        ResultStatusText.Text = "";
        SearchLoadingPanel.Visibility = Visibility.Visible;

        try
        {
            var res = await Session.Api.AdminImportSearchAsync(query);

            _candidates.Clear();
            var index = 0;
            foreach (var candidate in res.Candidates)
                _candidates.Add(new NeteaseCandidateVm(candidate, index++));

            ResultStatusText.Text = _candidates.Count == 0
                ? "没有找到结果，换个关键词试试"
                : $"共 {_candidates.Count} 条结果 · 点一条预览音源" +
                  (string.IsNullOrWhiteSpace(res.Provider) ? "" : $"（来源 {res.Provider}）");

            ClearPreview();
        }
        catch (ApiException ex)
        {
            ResultStatusText.Text = "搜索失败";
            ShowError(Info, ex.Message);
        }
        catch (Exception ex)
        {
            ResultStatusText.Text = "搜索失败";
            ShowError(Info, DescribeError(ex));
        }
        finally
        {
            SearchLoadingPanel.Visibility = Visibility.Collapsed;
        }
    }

    // ================= 预览 =================

    private void ResultList_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        _selectedCandidate = ResultList.SelectedItem as NeteaseCandidateVm;
        if (_selectedCandidate == null) return;
        _ = LoadPreviewAsync(_selectedCandidate);
    }

    private async Task LoadPreviewAsync(NeteaseCandidateVm candidate)
    {
        var token = ++_previewToken;
        StopListening();
        Info.IsOpen = false;

        PreviewEmptyHint.Visibility = Visibility.Collapsed;
        PreviewPanel.Visibility = Visibility.Collapsed;
        PreviewLoadingPanel.Visibility = Visibility.Visible;

        try
        {
            var res = await Session.Api.AdminImportPreviewAsync("netease", candidate.Dto.SourceId);
            if (token != _previewToken) return;

            _preview = res;
            RenderPreview(res);
            PreviewPanel.Visibility = Visibility.Visible;
        }
        catch (Exception ex)
        {
            if (token != _previewToken) return;
            _preview = null;
            PreviewEmptyHint.Text = "获取音源信息失败：" + DescribeError(ex);
            PreviewEmptyHint.Visibility = Visibility.Visible;
            ShowError(Info, DescribeError(ex));
        }
        finally
        {
            if (token == _previewToken)
            {
                PreviewLoadingPanel.Visibility = Visibility.Collapsed;
            }
        }
    }

    private void RenderPreview(ImportPreviewResponse res)
    {
        PreviewCoverBorder.Background = CoverBrushes.ForUrl(res.CoverUrl, 300) ?? TransparentBrush;
        PreviewTitle.Text = string.IsNullOrWhiteSpace(res.Title) ? "（无标题）" : res.Title;

        var parts = new List<string> { string.IsNullOrWhiteSpace(res.Artist) ? "未知歌手" : res.Artist };
        if (!string.IsNullOrWhiteSpace(res.Album)) parts.Add(res.Album!);
        parts.Add(res.DurationMs is long ms && ms > 0 ? Format.Duration((int)(ms / 1000)) : "时长未知");
        PreviewMeta.Text = string.Join(" · ", parts);
        PreviewIdText.Text = "网易云 ID " + res.SourceId;

        // 曲库已有
        var existing = res.ExistingSongId;
        ExistingBadge.Visibility = existing != null ? Visibility.Visible : Visibility.Collapsed;
        if (existing != null) ExistingText.Text = $"曲库已有：歌曲 id {existing}，不能重复导入";

        // 音源三态（旧后端没有 audioStatus 时按 audioUrl 兜底）
        var status = res.AudioStatus;
        if (string.IsNullOrWhiteSpace(status))
            status = string.IsNullOrWhiteSpace(res.AudioUrl) ? "unavailable" : "ok";

        var brText = res.Br is int br && br > 0 ? $"{br} kbps · " : "";
        var sizeText = res.SizeBytes is long size && size > 0
            ? $"约 {size / 1024.0 / 1024.0:F1} MB"
            : "大小未知（下载时以实际为准）";

        switch (status)
        {
            case "ok":
                AudioStatusText.Text = $"✅ 有可用音源（{brText}{sizeText}）";
                AudioStatusText.Foreground = Primary;
                RetryAudioButton.Visibility = Visibility.Collapsed;
                ListenRow.Visibility = Visibility.Visible;
                SaveButton.IsEnabled = existing == null;
                SaveHintText.Text = existing != null
                    ? "曲库已有同名歌曲，保存按钮已禁用"
                    : "保存链路：下载音源 → 直传对象存储 → 登记入库（大文件可能需要几十秒）";
                break;

            case "unavailable":
                AudioStatusText.Text = "⚠️ 无可用音源（VIP/版权限制）";
                AudioStatusText.Foreground = Muted;
                RetryAudioButton.Visibility = Visibility.Collapsed;
                ListenRow.Visibility = Visibility.Collapsed;
                SaveButton.IsEnabled = false;
                SaveHintText.Text = "该歌曲没有可用音源，无法导入";
                break;

            default:
                AudioStatusText.Text = "⏱ 音源服务繁忙，请稍后重试";
                AudioStatusText.Foreground = Accent;
                RetryAudioButton.Visibility = Visibility.Visible;
                ListenRow.Visibility = Visibility.Collapsed;
                SaveButton.IsEnabled = false;
                SaveHintText.Text = string.IsNullOrWhiteSpace(res.AudioError)
                    ? "音源服务繁忙（不是没有版权），点「重试」重新获取音源"
                    : res.AudioError!;
                break;
        }

        // 进度区复位
        if (!_saving)
        {
            ProgressPanel.Visibility = Visibility.Collapsed;
            SaveProgressBar.Value = 0;
            ProgressText.Text = "";
        }
    }

    private void RetryAudioButton_Click(object sender, RoutedEventArgs e)
    {
        if (_selectedCandidate == null) return;
        _ = LoadPreviewAsync(_selectedCandidate);
    }

    private void ClearPreview()
    {
        StopListening();
        _preview = null;
        PreviewPanel.Visibility = Visibility.Collapsed;
        PreviewLoadingPanel.Visibility = Visibility.Collapsed;
        PreviewEmptyHint.Text = "在左侧搜索并选择一首歌查看音源状态";
        PreviewEmptyHint.Visibility = Visibility.Visible;

        if (ResultList.SelectedItem != null)
        {
            ResultList.SelectedItem = null;
            _selectedCandidate = null;
        }
    }

    // ================= 试听（独立 MediaPlayer） =================

    private void ListenButton_Click(object sender, RoutedEventArgs e) => ToggleListen();

    private void ToggleListen()
    {
        if (_listening)
        {
            StopListening();
            return;
        }

        var url = _preview?.AudioUrl;
        if (string.IsNullOrWhiteSpace(url)) return;

        try
        {
            StopListening();

            var player = new MediaPlayer { AutoPlay = false };
            player.MediaFailed += (_, args) =>
                _ui.TryEnqueue(() =>
                {
                    StopListening();
                    ShowInfo(Info, "试听失败：音源直链可能已失效或网络不可达");
                });
            player.MediaEnded += (_, _) => _ui.TryEnqueue(StopListening);
            player.Source = MediaSource.CreateFromUri(new Uri(url));
            player.Play();

            _listenPlayer = player;
            _listening = true;
            ListenIcon.Glyph = "\uE769";
            ListenText.Text = "停止试听";

            // 最多播 30 秒（与 Android 端一致）
            _listenTimer = _ui.CreateTimer();
            _listenTimer.Interval = TimeSpan.FromSeconds(30);
            _listenTimer.IsRepeating = false;
            _listenTimer.Tick += (_, _) => StopListening();
            _listenTimer.Start();
        }
        catch (Exception ex)
        {
            StopListening();
            ShowInfo(Info, "试听失败：" + ex.Message);
        }
    }

    private void StopListening()
    {
        _listenTimer?.Stop();
        _listenTimer = null;

        try
        {
            _listenPlayer?.Pause();
            _listenPlayer?.Dispose();
        }
        catch
        {
            // 释放失败不影响其它流程
        }

        _listenPlayer = null;
        _listening = false;
        ListenIcon.Glyph = "\uE768";
        ListenText.Text = "试听 30 秒";
    }

    // ================= 保存（下载 + 直传 + commit） =================

    private async void SaveButton_Click(object sender, RoutedEventArgs e)
    {
        if (_saving || _preview == null) return;
        if (!IsAdmin) return;

        var preview = _preview;
        if (preview.ExistingSongId != null) return;

        StopListening();
        Info.IsOpen = false;
        _saving = true;
        SaveButton.IsEnabled = false;
        CancelSaveButton.Visibility = Visibility.Visible;
        ProgressPanel.Visibility = Visibility.Visible;
        _saveCts = new CancellationTokenSource();
        var ct = _saveCts.Token;
        string? tempFile = null;

        try
        {
            // ---------- 1) prepare ----------
            SetProgress("准备中…", null, true);

            ImportPrepareResponse? prep;
            try
            {
                prep = await Session.Api.AdminImportPrepareAsync("netease", preview.SourceId);
            }
            catch (ApiException ex) when (ex.Status == 404)
            {
                // 旧后端没有 /prepare → 回退到服务端中转保存
                SetProgress("旧版服务端：正在下载并入库（可能较慢）…", null, true);
                var legacy = await Session.Api.AdminImportSaveAsync("netease", preview.SourceId, true);
                OnImported(legacy.Song);
                return;
            }

            if (prep == null || string.IsNullOrWhiteSpace(prep.AudioUrl))
                throw new ApiException("该歌曲没有可用音源（可能是 VIP 或版权限制）");

            // ---------- 2) 下载音频 ----------
            tempFile = ImportTransferService.NewTempAudioPath(prep.AudioUrl);
            SetProgress("下载音频…", 0, false);
            var download = await ImportTransferService.DownloadAsync(
                prep.AudioUrl, tempFile,
                new Progress<TransferProgress>(ReportDownloadProgress), ct);

            ct.ThrowIfCancellationRequested();

            // ---------- 3) 直传 OSS（预签名 PUT） ----------
            SetProgress("上传到服务器…", 0, false);
            await ImportTransferService.UploadFileAsync(
                prep.UploadUrl, tempFile, prep.UploadContentType,
                new Progress<TransferProgress>(ReportUploadProgress), ct);

            ct.ThrowIfCancellationRequested();

            // ---------- 4) commit ----------
            SetProgress("登记入库…", 100, true);
            var committed = await Session.Api.AdminImportCommitAsync(new ImportCommitRequest
            {
                Source = "netease",
                SourceId = preview.SourceId,
                AudioKey = prep.AudioKey,
                CoverKey = prep.CoverKey,
                LyricsKey = prep.LyricsKey,
                SizeBytes = download.Bytes > 0 ? download.Bytes : prep.SizeBytes,
            });

            OnImported(committed.Song);
        }
        catch (OperationCanceledException)
        {
            ShowInfo(Info, "已取消保存");
        }
        catch (Exception ex)
        {
            ShowError(Info, DescribeError(ex));
        }
        finally
        {
            ImportTransferService.TryDelete(tempFile);
            _saveCts?.Dispose();
            _saveCts = null;
            _saving = false;
            CancelSaveButton.Visibility = Visibility.Collapsed;
            ProgressPanel.Visibility = Visibility.Collapsed;
            SaveProgressBar.Value = 0;
            ProgressText.Text = "";

            if (_preview != null)
            {
                // 恢复按钮可用状态（失败后允许重试）
                RenderPreview(_preview);
            }
            else
            {
                SaveButton.IsEnabled = false;
            }
        }
    }

    private void CancelSaveButton_Click(object sender, RoutedEventArgs e)
    {
        try { _saveCts?.Cancel(); }
        catch { /* 忽略 */ }
    }

    private void ReportDownloadProgress(TransferProgress progress)
    {
        if (progress.Fraction is double fraction)
        {
            var total = progress.TotalMegaBytes ?? 0;
            SetProgress($"下载中 {fraction * 100:F0}%（{progress.MegaBytes:F1} / {total:F1} MB）",
                fraction * 100, false);
        }
        else
        {
            SetProgress($"下载中 {progress.MegaBytes:F1} MB（总大小未知）", null, true);
        }
    }

    private void ReportUploadProgress(TransferProgress progress)
    {
        if (progress.Fraction is double fraction)
            SetProgress($"上传中 {fraction * 100:F0}%（{progress.MegaBytes:F1} MB）", fraction * 100, false);
        else
            SetProgress($"上传中 {progress.MegaBytes:F1} MB", null, true);
    }

    private void SetProgress(string text, double? percent, bool indeterminate)
    {
        ProgressText.Text = text;
        ProgressPanel.Visibility = Visibility.Visible;
        SaveProgressBar.IsIndeterminate = indeterminate;
        if (!indeterminate && percent is double value)
            SaveProgressBar.Value = Math.Clamp(value, 0, 100);
    }

    private void OnImported(Song? song)
    {
        if (_selectedCandidate != null) _selectedCandidate.IsSaved = true;

        if (song == null)
        {
            ShowInfo(Info, "导入完成", "成功");
        }
        else
        {
            ShowInfo(Info, $"已导入：{song.Title} - {song.DisplayArtist}", "成功");
        }

        ClearPreview();
    }
}
