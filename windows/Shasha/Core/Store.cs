using System.IO;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Shasha.Core;

public sealed class Settings
{
    public string Language { get; set; } = L10n.System;
    public string? CurrentAccountId { get; set; }
    /// <summary>"ts", "m3u8" or "auto" (VLC plays both; TS is usually the most reliable).</summary>
    public string LiveFormat { get; set; } = "ts";
    public bool HideAdult { get; set; } = true;
    /// <summary>On 1-connection plans: still try to download while something plays.</summary>
    public bool DownloadWhileWatching { get; set; } = true;
    /// <summary>Start a film's or series' trailer by itself, without sound, when its page opens.</summary>
    public bool AutoTrailers { get; set; } = true;
    public int AutoRefreshDays { get; set; } = 7;
    public Dictionary<string, string> Sorts { get; set; } = new();
    /// <summary>Home row order (HomeRow names); null means the default order.</summary>
    public List<string>? HomeRows { get; set; }
    /// <summary>Rows not shown on Home (HomeRow names).</summary>
    public List<string> HomeHidden { get; set; } = new();
    /// <summary>How favourites are listed (a FavouriteSort name); null means A–Z.</summary>
    public string? FavouriteSort { get; set; }
    /// <summary>"Clearer sound" level per series/film/channel.</summary>
    public Dictionary<string, int> Clarity { get; set; } = new();
    /// <summary>The Sound sliders per series/film/channel; null means off.</summary>
    public Dictionary<string, Shasha.Player.ClaritySettings?> ClaritySettings { get; set; } = new();
    public List<string> Searches { get; set; } = new();
    public string? DownloadsFolder { get; set; }
    public int Volume { get; set; } = 100;
    public double WindowWidth { get; set; } = 1280;
    public double WindowHeight { get; set; } = 800;
    public bool WindowMaximized { get; set; }
}

/// <summary>Favourites, watch history, what's hidden from Home and the refresh date for one account.</summary>
public sealed class AccountData
{
    public List<StreamItem> Favourites { get; set; } = new();
    public List<WatchEntry> History { get; set; } = new();
    /// <summary>Films, series and channels the person doesn't want on Home.</summary>
    public List<StreamItem> Hidden { get; set; } = new();
    public DateTime? LastRefresh { get; set; }
}

/// <summary>Everything saved on disk, under %LOCALAPPDATA%\Shasha.</summary>
public static class Store
{
    public static readonly string Root =
#if DEBUG
        Environment.GetEnvironmentVariable("SHASHA_DATA") ??
#endif
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Shasha");
    static readonly string SettingsFile = Path.Combine(Root, "settings.json");
    static readonly string AccountsFile = Path.Combine(Root, "accounts.json");
    static readonly string AccountsDir = Path.Combine(Root, "accounts");
    public static readonly string CacheDir = Path.Combine(Root, "cache");

    public static readonly JsonSerializerOptions Json = new()
    {
        WriteIndented = false,
        Converters = { new JsonStringEnumConverter() },
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
    };

    public static Settings Settings { get; private set; } = new();

    public static void Load()
    {
        Directory.CreateDirectory(Root);
        Directory.CreateDirectory(AccountsDir);
        Settings = Read<Settings>(SettingsFile) ?? new Settings();
    }

    static T? Read<T>(string path)
    {
        try { return File.Exists(path) ? JsonSerializer.Deserialize<T>(File.ReadAllText(path), Json) : default; }
        catch { return default; }
    }

    static readonly object WriteLock = new();

    static void Write<T>(string path, T value)
    {
        try
        {
            var text = JsonSerializer.Serialize(value, Json);
            lock (WriteLock)
            {
                Directory.CreateDirectory(Path.GetDirectoryName(path)!);
                var tmp = path + ".tmp";
                File.WriteAllText(tmp, text);
                File.Move(tmp, path, true);
            }
        }
        catch { /* Saving is best-effort. */ }
    }

    /// <summary>Something that may sync was saved.</summary>
    public static event Action? Saved;

    public static void SaveSettings()
    {
        Write(SettingsFile, Settings);
        Saved?.Invoke();
    }

    static readonly string CloudFile = Path.Combine(Root, "cloud.json");

    /// <summary>The Shasha account signed in here and what has synced; null without one.</summary>
    public static CloudData? Cloud
    {
        get => Read<CloudData>(CloudFile);
        set
        {
            if (value != null) Write(CloudFile, value);
            else try { File.Delete(CloudFile); } catch { }
        }
    }

    public static string DownloadsFolder
    {
        get
        {
            var folder = Settings.DownloadsFolder;
            if (string.IsNullOrWhiteSpace(folder))
                folder = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyVideos), "Shasha");
            Directory.CreateDirectory(folder);
            return folder;
        }
        set
        {
            Settings.DownloadsFolder = value;
            SaveSettings();
        }
    }

    // Accounts

    public static List<Account> Accounts
    {
        get => Read<List<Account>>(AccountsFile) ?? new List<Account>();
        set
        {
            Write(AccountsFile, value);
            Saved?.Invoke();
        }
    }

    /// <summary>The playlists, or null when the file is missing or can't be read (syncing mustn't take that for "all deleted").</summary>
    public static List<Account>? ReadableAccounts(out bool missing)
    {
        missing = !File.Exists(AccountsFile);
        return missing ? null : Read<List<Account>>(AccountsFile);
    }

    public static void Upsert(Account account)
    {
        var list = Accounts;
        var i = list.FindIndex(a => a.Id == account.Id);
        if (i >= 0) list[i] = account; else list.Add(account);
        Accounts = list;
    }

    public static void Remove(Account account)
    {
        Accounts = Accounts.Where(a => a.Id != account.Id).ToList();
        if (Settings.CurrentAccountId == account.Id)
        {
            Settings.CurrentAccountId = null;
            SaveSettings();
        }
        lock (WriteLock)
        {
            Data.Remove(account.Id);
            try { File.Delete(DataFile(account.Id)); } catch { }
        }
        CatalogCache.Clear(account.Id);
    }

    /// <summary>What was last saved, per account: the files are written in the background, so they can be a moment behind.</summary>
    static readonly Dictionary<string, AccountData> Data = new();

    static string DataFile(string id) => Path.Combine(AccountsDir, id + ".json");

    static AccountData Copy(AccountData data) =>
        new() { Favourites = data.Favourites.ToList(), History = data.History.Select(h => h.Copy()).ToList(), Hidden = data.Hidden.ToList(), LastRefresh = data.LastRefresh };

    public static AccountData LoadAccountData(string id) => ReadableAccountData(id, out _) ?? new AccountData();

    /// <summary>An account's data, or null when there is none (missing) or it can't be read right now.</summary>
    public static AccountData? ReadableAccountData(string id, out bool missing)
    {
        lock (WriteLock)
        {
            missing = false;
            if (Data.TryGetValue(id, out var saved)) return Copy(saved);
            missing = !File.Exists(DataFile(id));
            return missing ? null : Read<AccountData>(DataFile(id));
        }
    }

    public static void SaveAccountData(string id, AccountData data)
    {
        lock (WriteLock) Data[id] = Copy(data);
        Task.Run(() =>
        {
            // Whatever is newest by now, so writes finishing out of order can't bring back old data.
            lock (WriteLock)
                if (Data.TryGetValue(id, out var latest)) Write(DataFile(id), latest);
        });
        Saved?.Invoke();
    }

    // Settings helpers

    public static string Sort(ContentType type) => Settings.Sorts.TryGetValue(type.ToString(), out var s) ? s : "default";

    public static void SetSort(ContentType type, string value)
    {
        Settings.Sorts[type.ToString()] = value;
        SaveSettings();
    }

    /// <summary>Clearer sound for a series / film / channel (null = off). Older 1/2 levels become the presets.</summary>
    public static Shasha.Player.ClaritySettings? Clarity(string key)
    {
        if (Settings.ClaritySettings.TryGetValue(key, out var s)) return s?.Upgraded();
        return (Settings.Clarity.TryGetValue(key, out var v) ? v : 0) switch
        {
            1 => Shasha.Player.ClaritySettings.Clearer,
            2 => Shasha.Player.ClaritySettings.MuchClearer,
            _ => null,
        };
    }

    public static void SetClarity(string key, Shasha.Player.ClaritySettings? settings)
    {
        Settings.ClaritySettings[key] = settings;
        Settings.Clarity.Remove(key);
        SaveSettings();
    }
}

/// <summary>Channel, film and series lists saved on disk so the app opens instantly.</summary>
public static class CatalogCache
{
    static string File(string accountId, ContentType type) => Path.Combine(Store.CacheDir, accountId, type.ToString().ToLowerInvariant() + ".json");

    public static Library? Load(string accountId, ContentType type)
    {
        try
        {
            var path = File(accountId, type);
            if (!System.IO.File.Exists(path)) return null;
            using var stream = System.IO.File.OpenRead(path);
            return JsonSerializer.Deserialize<Library>(stream, Store.Json);
        }
        catch { return null; }
    }

    public static void Save(string accountId, ContentType type, Library library)
    {
        try
        {
            var path = File(accountId, type);
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            using var stream = System.IO.File.Create(path + ".tmp");
            JsonSerializer.Serialize(stream, library, Store.Json);
            stream.Close();
            System.IO.File.Move(path + ".tmp", path, true);
        }
        catch { }
    }

    public static void Clear(string accountId)
    {
        try { Directory.Delete(Path.Combine(Store.CacheDir, accountId), true); } catch { }
    }
}
