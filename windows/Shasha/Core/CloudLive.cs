using System.IO;
using System.Net.WebSockets;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Shasha.Core;

/// <summary>
/// Hears at once that another device changed something in the account (supabase/live.sql). Only says that
/// something changed; a sync then reads it. Keeps trying to connect until stopped. UI thread only.
/// </summary>
public sealed class CloudLive
{
    static readonly TimeSpan Beat = TimeSpan.FromSeconds(25);
    /// <summary>The server answers every beat: this long without a word and the connection is dead.</summary>
    static readonly TimeSpan Silence = TimeSpan.FromSeconds(60);

    readonly CloudApi _api;
    readonly string _url, _key;
    /// <summary>Connected (something may have been missed before), or another device saved something.</summary>
    readonly Action _news;
    /// <summary>A device was signed out, maybe this one.</summary>
    readonly Action _check;
    CancellationTokenSource? _stop;

    /// <summary>Connected: changes elsewhere are heard at once.</summary>
    public bool On { get; private set; }

    public CloudLive(CloudApi api, string url, string key, Action news, Action check)
    {
        _api = api;
        _url = "ws" + url.TrimEnd('/')["http".Length..];
        _key = key;
        _news = news;
        _check = check;
    }

    public void Start()
    {
        if (_stop != null) return;
        _stop = new CancellationTokenSource();
        _ = Run(_stop.Token);
    }

    public void Stop()
    {
        _stop?.Cancel();
        _stop = null;
        On = false;
    }

    async Task Run(CancellationToken stop)
    {
        var fails = 0;
        while (!stop.IsCancellationRequested)
        {
            var joined = false;
            try { await Listen(() => { joined = true; On = true; _news(); }, stop); }
            catch (Exception e) { if (!stop.IsCancellationRequested && fails < 4) Trace.Write("live: " + e.Message); }
            if (stop.IsCancellationRequested) return;
            On = false;
            fails = joined ? 0 : fails + 1;
            try { await Task.Delay(TimeSpan.FromSeconds(Math.Min(60, 1 << Math.Min(fails, 6))), stop); }
            catch (OperationCanceledException) { return; }
        }
    }

    /// <summary>One connection, until it ends.</summary>
    async Task Listen(Action joined, CancellationToken stop)
    {
        if (_api.Login is not { } login) return;
        var token = await _api.AccessToken();
        var topic = "realtime:sync:" + login.UserId;
        using var ws = new ClientWebSocket();
        using (var limit = CancellationTokenSource.CreateLinkedTokenSource(stop))
        {
            limit.CancelAfter(TimeSpan.FromSeconds(15));
            await ws.ConnectAsync(new Uri($"{_url}/realtime/v1/websocket?apikey={Uri.EscapeDataString(_key)}&vsn=1.0.0"), limit.Token);
        }

        var count = 1;
        Task Send(string to, string name, JsonObject payload) => ws.SendAsync(Encoding.UTF8.GetBytes(new JsonObject
        {
            ["topic"] = to, ["event"] = name, ["payload"] = payload, ["ref"] = (count++).ToString(), ["join_ref"] = "1",
        }.ToJsonString()), WebSocketMessageType.Text, true, stop);

        await Send(topic, "phx_join", new JsonObject
        {
            ["config"] = new JsonObject
            {
                ["broadcast"] = new JsonObject { ["ack"] = false, ["self"] = false },
                ["presence"] = new JsonObject { ["enabled"] = false },
                ["private"] = true,
            },
            ["access_token"] = token,
        });

        var heard = Environment.TickCount64;
        using var over = CancellationTokenSource.CreateLinkedTokenSource(stop);
        async Task KeepAlive()
        {
            try
            {
                while (true)
                {
                    await Task.Delay(Beat, over.Token);
                    if (Environment.TickCount64 - heard > Silence.TotalMilliseconds) break;
                    await Send("phoenix", "heartbeat", new JsonObject());
                    // The sign-in is renewed every hour: the connection needs the new one too.
                    var fresh = await _api.AccessToken();
                    if (fresh == token) continue;
                    token = fresh;
                    await Send(topic, "access_token", new JsonObject { ["access_token"] = token });
                }
            }
            catch (Exception) { }
            if (!over.IsCancellationRequested) ws.Abort();
        }
        _ = KeepAlive();

        try
        {
            var buffer = new byte[16 * 1024];
            while (true)
            {
                using var text = new MemoryStream();
                WebSocketReceiveResult part;
                do
                {
                    part = await ws.ReceiveAsync(buffer, stop);
                    if (part.MessageType == WebSocketMessageType.Close) return;
                    text.Write(buffer, 0, part.Count);
                }
                while (!part.EndOfMessage);
                heard = Environment.TickCount64;

                JsonObject? m;
                try { m = JsonNode.Parse(text.ToArray()) as JsonObject; } catch (JsonException) { continue; }
                if (m == null || m.Text("topic") != topic) continue;
                var payload = m["payload"] as JsonObject;
                switch (m.Text("event"))
                {
                    case "phx_reply" when m.Text("ref") == "1":
                        if (payload?.Text("status") != "ok") throw new InvalidOperationException("refused " + payload?["response"]?.ToJsonString());
                        joined();
                        break;
                    case "broadcast" when payload?.Text("event") == "changed":
                        var about = payload["payload"] as JsonObject;
                        if (about?.Flag("check") == true) _check();
                        else if (about?.Text("from") != _api.Device) _news();
                        break;
                    case "phx_close" or "phx_error":
                        return;
                }
            }
        }
        finally { over.Cancel(); }
    }
}
