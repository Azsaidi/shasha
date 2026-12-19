using System.IO;
using System.Net.Http;
using System.Net;
using System.Net.Sockets;
using System.Text;

namespace Shasha.Core;

/// <summary>
/// The live channel kept on this PC as it plays, for pausing, the 30 s instant replay and recording.
///
/// The channel is received into a file (one connection: plans often allow only one), and VLC plays that
/// file through a small server on this PC, from wherever it's told to: near the end is live, further
/// back is a replay. VLC can pause because the channel goes on into the file meanwhile. A recording is
/// the part of the file between pressing Record and Stop.
/// </summary>
public static class LiveBuffer
{
    /// <summary>Kept to this size (about an hour of HD) unless recording; then it starts over.</summary>
    const long MaxBytes = 2_000L << 20;

    static readonly object Lock = new();
    static readonly string Folder = Path.Combine(Path.GetTempPath(), "Shasha");
    static string _path = "";
    static FileStream? _out;
    static TcpListener? _listener;
    static int _port;
    /// <summary>Changes with each channel (and each start-over), so old connections end.</summary>
    static int _generation;
    static Task? _reader;
    static string? _url;

    public static string? Channel { get; private set; }
    /// <summary>Bytes in the file (since it last started over).</summary>
    public static long Written { get; private set; }
    /// <summary>Where VLC is reading the file.</summary>
    public static long ServingAt { get; private set; }
    /// <summary>The channel stopped coming (out of tries): VLC is told the stream ended.</summary>
    public static bool GaveUp { get; private set; }

    static long _receivedMs;
    static long _receivingSince;
    static long _recordFrom = -1;
    public static bool Recording => _recordFrom >= 0;

    /// <summary>Bytes per second of the channel, once a few seconds are in.</summary>
    public static double ByteRate
    {
        get
        {
            lock (Lock)
            {
                var ms = _receivedMs + (_receivingSince > 0 ? Environment.TickCount64 - _receivingSince : 0);
                return ms < 3000 || Written <= 0 ? 0 : Written * 1000.0 / ms;
            }
        }
    }


    /// <summary>
    /// Starts keeping the channel (a new file for a new channel) and returns the address VLC plays it
    /// from; null when this can't run (VLC then plays the channel directly).
    /// </summary>
    public static string? Start(string channelKey, string url)
    {
        try
        {
            EnsureServer();
            if (Channel != channelKey || _reader == null || GaveUp)
            {
                Reset();
                lock (Lock)
                {
                    Channel = channelKey;
                    _url = url;
                    Directory.CreateDirectory(Folder);
                    _path = Path.Combine(Folder, $"live-{Environment.ProcessId}.ts");
                    _out = new FileStream(_path, FileMode.Create, FileAccess.Write, FileShare.ReadWrite | FileShare.Delete);
                }
                StartReader();
                return UrlAt(0);
            }
            return LiveUrl();
        }
        catch (Exception e)
        {
            Trace.Write("live buffer: couldn't start " + e.Message);
            Reset();
            return null;
        }
    }

    /// <summary>Plays from a byte of the file.</summary>
    public static string UrlAt(long offset) =>
        $"http://127.0.0.1:{_port}/{_generation}/{Math.Clamp(offset, 0, Written) / 188 * 188}.ts";

    /// <summary>Near the end: live (a couple of seconds back, so the picture starts at once).</summary>
    public static string LiveUrl() => UrlAt(Written - (long)(ByteRate * 3));

    /// <summary>The byte of the file an address from <see cref="UrlAt"/> plays from.</summary>
    public static long OffsetIn(string url) =>
        long.TryParse(url[(url.LastIndexOf('/') + 1)..].Replace(".ts", ""), out var at) ? at : 0;

    /// <summary>Stops keeping the channel and deletes the file.</summary>
    public static void Reset()
    {
        lock (Lock)
        {
            _generation++;
            _reader = null;
            _url = null;
            try { _out?.Dispose(); } catch { }
            _out = null;
            if (_path.Length > 0) try { File.Delete(_path); } catch { }
            Written = 0;
            ServingAt = 0;
            GaveUp = false;
            _receivedMs = 0;
            _receivingSince = 0;
            _recordFrom = -1;
            Channel = null;
        }
    }

    static void Receiving(bool on)
    {
        var now = Environment.TickCount64;
        if (on) _receivingSince = now;
        else if (_receivingSince > 0) { _receivedMs += now - _receivingSince; _receivingSince = 0; }
    }

    // MARK: Receiving

    /// <summary>No overall time limit: the channel streams for as long as it's watched.</summary>
    static readonly HttpClient Client = Http.Create(Timeout.InfiniteTimeSpan);

    static void StartReader()
    {
        lock (Lock) StartReaderLocked(_url!);
    }

    static async Task Read(string url, int generation)
    {
        // The stream itself: an HLS playlist (.m3u8) can't be kept like this, its TS twin can.
        if (url.EndsWith(".m3u8", StringComparison.OrdinalIgnoreCase)) url = url[..^5] + ".ts";
        var failures = 0;
        var everReceived = false;
        var buffer = new byte[1 << 16];
        // Never came: the provider doesn't offer the channel this way (VLC then plays it directly).
        while (generation == _generation && failures < (everReceived ? 8 : 6))
        {
            try
            {
                using var req = new HttpRequestMessage(HttpMethod.Get, url);
                req.Headers.TryAddWithoutValidation("User-Agent", Http.UserAgent);
                using var connect = new CancellationTokenSource(TimeSpan.FromSeconds(20));
                using var res = await Client.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, connect.Token);
                if (!res.IsSuccessStatusCode) throw new IOException("HTTP " + (int)res.StatusCode);
                using var input = await res.Content.ReadAsStreamAsync();
                lock (Lock) Receiving(true);
                while (generation == _generation)
                {
                    // A channel that stalls for 20 s counts as dropped.
                    using var wait = new CancellationTokenSource(TimeSpan.FromSeconds(20));
                    var n = await input.ReadAsync(buffer, wait.Token);
                    if (n <= 0) break;
                    Append(buffer, n, generation);
                    failures = 0;
                    everReceived = true;
                }
            }
            catch (Exception e)
            {
                failures++;
                Trace.Write($"live buffer: receiving failed ({failures}) {e.Message}");
                // The connection VLC just let go may not be closed yet (one-connection plans).
                await Task.Delay(1500);
            }
            finally
            {
                lock (Lock) Receiving(false);
            }
        }
        lock (Lock) if (generation == _generation) GaveUp = true;
    }

    static void Append(byte[] buffer, int count, int generation)
    {
        lock (Lock)
        {
            if (generation != _generation || _out == null) return;
            if (Written + count > MaxBytes && _recordFrom < 0 && Written - ServingAt < (long)(ByteRate * 60))
            {
                // Full: start over (not while recording or playing well behind). VLC's connection ends
                // and the player picks the channel up again.
                _generation++;
                _out.SetLength(0);
                _out.Position = 0;
                Written = 0;
                ServingAt = 0;
                _receivedMs = 0;
                _receivingSince = Environment.TickCount64;
                var url = _url;
                // This reader belongs to the old generation now: hand over to a new one.
                if (url != null) { _reader = null; StartReaderLocked(url); }
                return;
            }
            try
            {
                _out.Write(buffer, 0, count);
                _out.Flush();
                Written += count;
            }
            catch { /* disk full: keep playing without it */ }
        }
    }

    /// <summary>
    /// The channel dropped: receive it again into the same file (what was kept, and a recording, carry
    /// on). False when it isn't kept or never came this way (then VLC plays it directly).
    /// </summary>
    public static bool Resume(string channelKey, string url)
    {
        lock (Lock)
        {
            if (Channel != channelKey || _out == null || Written == 0) return false;
            _generation++; // the old reader stops
            GaveUp = false;
            _url = url;
            StartReaderLocked(url);
            return true;
        }
    }

    static void StartReaderLocked(string url)
    {
        var generation = _generation;
        _reader = Task.Run(() => Read(url, generation));
    }

    // MARK: Recording

    /// <summary>From [offset]: the picture on screen, not the newest data (some seconds ahead of it).</summary>
    public static void StartRecording(long offset)
    {
        lock (Lock) _recordFrom = Math.Clamp(offset, 0, Written) / 188 * 188;
    }

    /// <summary>Copies the recorded part to [dest] (in the background); false when nothing was recorded.</summary>
    public static Func<string, bool>? TakeRecording(long end)
    {
        long from, until;
        string path;
        lock (Lock)
        {
            from = _recordFrom;
            _recordFrom = -1;
            until = Math.Clamp(end, 0, Written) / 188 * 188;
            // Less than expected came in meanwhile (the channel dropped): everything from the start.
            if (until - from < 188 * 1000) until = Written / 188 * 188;
            path = _path;
            if (from < 0 || until - from < 188 * 1000) return null;
            try { _out?.Flush(true); } catch { }
        }
        // Opened now: still readable if the channel changes and the file is deleted meanwhile.
        FileStream src;
        try { src = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete); }
        catch { return null; }
        return dest =>
        {
            try
            {
                using (src)
                using (var dst = new FileStream(dest, FileMode.Create, FileAccess.Write))
                {
                    src.Position = from;
                    var buf = new byte[1 << 16];
                    var left = until - from;
                    while (left > 0)
                    {
                        var n = src.Read(buf, 0, (int)Math.Min(buf.Length, left));
                        if (n <= 0) break;
                        dst.Write(buf, 0, n);
                        left -= n;
                    }
                }
                return new FileInfo(dest).Length > 0;
            }
            catch (Exception e)
            {
                Trace.Write("live buffer: saving the recording failed " + e.Message);
                return false;
            }
        };
    }

    // MARK: The server VLC plays from

    static void EnsureServer()
    {
        if (_listener != null) return;
        var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        _port = ((IPEndPoint)listener.LocalEndpoint).Port;
        _listener = listener;
        new Thread(() =>
        {
            while (true)
            {
                TcpClient client;
                try { client = listener.AcceptTcpClient(); }
                catch { return; }
                new Thread(() => Serve(client)) { IsBackground = true, Name = "live-buffer-serve" }.Start();
            }
        }) { IsBackground = true, Name = "live-buffer-server" }.Start();
    }

    static void Serve(TcpClient client)
    {
        using (client)
        {
            try
            {
                client.NoDelay = true;
                var stream = client.GetStream();
                // "GET /<generation>/<byte>.ts HTTP/1.1" and headers, up to the blank line.
                var request = new StringBuilder();
                var one = new byte[1];
                while (request.Length < 8192 && !request.ToString().EndsWith("\r\n\r\n"))
                {
                    if (stream.Read(one, 0, 1) <= 0) return;
                    request.Append((char)one[0]);
                }
                var path = request.ToString().Split(' ').ElementAtOrDefault(1) ?? "";
                var parts = path.Trim('/').Split('/');
                if (parts.Length != 2 || !int.TryParse(parts[0], out var generation) ||
                    !long.TryParse(Path.GetFileNameWithoutExtension(parts[1]), out var position) || generation != _generation)
                {
                    stream.Write(Encoding.ASCII.GetBytes("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"));
                    return;
                }
                stream.Write(Encoding.ASCII.GetBytes("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n"));
                using var file = new FileStream(_path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
                file.Position = position;
                var buf = new byte[1 << 16];
                var idle = 0;
                while (generation == _generation)
                {
                    var available = Written - position;
                    if (available > 0)
                    {
                        var n = file.Read(buf, 0, (int)Math.Min(buf.Length, available));
                        if (n > 0)
                        {
                            stream.Write(buf, 0, n);
                            position += n;
                            ServingAt = position;
                            idle = 0;
                            continue;
                        }
                    }
                    // Caught up: wait for more, unless the channel stopped coming.
                    if (GaveUp || idle > 30_000) return;
                    Thread.Sleep(40);
                    idle += 40;
                }
            }
            catch { /* VLC closed the connection */ }
        }
    }
}
