# How Shasha accounts sync

Optional: without an account the apps keep everything on the device, as before.

Everything that syncs is one row in `sync_items` (see `schema.sql`). All three apps read and write the
same rows, so **a change here has to be made in all of them**:

- Windows: `windows/Shasha/Core/SyncEngine.cs`, `CloudApi.cs`, `Cloud.cs`
- Android: `app/.../data/SyncEngine.kt`, `CloudApi.kt`, `Cloud.kt`
- iPhone: `ios/Shasha/Data/SyncEngine.swift`, `CloudAPI.swift`, `Cloud.swift`

## Rows

| id | data |
| --- | --- |
| `profile:<rid>` | `name, server, username, password` |
| `fav:<rid>:<LIVE/MOVIE/SERIES>:<stream id>` | `name, icon, categoryId, ext, rating, added, year` |
| `hist:<rid>:<LIVE/MOVIE/EPISODE>:<stream id>` | `title, subtitle, image, ext, seriesId, seriesName, pos, dur, finished, upNext, at` |
| `hide:<rid>:<LIVE/MOVIE/SERIES>:<stream id>` | as `fav:`; a title kept off Home (an episode goes by its series) |
| `search:<lowercase text>` | `text` |
| `clarity:<series/movie/live>:<id>` | `off` or `dialogue, air, treble, mud, focus, tame, balance` |
| `setting:<name>` | `value` |

- `rid` names an IPTV playlist on every device: the first 24 hex digits of
  SHA-256(`lowercase server` + newline + `username`) when it was first added. Editing a playlist keeps its rid.
- `pos` and `dur` are **seconds**, `at` is Unix milliseconds. Empty fields are left out.
- Favourites, hidden titles and searches are ordered by `changed_at`, newest first.
- Settings: `hideAdult` (bool), `downloadWhileWatching` (bool), `autoRefreshDays` (int), `favouriteSort`
  (`NAME, NAME_DESC, NEWEST, OLDEST`), `homeRows` (comma separated `CONTINUE, FAVOURITE_CHANNELS, FAVOURITE_VOD,
  RECENT_CHANNELS, NEW_MOVIES, NEW_SERIES`), `homeHidden` (the rows Home doesn't show, named the same way; empty
  text when it shows them all), `autoPip` (bool, phones), `autoTrailers` (bool). Things that belong to one device (language,
  player, stream format, rotation, downloads) don't sync.

## Rules

- Each app keeps a fingerprint of every row it last synced, and finds changes by comparing. A row that was
  synced and is gone from the device was deleted by the person, so **data that can't be read must stop the
  sync, never look empty**.
- The newest `changed_at` wins, checked on the device and again by the database trigger.
- The first sync on a device merges both sides. For playlists and settings the account's copy wins.
- A row an app doesn't know is left alone, and forgotten. So **when an app learns a new kind of row, its `FORMAT`
  (in the sync engine) goes up**: the first sync after the update then reads everything once more.
