using Microsoft.UI.Xaml;

namespace FamousMusic.Desktop;

public partial class App : Application
{
    private Window? _window;

    /// <summary>把异常连同 Message / InnerException 一起写到 %LOCALAPPDATA%\FamousMusic\crash.log。
    /// XamlParseException 的**具体行号只在 Message 里**（ToString 只有堆栈），所以必须单独记 Message。</summary>
    private static void LogCrash(string tag, Exception? ex)
    {
        try
        {
            var dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "FamousMusic");
            Directory.CreateDirectory(dir);
            var sb = new System.Text.StringBuilder();
            sb.AppendLine($"[{DateTime.Now:yyyy-MM-dd HH:mm:ss}] ==== {tag} ====");
            var cur = ex;
            var depth = 0;
            while (cur != null && depth < 6)
            {
                sb.AppendLine($"--- level {depth} ({cur.GetType().FullName}) ---");
                sb.AppendLine($"Message: {cur.Message}");
                sb.AppendLine($"HResult: 0x{cur.HResult:X8}");
                sb.AppendLine(cur.StackTrace ?? "(no stack)");
                cur = cur.InnerException;
                depth++;
            }
            sb.AppendLine();
            File.AppendAllText(Path.Combine(dir, "crash.log"), sb.ToString());
        }
        catch { }
    }

    public App()
    {
        InitializeComponent();
        UnhandledException += (_, e) =>
        {
            LogCrash("UnhandledException", e.Exception);
        };
    }

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        try
        {
            _window = new MainWindow();
            _window.Activate();
        }
        catch (Exception ex)
        {
            LogCrash("OnLaunched/MainWindow", ex);
            throw;
        }
    }
}
