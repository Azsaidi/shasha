# How Shasha accounts sync

Optional: without an account the apps keep everything on the device, as before.

Everything that syncs is one row in `sync_items` (see `schema.sql`). All three apps read and write the
same rows, so **a change here has to be made in all of them**:

- Windows: `windows/Shasha/Core/SyncEngine.cs`, `CloudApi.cs`, `CloudLive.cs`, `Cloud.cs`
- Android: `app/.../data/SyncEngine.kt`, `CloudApi.kt`, `CloudLive.kt`, `Cloud.kt`
- iPhone: `ios/Shasha/Data/SyncEngine.swift`, `CloudAPI.swift`, `CloudLive.swift`, `Cloud.swift`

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

## When

Leaving one device and going on with another has to work at once:

- Sent: 0.3 s after a change; how far a video was watched every 15 s while it plays, and **at once** when it's
  paused, left, finished or switched, or the app is left (`sendNow`).
- Heard: while the app is on screen it listens on the person's own private Realtime channel
  (`sync:<user id>`, see `live.sql`). A message there only says that something changed, and which run of an app
  saved it (the `x-shasha-device` header); the app then syncs. Without that connection it looks every 15 s.
- Before playing something, the player waits for a sync that's due, 1.5 s at most (`Ready`).
- A player only saves its place when it has moved: one left paused must not beat a newer place from another
  device. Played on after a pause, it goes to that newer place.

## Rules

- Each app keeps a fingerprint of every row it last synced, and finds changes by comparing. A row that was
  synced and is gone from the device was deleted by the person, so **data that can't be read must stop the
  sync, never look empty**.
- The newest `changed_at` wins, checked on the device and again by the database trigger.
- The first sync on a device merges both sides. For playlists and settings the account's copy wins.
- A row an app doesn't know is left alone, and forgotten. So **when an app learns a new kind of row, its `FORMAT`
  (in the sync engine) goes up**: the first sync after the update then reads everything once more.
- **The same IPTV login is one playlist**, also when its server was typed in two ways (with or without `http://`,
  a final `/` or the usual port). Two of them in an account become one (`mergeSame`): everything goes to the lowest
  rid, the newest of each row wins and keeps its time, and the other rid's rows are deleted. What's open stays open.
  A device that still has the deleted one moves its own data over the same way (`followMerged`).

## Devices

- Every sign-in is a session on the server (`devices.sql`). The apps put their device's name on it (`note_device`,
  when they open and every 30 minutes), and the account page lists them (`my_devices`) and signs one or all others
  out (`sign_out_device`).
- A signed-out device can't read or write rows from that moment. It's told by `{"check": true}` on the live channel,
  or finds out by itself the next time it opens. `device_signed_out` tells it that this was done from another device:
  then it removes the account's playlists, favourites and history from itself. When a sign-in ended for another
  reason (a new password), everything stays and the app asks to sign in again.
- Changing the password (account page) signs in with the current one, then sets the new one. The server ends every
  other session, so that device goes on with the new sign-in and the others ask to sign in again.
- **Signing a TV in from a phone**: the TV's sign-in page shows a QR code, the address of a page it serves on the local
  network (`PhoneLogin.kt`). Shasha on a phone scans it, gets a one-time ticket for its own account from the Edge
  Function `tv-sign-in`, and posts it to the TV (`ticket=…`), which trades it for a session of its own. The page's
  `<meta name=shasha-tv>` has the TV's name; without it the TV's Shasha is too old.
- Without `devices.sql` on the server the apps work as usual and show no list.
