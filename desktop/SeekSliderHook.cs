using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;

namespace FamousMusic.Desktop;

/// <summary>
/// 进度条（Slider）拖动修复。
///
/// 背景：WinUI 3 的 Slider 内部由 Thumb 接管指针：
///   * Thumb 在 PointerPressed 时把事件标成 Handled → XAML 里普通挂的 PointerPressed 收不到；
///   * 拖动中 Slider 自己会 CapturePointer，可能触发 PointerCaptureLost，若直接当成"松开"会把
///     _userSeeking 过早清掉，随后 250ms 的自动刷新又把滑块拉回原位。
///
/// 这里同时接两套信号：
///   1) Slider 上的 PointerPressed/Released/Canceled（handledEventsToo:true，能收到被 Handled 的）
///   2) 模板里 Thumb 的 DragStarted / DragCompleted（最可靠，和 Slider 内部用的是同一套）
/// CaptureLost 只在「指针已不在按下状态」时才算松开。
/// </summary>
internal static class SeekSliderHook
{
    public static void Attach(Slider slider, Action onStart, Action onEnd)
    {
        var pressed = new Microsoft.UI.Xaml.Input.PointerEventHandler((_, _) => onStart());
        var released = new Microsoft.UI.Xaml.Input.PointerEventHandler((_, _) => onEnd());

        slider.AddHandler(UIElement.PointerPressedEvent, pressed, true);
        slider.AddHandler(UIElement.PointerReleasedEvent, released, true);
        slider.AddHandler(UIElement.PointerCanceledEvent, released, true);
        slider.AddHandler(UIElement.PointerCaptureLostEvent, new Microsoft.UI.Xaml.Input.PointerEventHandler((_, e) =>
        {
            // 拖动中 Thumb 会捕获指针：此时 pointer 仍处于按下状态（IsInContact=true），
            // 这属于正常捕获转移，不是松开；只有指针真的离开才算结束。
            if (!e.Pointer.IsInContact) onEnd();
        }), true);

        slider.Loaded += (_, _) =>
        {
            var thumb = FindThumb(slider);
            if (thumb == null) return;
            thumb.DragStarted += (_, _) => onStart();
            thumb.DragCompleted += (_, _) => onEnd();
        };
    }

    private static Thumb? FindThumb(DependencyObject root)
    {
        var count = VisualTreeHelper.GetChildrenCount(root);
        for (var i = 0; i < count; i++)
        {
            var child = VisualTreeHelper.GetChild(root, i);
            if (child is Thumb t) return t;
            var nested = FindThumb(child);
            if (nested != null) return nested;
        }
        return null;
    }
}
