using FamousMusic.Desktop.Data;
using Microsoft.UI.Dispatching;
using Windows.Media.Audio;
using Windows.Media.Core;
using Windows.Media.Render;

namespace FamousMusic.Desktop.Services;

/// <summary>循环模式（与参考实现 MusicPlayer.cs 的 _loopMode 一致）</summary>
public enum LoopMode
{
    /// <summary>0 = 列表循环（顺序播完回到第一首）</summary>
    List = 0,
    /// <summary>1 = 单曲循环</summary>
    One = 1,
    /// <summary>2 = 随机播放</summary>
    Shuffle = 2,
}

/// <summary>均衡器预设</summary>
public sealed record EqPreset(string Key, string Name);

/// <summary>
/// 播放服务：用 Windows.Media.Audio.AudioGraph 播放（MediaSourceAudioInputNode → 均衡器 → 设备输出）。
///
/// 为什么从 MediaPlayer 换成 AudioGraph：
///   * Windows.Media.Playback.MediaPlayer **没有**可用的内置均衡器音效接口
///     （AddAudioEffect 只接受自定义 WinRT 音效组件）；
///   * AudioGraph 的节点支持 EffectDefinitions，可以挂 <see cref="EqualizerEffectDefinition"/>；
///   * MediaSourceAudioInputNode 能直接吃 HTTP 流（SpectrumService 已实测），且带 Seek/Position/Duration。
///
/// 对外 API 保持与旧 MediaPlayer 版本一致（事件 / 方法 / 属性全部保留），
/// 因此 UI 层（MainWindow / NowPlayingPage 等）无需改动。
///
/// 循环三态语义（和 Android 端对齐）：
///   0 列表循环：顺序播放，播完最后一首回到第一首
///   1 单曲循环：播完当前曲重新开始（手动点「下一首」仍然切歌）
///   2 随机播放：洗牌顺序播放，一轮播完才重新洗牌
/// </summary>
public sealed class PlayerService
{
    public static PlayerService Current { get; } = new();

    // ---- AudioGraph 后端 ----
    private AudioGraph? _graph;
    private MediaSourceAudioInputNode? _input;
    private AudioDeviceOutputNode? _deviceOut;
    private EqualizerEffectDefinition? _eq;
    private bool _playing;
    private bool _wantPlay;
    private int _loadGen;
    private double _volume = 0.85;
    private bool _eqInfoLogged;

    private readonly DispatcherQueue _ui;
    private readonly DispatcherQueueTimer _timer;
    private readonly List<Song> _queue = new();
    private int _index = -1;
    private bool _suppressSeek;

    /// <summary>随机播放的洗牌顺序（元素是 _queue 的下标）。仅在 Shuffle 模式下使用。</summary>
    private List<int> _shuffleOrder = new();
    private int _shufflePos = -1;

    private readonly Random _rng = new();

    public event Action<Song>? TrackChanged;
    public event Action<bool>? PlayingChanged;
    public event Action<TimeSpan, TimeSpan>? PositionChanged;

    /// <summary>循环模式变化（UI 换 glyph / tooltip）</summary>
    public event Action<LoopMode>? LoopModeChanged;

    /// <summary>均衡器预设变化</summary>
    public event Action<string>? EqChanged;

    public IReadOnlyList<Song> Queue => _queue;
    public Song? CurrentSong => _index >= 0 && _index < _queue.Count ? _queue[_index] : null;
    public int CurrentIndex => _index;
    public bool IsPlaying => _playing;

    /// <summary>当前曲目地址（HTTP 流）。频谱服务需要它重建 AudioGraph 输入。</summary>
    public Uri? CurrentUri { get; private set; }

    /// <summary>当前播放位置（供歌词 / 频谱对齐用）</summary>
    public TimeSpan Position => _input?.Position ?? TimeSpan.Zero;

    public TimeSpan Duration => _input?.Duration ?? TimeSpan.Zero;

    public LoopMode LoopMode { get; private set; } = LoopMode.List;

    /// <summary>兼容旧调用（UI 重构前使用）。等价于 LoopMode == One。</summary>
    public bool IsLoopOne => LoopMode == LoopMode.One;

    // ---- 均衡器 ----

    /// <summary>全部均衡器预设（第一个是「原声/关闭」）</summary>
    public static IReadOnlyList<EqPreset> EqPresets { get; } = new[]
    {
        new EqPreset("flat", "原声"),
        new EqPreset("pop", "流行"),
        new EqPreset("rock", "摇滚"),
        new EqPreset("jazz", "爵士"),
        new EqPreset("classical", "古典"),
        new EqPreset("bass", "低音增强"),
        new EqPreset("vocal", "人声"),
        new EqPreset("electronic", "电子"),
    };

    /// <summary>当前均衡器预设 key</summary>
    public string EqPresetKey { get; private set; } = "flat";

    /// <summary>当前预设显示名</summary>
    public string EqPresetName => EqIsCustom ? "手动" : (EqPresets.FirstOrDefault(p => p.Key == EqPresetKey)?.Name ?? "原声");

    private static string EqStorePath =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "FamousMusic", "eq_preset.txt");

    /// <summary>设置均衡器预设（立即生效并持久化）</summary>
    public void SetEqPreset(string key)
    {
        if (EqPresets.All(p => p.Key != key)) return;
        if (EqPresetKey == key && !EqIsCustom) return;
        EqPresetKey = key;
        EqIsCustom = false;
        ApplyEqBands();
        SaveEqState(key);
        Diag.Log($"EQ preset -> {key}");
        EqChanged?.Invoke(key);
    }

    // ---- 手动调节（4 段）----

    /// <summary>均衡器 4 个频段的中心频率（Hz，与系统 EqualizerEffectDefinition 的 4 段对应）</summary>
    public static readonly double[] EqBandFreqs = { 100, 800, 2000, 10000 };

    /// <summary>是否处于「手动调节」模式（非预设）</summary>
    public bool EqIsCustom { get; private set; }

    /// <summary>手动模式下的 4 段增益倍数（1.0 = 原声）</summary>
    private double[] _customGains = { 1.0, 1.0, 1.0, 1.0 };

    /// <summary>当前生效的 4 段增益倍数（给 UI 滑块回填用）：预设 → 按频段换算；手动 → 自定义值</summary>
    public double[] CurrentEqGains()
    {
        var arr = new double[4];
        for (var i = 0; i < 4; i++)
            arr[i] = EqIsCustom ? _customGains[i] : EqGainAt(EqPresetKey, EqBandFreqs[i]);
        return arr;
    }

    /// <summary>手动设置 4 段增益（倍数，0.25 ~ 2.5）。会切到「手动」模式。</summary>
    public void SetEqCustomGains(double[] gains)
    {
        if (gains.Length < 4) return;
        for (var i = 0; i < 4; i++)
            _customGains[i] = Math.Clamp(gains[i], 0.25, 2.5);
        EqIsCustom = true;
        ApplyEqBands();
        SaveEqState("custom:" + string.Join(",", _customGains.Select(g => g.ToString("0.###", System.Globalization.CultureInfo.InvariantCulture))));
        Diag.Log("EQ custom -> " + string.Join(",", _customGains.Select(g => g.ToString("0.##"))));
        EqChanged?.Invoke("custom");
    }

    /// <summary>把当前预设/手动值写回文件（下次启动恢复）</summary>
    private void SaveEqState(string text)
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(EqStorePath)!);
            File.WriteAllText(EqStorePath, text);
        }
        catch { }
    }

    /// <summary>各预设的三段增益倍数（1.0 = 原声）。按频段中心频率落到 low / mid / high。</summary>
    private static (double Low, double Mid, double High) EqCurve(string key) => key switch
    {
        "pop" => (1.25, 1.05, 1.20),
        "rock" => (1.35, 0.95, 1.30),
        "jazz" => (1.15, 1.10, 1.10),
        "classical" => (0.95, 1.00, 1.20),
        "bass" => (1.60, 0.95, 0.90),
        "vocal" => (0.85, 1.40, 1.05),
        "electronic" => (1.35, 0.90, 1.35),
        _ => (1.0, 1.0, 1.0),
    };

    private static double EqGainAt(string key, double hz)
    {
        var (low, mid, high) = EqCurve(key);
        if (hz < 220) return low;
        if (hz < 2200) return mid;
        return high;
    }

    /// <summary>把当前预设套到 EqualizerEffectDefinition 的各频段上</summary>
    private void ApplyEqBands()
    {
        if (_eq == null) return;
        try
        {
            var bands = _eq.Bands;
            if (!_eqInfoLogged)
            {
                _eqInfoLogged = true;
                Diag.Log($"EQ bands={bands.Count}: " + string.Join(" | ",
                    bands.Select(b => $"f={b.FrequencyCenter:0.#} bw={b.Bandwidth:0.#} g={b.Gain:0.###}")));
            }
            for (var i = 0; i < bands.Count; i++)
            {
                var b = bands[i];
                var g = EqIsCustom && i < _customGains.Length ? _customGains[i] : EqGainAt(EqPresetKey, b.FrequencyCenter);
                try { b.Gain = g; } catch (Exception ex) { Diag.Log($"EQ band {i} set failed: {ex.Message}"); }
            }
        }
        catch (Exception ex)
        {
            Diag.Log("EQ apply failed: " + ex.Message);
        }
    }

    // ---- 睡眠定时器「播完当前曲目停止」 ----

    public bool StopAfterCurrent { get; private set; }

    public event Action? StopAfterCurrentTriggered;

    public void SetStopAfterCurrent(bool value)
    {
        StopAfterCurrent = value;
        Diag.Log($"StopAfterCurrent -> {value}");
    }

    // ---- 循环模式展示用常量 ----

    /// <summary>0 列表 / 1 单曲 / 2 随机 的 Segoe Fluent Icons 字形</summary>
    public static readonly string[] LoopGlyphs = { "\uE8EE", "\uE8ED", "\uE8B7" };

    /// <summary>与 LoopGlyphs 对应的中文提示</summary>
    public static readonly string[] LoopTips = { "列表循环", "单曲循环", "随机播放" };

    public string LoopGlyph => LoopGlyphs[(int)LoopMode];
    public string LoopTip => LoopTips[(int)LoopMode];

    private PlayerService()
    {
        _ui = DispatcherQueue.GetForCurrentThread();

        // 读取上次的均衡器预设
        try
        {
            if (File.Exists(EqStorePath))
            {
                var saved = File.ReadAllText(EqStorePath).Trim();
                if (EqPresets.Any(p => p.Key == saved))
                {
                    EqPresetKey = saved;
                }
                else if (saved.StartsWith("custom:"))
                {
                    var parts = saved[7..].Split(',');
                    if (parts.Length >= 4)
                    {
                        for (var i = 0; i < 4; i++)
                        {
                            if (double.TryParse(parts[i], System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out var g))
                                _customGains[i] = Math.Clamp(g, 0.25, 2.5);
                            EqIsCustom = true;
                        }
                    }
                }
            }
        }
        catch { }

        _timer = _ui.CreateTimer();
        _timer.Interval = TimeSpan.FromMilliseconds(250);
        _timer.IsRepeating = true;
        _timer.Tick += (_, _) =>
        {
            PositionChanged?.Invoke(Position, Duration);
        };
    }

    public event Action<string>? Failed;

    // ================= 队列 / 切歌 =================

    /// <summary>跳转到队列中的某首并播放</summary>
    public void PlayQueue(IEnumerable<Song> songs, int startIndex)
    {
        var list = songs.ToList();
        if (list.Count == 0) return;
        _queue.Clear();
        _queue.AddRange(list);
        _index = Math.Clamp(startIndex, 0, _queue.Count - 1);
        RebuildShuffleOrder(keepCurrentFirst: true);
        LoadCurrent();
        Play();
    }

    /// <summary>把单首插到队首并播放（不走整队列，保留当前队列上下文）</summary>
    public void PlaySingle(Song song)
    {
        var existing = _queue.FindIndex(s => s.Id == song.Id);
        if (existing >= 0)
        {
            _index = existing;
            SyncShufflePosToCurrent();
            LoadCurrent();
            Play();
            return;
        }
        _queue.Insert(0, song);
        _index = 0;
        RebuildShuffleOrder(keepCurrentFirst: true);
        LoadCurrent();
        Play();
    }

    private void LoadCurrent()
    {
        var song = CurrentSong;
        if (song == null) return;
        var url = ApiClient.StreamUrl(song.Id);
        Diag.Log($"LoadCurrent id={song.Id} title={song.Title} url={url}");
        CurrentUri = new Uri(url);

        TrackChanged?.Invoke(song);
        _timer.Start();

        var gen = ++_loadGen;
        _ = LoadGraphAsync(song, CurrentUri, gen);
    }

    /// <summary>懒创建 AudioGraph + 设备输出（跨曲目复用，避免每次切歌重建 2~10 秒）</summary>
    private async Task<bool> EnsureGraphAsync(int gen)
    {
        if (_graph != null && _deviceOut != null) return true;

        var sw = System.Diagnostics.Stopwatch.StartNew();
        var create = await AudioGraph.CreateAsync(new AudioGraphSettings(AudioRenderCategory.Media));
        if (gen != _loadGen) return false;
        if (create.Status != AudioGraphCreationStatus.Success)
            throw new Exception("AudioGraph.CreateAsync: " + create.Status);
        var graph = create.Graph;

        var devRes = await graph.CreateDeviceOutputNodeAsync();
        if (gen != _loadGen) { graph.Dispose(); return false; }
        if (devRes.Status != AudioDeviceNodeCreationStatus.Success)
            throw new Exception("CreateDeviceOutputNodeAsync: " + devRes.Status);
        var deviceOut = devRes.DeviceOutputNode;
        deviceOut.OutgoingGain = _volume;

        _graph = graph;
        _deviceOut = deviceOut;
        Diag.Log($"AudioGraph ready in {sw.ElapsedMilliseconds}ms");
        return true;
    }

    /// <summary>为当前曲目创建输入节点（复用 graph）：输入 → 均衡器 → 设备输出</summary>
    private async Task LoadGraphAsync(Song song, Uri uri, int gen)
    {
        StopGraphPlayback();
        ReleaseInput();

        var sw = System.Diagnostics.Stopwatch.StartNew();
        try
        {
            if (!await EnsureGraphAsync(gen)) return;
            var graph = _graph!;
            var deviceOut = _deviceOut!;

            var nodeRes = await graph.CreateMediaSourceAudioInputNodeAsync(MediaSource.CreateFromUri(uri));
            if (gen != _loadGen) return;
            if (nodeRes.Status != MediaSourceAudioInputNodeCreationStatus.Success)
                throw new Exception("CreateMediaSourceAudioInputNodeAsync: " + nodeRes.Status);
            var input = nodeRes.Node;

            // 均衡器（每个输入节点单独挂一个 definition；失败不影响播放）
            try
            {
                var eq = new EqualizerEffectDefinition(graph);
                _eq = eq;
                ApplyEqBands();
                input.EffectDefinitions.Add(eq);
            }
            catch (Exception ex)
            {
                _eq = null;
                Diag.Log("EQ attach failed: " + ex.Message);
            }

            input.AddOutgoingConnection(deviceOut);
            input.MediaSourceCompleted += (_, _) => _ui.TryEnqueue(OnTrackCompleted);

            _input = input;

            Diag.Log($"Graph ready id={song.Id} dur={input.Duration} eq={_eq != null} ({sw.ElapsedMilliseconds}ms)");

            if (_wantPlay) StartGraphPlayback();
        }
        catch (Exception ex)
        {
            Diag.Log("AudioGraph load failed: " + ex.Message);
            try { DisposeGraph(); } catch { }
            Failed?.Invoke(ex.Message);
        }
    }

    /// <summary>丢弃旧输入节点（保留 graph/设备输出）</summary>
    private void ReleaseInput()
    {
        var old = _input;
        _input = null;
        _eq = null;
        if (old != null)
        {
            try { old.Stop(); } catch { }
            try { old.Dispose(); } catch { }
        }
    }
    private void StartGraphPlayback()
    {
        if (_graph == null || _input == null || _playing) return;
        try
        {
            _graph.Start();
            _input.Start();
            _playing = true;
            PlayingChanged?.Invoke(true);
        }
        catch (Exception ex)
        {
            Diag.Log("graph start failed: " + ex.Message);
        }
    }

    private void StopGraphPlayback()
    {
        if (!_playing) return;
        try { _input?.Stop(); _graph?.Stop(); } catch { }
        _playing = false;
        PlayingChanged?.Invoke(false);
    }

    private void DisposeGraph()
    {
        var g = _graph;
        _graph = null;
        _input = null;
        _deviceOut = null;
        _eq = null;
        if (g != null)
        {
            try { g.Stop(); } catch { }
            try { g.Dispose(); } catch { }
        }
    }

    /// <summary>当前曲目自然播完（MediaSourceCompleted → UI 线程）</summary>
    private void OnTrackCompleted()
    {
        Diag.Log("MediaEnded (AudioGraph)");
        if (StopAfterCurrent)
        {
            StopAfterCurrent = false;
            Pause();
            StopAfterCurrentTriggered?.Invoke();
            return;
        }
        if (LoopMode == LoopMode.One) { Restart(); return; }
        Next(auto: true);
    }

    public void Play()
    {
        _wantPlay = true;
        StartGraphPlayback();
    }

    public void Pause()
    {
        _wantPlay = false;
        StopGraphPlayback();
    }

    public void TogglePlay()
    {
        if (CurrentSong == null) return;
        if (IsPlaying) Pause(); else Play();
    }

    public void Restart()
    {
        if (CurrentSong == null) return;
        _suppressSeek = true;
        try { _input?.Seek(TimeSpan.Zero); } catch { }
        _suppressSeek = false;
        Play();
    }

    /// <summary>下一首。auto=true 表示由播完触发（此时随机模式下必须切歌）。</summary>
    public void Next(bool auto = false)
    {
        if (_queue.Count == 0) return;

        if (LoopMode == LoopMode.Shuffle && _queue.Count > 1)
        {
            _shufflePos++;
            if (_shufflePos >= _shuffleOrder.Count)
            {
                RebuildShuffleOrder(keepCurrentFirst: false);
                _shufflePos = 0;
            }
            _index = _shuffleOrder[Math.Clamp(_shufflePos, 0, _shuffleOrder.Count - 1)];
            LoadCurrent();
            Play();
            return;
        }

        _index = (_index + 1) % _queue.Count;
        SyncShufflePosToCurrent();
        LoadCurrent();
        Play();
    }

    public void Previous()
    {
        if (_queue.Count == 0) return;
        // 播放超过 3 秒时「上一首」先回到本曲开头（与 Android 端一致）
        if (Position > TimeSpan.FromSeconds(3)) { Restart(); return; }

        if (LoopMode == LoopMode.Shuffle && _queue.Count > 1 && _shufflePos > 0)
        {
            _shufflePos--;
            _index = _shuffleOrder[_shufflePos];
            LoadCurrent();
            Play();
            return;
        }

        _index = _index <= 0 ? _queue.Count - 1 : _index - 1;
        SyncShufflePosToCurrent();
        LoadCurrent();
        Play();
    }

    public LoopMode CycleLoopMode()
    {
        LoopMode = (LoopMode)(((int)LoopMode + 1) % 3);
        Diag.Log($"LoopMode -> {LoopMode}");

        if (LoopMode == LoopMode.Shuffle) RebuildShuffleOrder(keepCurrentFirst: true);
        else SyncShufflePosToCurrent();

        LoopModeChanged?.Invoke(LoopMode);
        return LoopMode;
    }

    public void SetLoopMode(LoopMode mode)
    {
        if (LoopMode == mode) return;
        LoopMode = mode;
        if (mode == LoopMode.Shuffle) RebuildShuffleOrder(keepCurrentFirst: true);
        else SyncShufflePosToCurrent();
        LoopModeChanged?.Invoke(mode);
    }

    public void ToggleLoopOne()
    {
        SetLoopMode(LoopMode == LoopMode.One ? LoopMode.List : LoopMode.One);
    }

    private void RebuildShuffleOrder(bool keepCurrentFirst)
    {
        if (_queue.Count == 0)
        {
            _shuffleOrder.Clear();
            _shufflePos = -1;
            return;
        }

        var order = Enumerable.Range(0, _queue.Count).ToList();
        for (var i = order.Count - 1; i > 0; i--)
        {
            var j = _rng.Next(i + 1);
            (order[i], order[j]) = (order[j], order[i]);
        }

        if (keepCurrentFirst && _index >= 0 && _index < _queue.Count)
        {
            order.Remove(_index);
            order.Insert(0, _index);
            _shufflePos = 0;
        }
        else
        {
            if (_index >= 0 && _index < _queue.Count && order.Count > 1 && order[0] == _index)
            {
                order.Remove(_index);
                order.Add(_index);
            }
            _shufflePos = -1;
        }

        _shuffleOrder = order;
    }

    private void SyncShufflePosToCurrent()
    {
        if (_shuffleOrder.Count == 0) return;
        var pos = _shuffleOrder.IndexOf(_index);
        _shufflePos = pos >= 0 ? pos : -1;
    }

    /// <summary>拖动进度条（0..1）</summary>
    public void SeekToFraction(double fraction)
    {
        if (_suppressSeek) return;
        var total = Duration;
        if (total <= TimeSpan.Zero) return;
        fraction = Math.Clamp(fraction, 0, 1);
        SeekTo(TimeSpan.FromTicks((long)(total.Ticks * fraction)));
    }

    /// <summary>按绝对时间跳转（歌词点击 / 频谱对齐用）</summary>
    public void SeekTo(TimeSpan position)
    {
        var total = Duration;
        if (total <= TimeSpan.Zero) return;
        if (position < TimeSpan.Zero) position = TimeSpan.Zero;
        if (position > total) position = total;
        try { _input?.Seek(position); } catch (Exception ex) { Diag.Log("Seek failed: " + ex.Message); }
    }

    public void SetVolume(double v)
    {
        _volume = Math.Clamp(v, 0, 1);
        try { if (_deviceOut != null) _deviceOut.OutgoingGain = _volume; } catch { }
    }
}
