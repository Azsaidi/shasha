using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Nodes;

namespace Shasha.Core;

/// <summary>
/// One thing on this device that syncs. FirstAt is its change time when a device first joins an account:
/// 0 = now (keeping the order), 1 = the account's copy wins.
/// </summary>
public sealed record SyncItem(string Id, JsonObject Data, long FirstAt);

/// <summary>One row as the server has it.</summary>
public sealed record CloudRow(string Id, JsonObject? Data, bool Deleted, long ChangedAt, string ServerAt);

/// <summary>One change to send.</summary>
public sealed record CloudChange(string Id, JsonObject? Data, bool Deleted, long ChangedAt);

public sealed class SyncRow
{
    /// <summary>Fingerprint of the data, to notice changes.</summary>
    public string H { get; set; } = "";
    /// <summary>When it changed (Unix ms).</summary>
    public long At { get; set; }
}

/// <summary>What this device knows about the account, kept on disk between runs.</summary>
public sealed class SyncState
{
    /// <summary>Playlist id on this device → its id in the account.</summary>
    public Dictionary<string, string> Profiles { get; set; } = new();
    public Dictionary<string, SyncRow> Rows { get; set; } = new();
    /// <summary>Changed here, not sent yet.</summary>
    public HashSet<string> Dirty { get; set; } = new();
    /// <summary>Deleted here, not sent yet (id → when).</summary>
    public Dictionary<string, long> Gone { get; set; } = new();
    /// <summary>The server time everything has been read up to; null until the first sync.</summary>
    public string? Cursor { get; set; }
    /// <summary>A playlist was added here: rows of it that were skipped before (it may be one that comes back) are wanted now.</summary>
    public bool ReadAll { get; set; }
    /// <summary>The <see cref="SyncEngine.Format"/> of the app that last used this.</summary>
    public int Format { get; set; }
}

/// <summary>The device's own data, as the engine needs it.</summary>
public interface ISyncLocal
{
    /// <summary>The playlists on this device, or null when they can't be read right now.</summary>
    List<Account>? Accounts(SyncState state);
    /// <summary>Everything that syncs, or null when something can't be read right now.</summary>
    List<SyncItem>? Snapshot(SyncState state);
    /// <summary>Puts changes from the account into the app's data.</summary>
    void Apply(IReadOnlyList<CloudRow> rows, SyncState state);
    /// <summary>The playlist that's open: the one to keep when two turn out to be the same.</summary>
    string? OpenAccount { get; }
    /// <summary>
    /// <paramref name="other"/> is the same login as <paramref name="keep"/>: takes over its things named in
    /// <paramref name="take"/>, drops keep's own things named in take or <paramref name="drop"/>, and removes other.
    /// Row ids are <paramref name="rid"/>'s; the state already has everything under it. Keep comes with the details
    /// it should have from now on.
    /// </summary>
    void Merge(Account keep, Account other, string rid, IReadOnlySet<string> take, IReadOnlySet<string> drop, SyncState state);
}

public interface ISyncServer
{
    Task<List<CloudRow>> Pull(string? since, int limit);
    /// <summary>Sends changes; returns the rows the server took (it skips ones older than its own).</summary>
    Task<List<CloudRow>> Push(IReadOnlyList<CloudChange> changes);
}

/// <summary>
/// Keeps the device and the account the same: finds what changed here by comparing with what was last synced,
/// and the newest change of each row wins. Same rules in the Android and iPhone apps (supabase/SYNC.md).
/// </summary>
public sealed class SyncEngine
{
    /// <summary>
    /// Goes up when the app learns a new kind of row. Rows an older version had no use for are gone from its
    /// notes, so after an update everything is read once more. 2: "hide:" and "setting:homeHidden". 3: "setting:autoTrailers".
    /// </summary>
    const int Format = 3;
    const int PageSize = 1000;
    const int PushSize = 200;

    readonly ISyncLocal _local;
    readonly ISyncServer _server;
    readonly Func<long> _now;
    readonly Action _save;
    /// <summary>Rows already handled, by server time: reading overlaps a little, so they come again.</summary>
    readonly Dictionary<string, string> _seen = new();

    public SyncState State { get; }

    public SyncEngine(SyncState state, ISyncLocal local, ISyncServer server, Func<long> now, Action save)
    {
        State = state;
        _local = local;
        _server = server;
        _now = now;
        _save = save;
        if (state.Format >= Format) return;
        state.ReadAll = true;
        state.Format = Format;
    }

    public bool HasChanges => State.Dirty.Count > 0 || State.Gone.Count > 0;

    /// <summary>All that's waiting is how far something was watched.</summary>
    public bool OnlyWatching => State.Gone.Count == 0 && State.Dirty.All(id => id.StartsWith("hist:", StringComparison.Ordinal));

    /// <summary>A playlist's id in the account, the same on every device.</summary>
    public static string ProfileId(string server, string username) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(server.ToLowerInvariant() + "\n" + username))).ToLowerInvariant()[..24];

    /// <summary>Where a playlist comes from, however it was typed: "http://Host:80/" and "host" are the same place.</summary>
    public static string Place(string server)
    {
        var s = server.Trim().ToLowerInvariant().TrimEnd('/');
        var start = s.IndexOf("://", StringComparison.Ordinal);
        var rest = start < 0 ? s : s[(start + 3)..];
        var slash = rest.IndexOf('/');
        var host = slash < 0 ? rest : rest[..slash];
        var port = s.StartsWith("https://", StringComparison.Ordinal) ? ":443" : ":80";
        return (host.EndsWith(port, StringComparison.Ordinal) ? host[..^port.Length] : host) + rest[host.Length..];
    }

    public static string LoginOf(string server, string username, string password) => Place(server) + "\n" + username + "\n" + password;
    public static string LoginOf(Account a) => LoginOf(a.Server, a.Username, a.Password);

    static string Hash(string json) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(json)))[..20];

    /// <summary>The playlist part of a row id ("fav:RID:…"), or null for rows that aren't about a playlist.</summary>
    public static string? ProfileOf(string id)
    {
        var parts = id.Split(':', 3);
        return parts.Length >= 2 && parts[0] is "profile" or "fav" or "hist" or "hide" ? parts[1] : null;
    }

    /// <summary>Whether a row missing from this device means it was deleted here.</summary>
    bool Owned(string id) =>
        ProfileOf(id) is { } rid ? State.Profiles.ContainsValue(rid) : id.StartsWith("search:", StringComparison.Ordinal);

    /// <summary>Notes what changed on this device since last time. False when the data couldn't be read.</summary>
    public bool Scan() => State.Cursor != null && Scan(first: false);

    bool Scan(bool first)
    {
        var accounts = _local.Accounts(State);
        if (accounts == null) return false;
        foreach (var acc in accounts)
        {
            if (State.Profiles.ContainsKey(acc.Id)) continue;
            var rid = ProfileId(acc.Server, acc.Username);
            for (var n = 2; State.Profiles.ContainsValue(rid); n++) rid = $"{ProfileId(acc.Server, acc.Username)}-{n}";
            State.Profiles[acc.Id] = rid;
            if (!first) State.ReadAll = true;
        }
        var items = _local.Snapshot(State);
        if (items == null) return false;
        // This device's data turned out to be missing: start over from the account's copy.
        if (!first && State.Cursor == null) return true;

        var now = _now();
        var seen = new HashSet<string>();
        var index = 0;
        foreach (var item in items)
        {
            if (!seen.Add(item.Id) || item.Id.Length > 300) continue;
            var json = item.Data.ToJsonString();
            if (json.Length > 15_000) continue;
            var h = Hash(json);
            if (State.Rows.TryGetValue(item.Id, out var row))
            {
                if (row.H == h) continue;
                row.H = h;
                row.At = Math.Max(now, row.At + 1);
            }
            else
            {
                // One ms apart, so lists ordered by time keep the order they have here.
                var at = first && item.FirstAt > 0 ? Math.Min(item.FirstAt, now) : now - index++;
                if (State.Gone.Remove(item.Id, out var gone)) at = Math.Max(at, gone + 1);
                State.Rows[item.Id] = new SyncRow { H = h, At = at };
            }
            State.Dirty.Add(item.Id);
        }
        foreach (var id in State.Rows.Keys.Where(id => !seen.Contains(id) && Owned(id)).ToList())
        {
            State.Gone[id] = Math.Max(now, State.Rows[id].At + 1);
            State.Rows.Remove(id);
            State.Dirty.Remove(id);
        }
        // Playlists removed here: their rows are marked as deleted above, so the link can go.
        var ids = accounts.Select(a => a.Id).ToHashSet();
        foreach (var gone in State.Profiles.Keys.Where(k => !ids.Contains(k)).ToList()) State.Profiles.Remove(gone);
        _save();
        return true;
    }

    /// <summary>Forgets a playlist that was removed from the account on another device.</summary>
    public static void DropProfile(SyncState state, string rid)
    {
        foreach (var key in state.Profiles.Where(p => p.Value == rid).Select(p => p.Key).ToList()) state.Profiles.Remove(key);
        foreach (var id in state.Rows.Keys.Where(id => ProfileOf(id) == rid).ToList()) state.Rows.Remove(id);
        state.Dirty.RemoveWhere(id => ProfileOf(id) == rid);
        foreach (var id in state.Gone.Keys.Where(id => ProfileOf(id) == rid).ToList()) state.Gone.Remove(id);
    }

    /// <summary>Starts over from the account's copy (this device's own data was lost).</summary>
    public static void Reset(SyncState state)
    {
        state.Rows.Clear();
        state.Dirty.Clear();
        state.Gone.Clear();
        state.Cursor = null;
    }

    /// <summary>Reads what's new in the account, then sends what's new here. False when local data couldn't be read.</summary>
    public async Task<bool> Sync()
    {
        // Changes made here get their time now, not after a slow download.
        if (State.Cursor != null && !Scan(first: false)) return false;
        // (The scan may have found this device's data missing and started over.)
        var first = State.Cursor == null;

        var (rows, cursor) = await Read(first || State.ReadAll);
        if (!first && !State.ReadAll && rows.Values.Any(NewProfile)) (rows, cursor) = await Read(true);

        // No waiting from here until the changes are in, so nothing can change in between.
        State.ReadAll = false;
        Match(rows.Values);
        if (!Scan(first)) return false;
        if (!first && State.Cursor == null) return await Sync();
        var merged = FollowMerged(rows);
        Accept(rows.Values);
        if (!first && State.Cursor == null) return await Sync();
        merged |= MergeSame();
        State.Cursor = cursor ?? CloudTime.Format(_now() - 60_000);
        _save();

        while (HasChanges)
        {
            var batch = Changes().Take(PushSize).ToList();
            if (batch.Count == 0) break;
            Sent(batch, await _server.Push(batch));
            _save();
        }
        // Things from the other copy may have been deleted in this one long ago: the account knows.
        if (!merged) return true;
        State.ReadAll = true;
        return await Sync();
    }

    /// <summary>The rows changed since last time, or all of them, and the server time they go up to.</summary>
    async Task<(Dictionary<string, CloudRow> Rows, string? Cursor)> Read(bool all)
    {
        if (all) _seen.Clear();
        var rows = new Dictionary<string, CloudRow>();
        var cursor = State.Cursor;
        var since = all || cursor == null ? null : CloudTime.Earlier(cursor, 10_000);
        while (true)
        {
            var page = await _server.Pull(since, PageSize);
            foreach (var r in page) rows[r.Id] = r;
            if (page.Count > 0) cursor = page[^1].ServerAt;
            if (page.Count < PageSize) return (rows, cursor);
            since = cursor;
        }
    }

    /// <summary>A playlist this device doesn't have.</summary>
    bool NewProfile(CloudRow r) =>
        !r.Deleted && r.Id.StartsWith("profile:", StringComparison.Ordinal) && !State.Profiles.ContainsValue(r.Id["profile:".Length..]);

    /// <summary>Everything waiting to be sent.</summary>
    public List<CloudChange> Changes()
    {
        var list = State.Gone.Select(g => new CloudChange(g.Key, null, true, g.Value)).ToList();
        if (State.Dirty.Count == 0) return list;
        var items = _local.Snapshot(State);
        if (items == null) return list;
        foreach (var item in items)
            if (State.Dirty.Contains(item.Id) && State.Rows.TryGetValue(item.Id, out var row))
                list.Add(new CloudChange(item.Id, item.Data, false, row.At));
        // Playlists first: the other devices need them for the rest.
        return list.OrderBy(c => c.Id.StartsWith("profile:", StringComparison.Ordinal) ? 0 : 1).ToList();
    }

    void Sent(List<CloudChange> batch, List<CloudRow> taken)
    {
        foreach (var r in taken) _seen[r.Id] = r.ServerAt;
        foreach (var c in batch)
        {
            // Changed again while it was being sent: it stays on the list.
            if (c.Deleted)
            {
                if (State.Gone.TryGetValue(c.Id, out var at) && at == c.ChangedAt) State.Gone.Remove(c.Id);
            }
            else if (!State.Rows.TryGetValue(c.Id, out var row) || row.At == c.ChangedAt) State.Dirty.Remove(c.Id);
        }
        // The server corrects times from a clock that runs ahead: keep the same time as the other devices.
        foreach (var r in taken)
            if (State.Rows.TryGetValue(r.Id, out var row) && !State.Dirty.Contains(r.Id) && r.ChangedAt > 0) row.At = r.ChangedAt;
    }

    /// <summary>The same IPTV login on both sides is one playlist.</summary>
    void Match(IEnumerable<CloudRow> rows)
    {
        var accounts = _local.Accounts(State);
        if (accounts == null) return;
        foreach (var r in rows)
        {
            if (r.Deleted || r.Data == null || !r.Id.StartsWith("profile:", StringComparison.Ordinal)) continue;
            var rid = r.Id["profile:".Length..];
            if (State.Profiles.ContainsValue(rid)) continue;
            var same = accounts.FirstOrDefault(a => !State.Profiles.ContainsKey(a.Id) &&
                Place(a.Server) == Place(r.Data.Text("server") ?? "") && a.Username == r.Data.Text("username"));
            if (same != null) State.Profiles[same.Id] = rid;
        }
    }

    /// <summary>
    /// The same IPTV login can be in the account twice, e.g. typed as "host" on one device and "host:80" on another.
    /// Those are one playlist: everything goes to the one with the lowest id, which every device picks.
    /// </summary>
    bool MergeSame()
    {
        for (var merged = false; ; merged = true)
        {
            var same = _local.Accounts(State)?.Where(a => State.Profiles.ContainsKey(a.Id)).GroupBy(LoginOf).FirstOrDefault(g => g.Count() > 1)?
                .OrderBy(a => State.Profiles[a.Id], StringComparer.Ordinal).ToList();
            if (same == null) return merged;
            Merge(same[0], same[1]);
        }
    }

    /// <summary>
    /// Another device merged two copies, so one of them is deleted in the account. What was only here yet
    /// goes along instead of being deleted with it.
    /// </summary>
    bool FollowMerged(Dictionary<string, CloudRow> rows)
    {
        var moved = false;
        bool Deleted(string rid) => rows.TryGetValue("profile:" + rid, out var r) && r.Deleted;
        var accounts = _local.Accounts(State);
        if (accounts == null) return false;
        foreach (var other in accounts)
        {
            if (!State.Profiles.TryGetValue(other.Id, out var rid) || !Deleted(rid)) continue;
            var here = accounts.FirstOrDefault(a => a.Id != other.Id && State.Profiles.TryGetValue(a.Id, out var id) && id != rid && !Deleted(id) && LoginOf(a) == LoginOf(other));
            var there = rows.Values.FirstOrDefault(r => NewProfile(r) && r.Data != null &&
                LoginOf(r.Data.Text("server") ?? "", r.Data.Text("username") ?? "", r.Data.Text("password") ?? "") == LoginOf(other));
            if (here != null) Merge(here, other);
            else if (there != null)
            {
                var to = there.Id["profile:".Length..];
                Rename(rid, to);
                State.Profiles[other.Id] = to;
            }
            else continue;
            moved = true;
        }
        return moved;
    }

    /// <summary>Puts everything of one playlist into another, the newest of each, and removes it. Call right after a scan.</summary>
    void Merge(Account into, Account other)
    {
        string rid = State.Profiles[into.Id], otherRid = State.Profiles[other.Id];
        // The open one stays open: what's playing or being browsed goes on undisturbed.
        var swap = _local.OpenAccount == other.Id;
        var (stays, goes) = swap ? (other, into) : (into, other);
        HashSet<string> Things(string of) => State.Rows.Keys.Where(id => ProfileOf(id) == of && !id.StartsWith("profile:", StringComparison.Ordinal)).ToHashSet();
        var others = Things(otherRid).Select(id => Moved(id, rid)).ToHashSet();
        var news = Rename(otherRid, rid);
        var ids = Things(rid);
        // What the one that stays has to get from the one that goes, and what it has that was deleted in the other copy since.
        var take = swap ? ids.Where(id => !news.Contains(id)).ToHashSet() : news;
        var drop = swap ? others.Where(id => !ids.Contains(id)).ToHashSet() : new HashSet<string>();
        State.Profiles.Remove(goes.Id);
        State.Profiles[stays.Id] = rid;
        _local.Merge(new Account { Id = stays.Id, Name = into.Name, Server = into.Server, Username = into.Username, Password = into.Password },
            goes, rid, take, drop, State);
        _save();
    }

    /// <summary>Moves the rows of one playlist to another, where they're newer. Returns the new ids of those.</summary>
    HashSet<string> Rename(string from, string to)
    {
        var now = _now();
        var news = new HashSet<string>();
        foreach (var id in State.Rows.Keys.Where(id => ProfileOf(id) == from).ToList())
        {
            State.Rows.Remove(id, out var row);
            State.Dirty.Remove(id);
            State.Gone[id] = Math.Max(now, row!.At + 1);
            if (id.StartsWith("profile:", StringComparison.Ordinal)) continue;
            var target = Moved(id, to);
            var have = State.Rows.TryGetValue(target, out var mine) ? mine.At : State.Gone.GetValueOrDefault(target, -1);
            if (row.At <= have) continue;
            State.Gone.Remove(target);
            State.Rows[target] = row;
            State.Dirty.Add(target);
            news.Add(target);
        }
        return news;
    }

    static string Moved(string id, string rid)
    {
        var parts = id.Split(':', 3);
        return $"{parts[0]}:{rid}:{(parts.Length > 2 ? parts[2] : "")}";
    }

    void Accept(IEnumerable<CloudRow> rows)
    {
        var accepted = new List<CloudRow>();
        foreach (var r in rows)
        {
            if (_seen.TryGetValue(r.Id, out var at) && at == r.ServerAt) continue;
            _seen[r.Id] = r.ServerAt;
            var mine = State.Gone.TryGetValue(r.Id, out var gone) ? gone : State.Rows.TryGetValue(r.Id, out var row) ? row.At : -1;
            if (r.ChangedAt < mine) continue;
            // Deleted there and not here anyway.
            if (r.Deleted && !State.Rows.ContainsKey(r.Id))
            {
                State.Gone.Remove(r.Id);
                continue;
            }
            State.Gone.Remove(r.Id);
            State.Dirty.Remove(r.Id);
            if (r.Deleted) State.Rows.Remove(r.Id);
            else State.Rows[r.Id] = new SyncRow { At = r.ChangedAt };
            accepted.Add(r);
        }
        if (accepted.Count == 0) return;
        _local.Apply(accepted, State);

        // Remember each row as this device now has it. One it has no use for (an unknown setting, a playlist
        // that's gone) is forgotten; one that fell off a full list counts as deleted at the next scan.
        var here = _local.Snapshot(State)?.GroupBy(i => i.Id).ToDictionary(g => g.Key, g => g.First());
        if (here == null) return;
        foreach (var r in accepted.Where(r => !r.Deleted))
        {
            if (!State.Rows.TryGetValue(r.Id, out var row)) continue;
            if (here.TryGetValue(r.Id, out var item)) row.H = Hash(item.Data.ToJsonString());
            else if (!Owned(r.Id)) State.Rows.Remove(r.Id);
        }
        Scan(first: false);
    }
}

/// <summary>The server's times: "2026-12-13T10:00:00.123456+00:00".</summary>
public static class CloudTime
{
    public static long Parse(string text) =>
        DateTimeOffset.Parse(text, System.Globalization.CultureInfo.InvariantCulture).ToUnixTimeMilliseconds();

    public static string Format(long ms) =>
        DateTimeOffset.FromUnixTimeMilliseconds(ms).UtcDateTime.ToString("yyyy-MM-dd'T'HH:mm:ss.fff'Z'", System.Globalization.CultureInfo.InvariantCulture);

    public static string Earlier(string text, long ms) => Format(Parse(text) - ms);
}

/// <summary>Reading fields other apps wrote, without trusting their types.</summary>
public static class JsonFields
{
    public static string? Text(this JsonObject o, string key)
    {
        var s = o[key] is JsonValue v ? v.TryGetValue<string>(out var t) ? t : v.ToString() : null;
        return string.IsNullOrEmpty(s) ? null : s;
    }

    public static double? Number(this JsonObject o, string key) =>
        o[key] is JsonValue v && double.TryParse(v.ToString(), System.Globalization.NumberStyles.Float,
            System.Globalization.CultureInfo.InvariantCulture, out var d) ? d : null;

    public static bool? Flag(this JsonObject o, string key) =>
        o[key] is JsonValue v && v.TryGetValue<bool>(out var b) ? b : null;

    /// <summary>Adds a field unless it's empty.</summary>
    public static JsonObject With(this JsonObject o, string key, string? value)
    {
        if (!string.IsNullOrEmpty(value)) o[key] = value.Replace("\0", "");
        return o;
    }

    public static JsonObject With(this JsonObject o, string key, long? value)
    {
        if (value is > 0) o[key] = value.Value;
        return o;
    }
}
