using Microsoft.UI.Dispatching;

namespace FamousMusic.Desktop.Services;

/// <summary>睡眠定时器模式</summary>
public enum SleepTimerMode
{
    /// <summary>未启用</summary>
    None = 0,
    /// <summary>倒计时（到点暂停播放）</summary>
    Countdown = 1,
    /// <summary>播完当前曲目停止（暂停播放，不清队列）</summary>
    EndOfTrack = 2,
}

/// <summary>
/// 睡眠定时器（对照 Android 端 playback/SleepTimerStore.kt 的语义）。
///
/// 行为：
///   * 倒计时：15 / 30 / 45 / 60 / 90 分钟，每秒广播 <see cref="Changed"/> 供 UI 显示「还剩 mm:ss」；
///     到点调 <see cref="PlayerService.Pause"/> —— **只暂停，不清队列**，方便用户继续听。
///   * 播完当前曲目停止：设置 <see cref="PlayerService.StopAfterCurrent"/>，播完自动暂停；
///     由 <see cref="PlayerService.StopAfterCurrentTriggered"/> 回调复位。
///   * 切歌 / 手动暂停 **不影响** 倒计时（简单实现：定时器独立跑）。
///   * 不持久化（App 重启即失效，与 Android 版一致）。
///
/// 定时器跑在 UI 线程的 DispatcherQueue 上（<see cref="Attach"/> 由 MainWindow 在启动时注入），
/// 因此 <see cref="Changed"/> 事件可以直接更新界面控件。
/// </summary>
public sealed class SleepTimerService
{
    public static SleepTimerService Current { get; } = new();

    /// <summary>可选倒计时分钟数（UI 直接取，别硬编码）</summary>
    public static readonly int[] MinuteOptions = { 15, 30, 45, 60, 90 };

    private readonly object _gate = new();

    private DispatcherQueueTimer? _timer;
    private bool _attached;

    private SleepTimerMode _mode = SleepTimerMode.None;
    private DateTimeOffset _deadline;

    private SleepTimerService() { }

    /// <summary>主窗口启动时注入 UI 队列；重复调用无副作用</summary>
    public static void Attach(DispatcherQueue ui)
    {
        Current.AttachCore(ui);
    }

    private void AttachCore(DispatcherQueue ui)
    {
        if (_attached) return;
        _attached = true;
        try
        {
            _timer = ui.CreateTimer();
            _timer.Interval = TimeSpan.FromSeconds(1);
            _timer.IsRepeating = true;
            _timer.Tick += (_, _) => Tick();
            PlayerService.Current.StopAfterCurrentTriggered += OnStopAfterCurrent;
        }
        catch (Exception ex)
        {
            Diag.Log("SleepTimer Attach 失败: " + ex.Message);
        }
    }

    private DispatcherQueueTimer? Timer => _timer;

    /// <summary>状态变化（模式切换 / 每秒倒计时刷新）。UI 线程回调。</summary>
    public event Action? Changed;

    /// <summary>倒计时到点（true）。已自动复位为 None。UI 线程回调。</summary>
    public event Action? Fired;

    public SleepTimerMode Mode
    {
        get { lock (_gate) return _mode; }
    }

    public bool IsActive => Mode != SleepTimerMode.None;

    /// <summary>倒计时剩余时间；非倒计时模式返回 null</summary>
    public TimeSpan? Remaining
    {
        get
        {
            lock (_gate)
            {
                if (_mode != SleepTimerMode.Countdown) return null;
                var left = _deadline - DateTimeOffset.Now;
                return left < TimeSpan.Zero ? TimeSpan.Zero : left;
            }
        }
    }

    /// <summary>倒计时剩余时间的展示文本（mm:ss / h:mm:ss）</summary>
    public string RemainingText
    {
        get
        {
            var r = Remaining;
            if (r == null) return "";
            var t = r.Value;
            // 向上取整到秒，避免显示 14:59 后立刻变 14:58 的跳变观感
            if (t.TotalSeconds > 0 && t.Milliseconds > 0)
                t = TimeSpan.FromSeconds(Math.Ceiling(t.TotalSeconds));
            return Format.Clock(t);
        }
    }

    /// <summary>启动倒计时（分钟）。已启用时会覆盖旧设置。</summary>
    public void StartMinutes(int minutes)
    {
        minutes = Math.Clamp(minutes, 1, 600);
        lock (_gate)
        {
            // 从「播完当前曲目」切到倒计时，先撤销前者
            if (_mode == SleepTimerMode.EndOfTrack)
                PlayerService.Current.SetStopAfterCurrent(false);

            _mode = SleepTimerMode.Countdown;
            _deadline = DateTimeOffset.Now.AddMinutes(minutes);
        }

        Timer?.Start();
        Diag.Log($"SleepTimer countdown {minutes}min");
        Changed?.Invoke();
    }

    /// <summary>播完当前曲目停止</summary>
    public void StartEndOfTrack()
    {
        lock (_gate) _mode = SleepTimerMode.EndOfTrack;
        PlayerService.Current.SetStopAfterCurrent(true);
        Diag.Log("SleepTimer endOfTrack");
        Changed?.Invoke();
    }

    /// <summary>取消定时（两种模式都复位）</summary>
    public void Cancel()
    {
        var wasEnd = false;
        lock (_gate)
        {
            wasEnd = _mode == SleepTimerMode.EndOfTrack;
            _mode = SleepTimerMode.None;
        }

        if (wasEnd) PlayerService.Current.SetStopAfterCurrent(false);
        Timer?.Stop();
        Diag.Log("SleepTimer cancel");
        Changed?.Invoke();
    }

    private void Tick()
    {
        SleepTimerMode mode;
        lock (_gate) mode = _mode;
        if (mode != SleepTimerMode.Countdown)
        {
            Timer?.Stop();
            return;
        }

        if ((Remaining ?? TimeSpan.Zero) <= TimeSpan.Zero)
        {
            lock (_gate) _mode = SleepTimerMode.None;
            Timer?.Stop();
            // 到点只暂停，不 Stop、不清队列（用户手动点播放可继续）
            PlayerService.Current.Pause();
            Diag.Log("SleepTimer fired -> pause");
            Changed?.Invoke();
            Fired?.Invoke();
            return;
        }

        Changed?.Invoke();
    }

    private void OnStopAfterCurrent()
    {
        // 播放器已自行暂停并复位 StopAfterCurrent，这里只清定时器状态
        lock (_gate)
        {
            if (_mode == SleepTimerMode.EndOfTrack) _mode = SleepTimerMode.None;
        }
        Timer?.Stop();
        Changed?.Invoke();
        Fired?.Invoke();
    }
}
