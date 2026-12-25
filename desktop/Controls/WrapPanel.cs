using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.Foundation;

namespace FamousMusic.Desktop.Controls;

/// <summary>
/// 简单的流式换行面板（WinUI 没有内置 WrapPanel），用于逐词歌词：
/// 子元素从左到右排满后换行，并且**每一行都水平居中**（对齐手机端 FlowRow 的 Arrangement.Center）。
/// </summary>
public sealed class WrapPanel : Panel
{
    public double HorizontalSpacing { get; set; } = 0;
    public double VerticalSpacing { get; set; } = 0;

    private List<List<UIElement>> BuildRows(double width, out List<double> rowWidths, out List<double> rowHeights)
    {
        var rows = new List<List<UIElement>>();
        rowWidths = new List<double>();
        rowHeights = new List<double>();
        if (width <= 0 || double.IsInfinity(width)) width = 800;

        var cur = new List<UIElement>();
        double curW = 0, curH = 0;

        foreach (var child in Children)
        {
            var w = child.DesiredSize.Width;
            var h = child.DesiredSize.Height;
            var addW = cur.Count == 0 ? w : w + HorizontalSpacing;

            if (cur.Count > 0 && curW + addW > width)
            {
                rows.Add(cur);
                rowWidths.Add(curW);
                rowHeights.Add(curH);
                cur = new List<UIElement>();
                curW = 0;
                curH = 0;
            }

            curW += cur.Count == 1 ? w : w + HorizontalSpacing;
            cur.Add(child);
            if (h > curH) curH = h;
        }

        if (cur.Count > 0)
        {
            rows.Add(cur);
            rowWidths.Add(curW);
            rowHeights.Add(curH);
        }
        return rows;
    }

    protected override Size MeasureOverride(Size availableSize)
    {
        var width = availableSize.Width;
        if (double.IsInfinity(width) || width <= 0) width = 800;

        foreach (var child in Children)
            child.Measure(new Size(double.PositiveInfinity, double.PositiveInfinity));

        var rows = BuildRows(width, out _, out var heights);
        double total = 0;
        for (var i = 0; i < rows.Count; i++)
            total += heights[i] + (i > 0 ? VerticalSpacing : 0);
        return new Size(width, total);
    }

    protected override Size ArrangeOverride(Size finalSize)
    {
        var rows = BuildRows(finalSize.Width, out var widths, out var heights);
        double y = 0;
        for (var r = 0; r < rows.Count; r++)
        {
            var x = Math.Max(0, (finalSize.Width - widths[r]) / 2);
            foreach (var child in rows[r])
            {
                child.Arrange(new Rect(x, y, child.DesiredSize.Width, child.DesiredSize.Height));
                x += child.DesiredSize.Width + HorizontalSpacing;
            }
            y += heights[r] + VerticalSpacing;
        }
        return finalSize;
    }
}
