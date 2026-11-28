using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Animation;

namespace FamousMusic.Desktop.Pages;

/// <summary>
/// 加载骨架屏小工具：生成占位卡片 + 呼吸（透明度）动画。
/// 纯代码构建，避免在 XAML 里堆一堆重复的占位 Border。
/// </summary>
internal static class Skeleton
{
    /// <summary>在指定 StackPanel 里填一组歌曲网格占位卡片（默认 3 行 × 4 列）</summary>
    public static void FillSongGrid(StackPanel host, int columns = 4, int rows = 3)
    {
        host.Children.Clear();
        for (var r = 0; r < rows; r++)
        {
            var row = new StackPanel
            {
                Orientation = Orientation.Horizontal,
                Spacing = 16,
            };
            for (var c = 0; c < columns; c++) row.Children.Add(CreateCard());
            host.Children.Add(row);
        }
    }

    private static UIElement CreateCard()
    {
        var stack = new StackPanel { Width = 152, Spacing = 8 };

        stack.Children.Add(new Border
        {
            Height = 152,
            Style = ResStyle("SkeletonCardBorderStyle"),
        });

        stack.Children.Add(new Border
        {
            Width = 122,
            HorizontalAlignment = HorizontalAlignment.Left,
            Style = ResStyle("SkeletonBarBorderStyle"),
        });

        stack.Children.Add(new Border
        {
            Width = 78,
            Height = 8,
            HorizontalAlignment = HorizontalAlignment.Left,
            Background = ResBrush("AppSkeletonBarBrush"),
            CornerRadius = new CornerRadius(4),
        });

        return stack;
    }

    private static Style ResStyle(string key) => (Style)Application.Current.Resources[key];

    private static Brush ResBrush(string key) => (Brush)Application.Current.Resources[key];

    /// <summary>启动呼吸动画（0.45 ~ 0.95 透明度循环），返回 Storyboard 以便停止</summary>
    public static Storyboard Pulse(FrameworkElement element)
    {
        var storyboard = new Storyboard();
        var animation = new DoubleAnimation
        {
            From = 0.45,
            To = 0.95,
            Duration = new Duration(TimeSpan.FromMilliseconds(850)),
            AutoReverse = true,
            RepeatBehavior = RepeatBehavior.Forever,
        };

        Storyboard.SetTarget(animation, element);
        Storyboard.SetTargetProperty(animation, "Opacity");
        storyboard.Children.Add(animation);
        storyboard.Begin();
        return storyboard;
    }
}
