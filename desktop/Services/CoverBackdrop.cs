using System.Net.Http;
using FamousMusic.Desktop.Data;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.Graphics.Imaging;
using Windows.Storage.Streams;

namespace FamousMusic.Desktop.Services;

/// <summary>
/// 正在播放页背景：把当前歌曲封面缩小到 48×48 → 做几遍 box blur → 编码成 PNG 当作整页背景。
/// 48px 的小图铺满整页本来就会被双线性放大成很柔的虚化效果，再叠加一层模糊就更像「背景虚化」。
/// 按 songId + coverKey 缓存，切回同一首不重复算。
/// </summary>
public static class CoverBackdrop
{
    private static readonly HttpClient Http = new() { Timeout = TimeSpan.FromSeconds(15) };
    private static readonly Dictionary<string, BitmapImage> Cache = new();
    private const int W = 48, H = 48;

    public static async Task<BitmapImage?> GetAsync(Song song)
    {
        var url = ApiClient.CoverUrl(song);
        if (string.IsNullOrWhiteSpace(url)) return null;
        var key = song.Id + "|" + (song.CoverKey ?? "");
        lock (Cache) { if (Cache.TryGetValue(key, out var hit)) return hit; }

        try
        {
            var bytes = await Http.GetByteArrayAsync(url);

            using var ras = new InMemoryRandomAccessStream();
            using (var dw = new DataWriter(ras.GetOutputStreamAt(0)))
            {
                dw.WriteBytes(bytes);
                await dw.StoreAsync();
                await dw.FlushAsync();
                dw.DetachStream();
            }
            ras.Seek(0);

            var decoder = await BitmapDecoder.CreateAsync(ras);
            var transform = new BitmapTransform
            {
                ScaledWidth = W,
                ScaledHeight = H,
                InterpolationMode = BitmapInterpolationMode.Fant,
            };
            var pd = await decoder.GetPixelDataAsync(
                BitmapPixelFormat.Bgra8,
                BitmapAlphaMode.Premultiplied,
                transform,
                ExifOrientationMode.IgnoreExifOrientation,
                ColorManagementMode.DoNotColorManage);
            var pix = pd.DetachPixelData();
            Blur(pix, W, H, 2);

            using var outStream = new InMemoryRandomAccessStream();
            var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, outStream);
            encoder.SetPixelData(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Premultiplied, W, H, 96, 96, pix);
            await encoder.FlushAsync();
            outStream.Seek(0);

            var bmp = new BitmapImage();
            await bmp.SetSourceAsync(outStream);
            lock (Cache) Cache[key] = bmp;
            return bmp;
        }
        catch (Exception ex)
        {
            Diag.Log("CoverBackdrop failed: " + ex);
            return null;
        }
    }

    /// <summary>简单 box blur（5×5 均值，水平 + 垂直各一遍，重复 passes 次）</summary>
    private static void Blur(byte[] p, int w, int h, int passes)
    {
        var tmp = new byte[p.Length];
        for (var pass = 0; pass < passes; pass++)
        {
            for (var y = 0; y < h; y++)
                for (var x = 0; x < w; x++)
                    for (var c = 0; c < 4; c++)
                    {
                        int sum = 0, n = 0;
                        for (var dx = -2; dx <= 2; dx++)
                        {
                            var xx = Math.Clamp(x + dx, 0, w - 1);
                            sum += p[(y * w + xx) * 4 + c];
                            n++;
                        }
                        tmp[(y * w + x) * 4 + c] = (byte)(sum / n);
                    }

            for (var y = 0; y < h; y++)
                for (var x = 0; x < w; x++)
                    for (var c = 0; c < 4; c++)
                    {
                        int sum = 0, n = 0;
                        for (var dy = -2; dy <= 2; dy++)
                        {
                            var yy = Math.Clamp(y + dy, 0, h - 1);
                            sum += tmp[(yy * w + x) * 4 + c];
                            n++;
                        }
                        p[(y * w + x) * 4 + c] = (byte)(sum / n);
                    }
        }
    }
}
