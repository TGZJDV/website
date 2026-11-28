using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using FamousMusic.Desktop.Data;

namespace FamousMusic.Desktop.Services;

/// <summary>传输进度（下载 / 上传共用）。<see cref="Total"/> 为 null 表示服务端没给长度。</summary>
public sealed class TransferProgress
{
    public long Bytes { get; init; }
    public long? Total { get; init; }

    /// <summary>0..1；总长未知时为 null</summary>
    public double? Fraction => Total is > 0 ? Math.Clamp((double)Bytes / Total.Value, 0, 1) : null;

    public double MegaBytes => Bytes / 1024.0 / 1024.0;

    public double? TotalMegaBytes => Total is > 0 ? Total.Value / 1024.0 / 1024.0 : null;
}

/// <summary>
/// 联网导入用的文件传输服务（客户端直传链路：下载音源 → PUT 预签名 → commit）。
///
/// 为什么不复用 <see cref="ApiClient.Http"/>：
///   * 音频动辄 5~10MB，40 秒总超时不够（慢网必挂）；这里用无限总超时 + 调用方 CancellationToken；
///   * 需要流式读写算进度，不能整块进内存（上限 100MB）；
///   * PUT 到 OSS 时不能带 Authorization（预签名 URL 自带签名），HttpClient 默认头里没有 JWT，安全。
/// </summary>
public static class ImportTransferService
{
    /// <summary>音频大小上限（与服务端 /save 的限制一致：100MB）</summary>
    public const long MaxAudioBytes = 100L * 1024 * 1024;

    private static readonly HttpClient Client = CreateClient();

    private static HttpClient CreateClient()
    {
        var handler = new HttpClientHandler
        {
            AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate,
            AllowAutoRedirect = true,
        };
        // 总超时交给 CancellationToken（下载大文件可能几十秒）
        var client = new HttpClient(handler) { Timeout = Timeout.InfiniteTimeSpan };
        client.DefaultRequestHeaders.Add("User-Agent", "FamousMusic-Desktop/1.0 (Windows)");
        return client;
    }

    /// <summary>临时音频文件路径（放在 %TEMP%\FamousMusic\import 下，调用方负责删除）</summary>
    public static string NewTempAudioPath(string? audioUrl = null)
    {
        var dir = Path.Combine(Path.GetTempPath(), "FamousMusic", "import");
        Directory.CreateDirectory(dir);
        return Path.Combine(dir, $"import-{Guid.NewGuid():N}.{GuessExtension(audioUrl)}");
    }

    /// <summary>从音源直链下载到本地临时文件（流式，边下边报进度）</summary>
    public static async Task<TransferProgress> DownloadAsync(
        string url, string destPath,
        IProgress<TransferProgress>? progress = null,
        CancellationToken ct = default)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, url);
        using var response = await Client.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, ct);
        if (!response.IsSuccessStatusCode)
            throw new ApiException($"下载音频失败（HTTP {(int)response.StatusCode}）", (int)response.StatusCode);

        var total = response.Content.Headers.ContentLength;
        if (total is > MaxAudioBytes)
            throw new ApiException("音频文件超过 100MB，暂不支持导入");

        await using var source = await response.Content.ReadAsStreamAsync(ct);
        await using var dest = new FileStream(destPath, FileMode.Create, FileAccess.Write, FileShare.None,
            bufferSize: 81920, useAsync: true);

        var buffer = new byte[81920];
        long received = 0;
        while (true)
        {
            ct.ThrowIfCancellationRequested();
            var read = await source.ReadAsync(buffer, ct);
            if (read <= 0) break;
            await dest.WriteAsync(buffer.AsMemory(0, read), ct);
            received += read;
            if (received > MaxAudioBytes) throw new ApiException("音频文件超过 100MB，暂不支持导入");
            progress?.Report(new TransferProgress { Bytes = received, Total = total });
        }

        return new TransferProgress { Bytes = received, Total = total ?? received };
    }

    /// <summary>把本地文件 PUT 到 OSS 预签名地址（流式，边传边报进度）</summary>
    public static async Task UploadFileAsync(
        string presignedUrl, string filePath, string contentType,
        IProgress<TransferProgress>? progress = null,
        CancellationToken ct = default)
    {
        await using var file = new FileStream(filePath, FileMode.Open, FileAccess.Read, FileShare.Read,
            bufferSize: 81920, useAsync: true);
        var length = file.Length;

        using var stream = new ProgressReadStream(file, length, progress);
        using var content = new StreamContent(stream);
        content.Headers.ContentType = MediaTypeHeaderValue.Parse(
            string.IsNullOrWhiteSpace(contentType) ? "audio/mpeg" : contentType);

        using var request = new HttpRequestMessage(HttpMethod.Put, presignedUrl) { Content = content };
        using var response = await Client.SendAsync(request, ct);
        if (!response.IsSuccessStatusCode)
        {
            var body = await response.Content.ReadAsStringAsync(ct);
            if (body.Length > 200) body = body[..200];
            throw new ApiException($"上传音频失败（HTTP {(int)response.StatusCode}）", (int)response.StatusCode);
        }
    }

    /// <summary>尽量删掉临时文件（失败静默）</summary>
    public static void TryDelete(string? path)
    {
        if (string.IsNullOrWhiteSpace(path)) return;
        try { if (File.Exists(path)) File.Delete(path); } catch { /* 忽略 */ }
    }

    private static string GuessExtension(string? audioUrl)
    {
        if (string.IsNullOrWhiteSpace(audioUrl)) return "mp3";
        try
        {
            var path = new Uri(audioUrl).AbsolutePath;
            var ext = Path.GetExtension(path).TrimStart('.').ToLowerInvariant();
            return ext is "mp3" or "flac" or "m4a" or "aac" or "ogg" ? ext : "mp3";
        }
        catch
        {
            return "mp3";
        }
    }

    /// <summary>读流时报告进度的包装（交给 StreamContent 后能算 Content-Length）</summary>
    private sealed class ProgressReadStream : Stream
    {
        private readonly Stream _inner;
        private readonly long _length;
        private readonly IProgress<TransferProgress>? _progress;
        private long _read;

        public ProgressReadStream(Stream inner, long length, IProgress<TransferProgress>? progress)
        {
            _inner = inner;
            _length = length;
            _progress = progress;
        }

        public override bool CanRead => true;
        public override bool CanSeek => true;
        public override bool CanWrite => false;
        public override long Length => _length;

        public override long Position
        {
            get => _inner.Position;
            set => _inner.Position = value;
        }

        public override int Read(byte[] buffer, int offset, int count)
        {
            var n = _inner.Read(buffer, offset, count);
            Report(n);
            return n;
        }

        public override async ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default)
        {
            var n = await _inner.ReadAsync(buffer, cancellationToken);
            Report(n);
            return n;
        }

        public override Task<int> ReadAsync(byte[] buffer, int offset, int count, CancellationToken cancellationToken)
            => ReadAsync(buffer.AsMemory(offset, count), cancellationToken).AsTask();

        public override long Seek(long offset, SeekOrigin origin) => _inner.Seek(offset, origin);

        public override void SetLength(long value) => throw new NotSupportedException();

        public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();

        public override void Flush() { }

        private void Report(int n)
        {
            if (n <= 0) return;
            _read += n;
            _progress?.Report(new TransferProgress { Bytes = _read, Total = _length });
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing) _inner.Dispose();
            base.Dispose(disposing);
        }
    }
}
