// A tiny Xtream Codes server with freely licensed content only, so App Review (and anyone trying
// Shasha) can sign in without an IPTV subscription.
//   Server:   https://lrxiwqbwarfczjcimjto.supabase.co/functions/v1/xtream-demo
//   Username: demo      Password: shasha
// Films: the Blender Foundation's open movies (CC BY), from archive.org and blender.org.
// Channels: public HLS test streams (Blender films and Apple's test pattern).
// Streams answer with a redirect to the real file; posters come through here because Wikimedia
// turns away image loaders that don't name themselves.

const USER = "demo", PASS = "shasha";
const ADDED = "1765843200"; // 16 Dec 2025
const commons = (file: string) => `https://commons.wikimedia.org/wiki/Special:FilePath/${file}?width=500`;

type Film = { id: number; tmdb: string; name: string; year: string; secs: number; url: string; ext: string;
  poster: string; director: string; cast: string; genre: string; rating: string; plot: string };
const FILMS: Film[] = [
  { id: 1, tmdb: "10378", name: "Big Buck Bunny", year: "2008", secs: 596, ext: "mp4", poster: "Big_buck_bunny_poster_big.jpg",
    url: "https://archive.org/download/BigBuckBunny_124/Content/big_buck_bunny_720p_surround.mp4",
    director: "Sacha Goedegebure", cast: "", genre: "Animation, Comedy", rating: "6.4",
    plot: "A giant rabbit with a heart bigger than himself gets even with three bullying rodents. An open movie by the Blender Foundation (CC BY 3.0)." },
  { id: 2, tmdb: "9761", name: "Elephants Dream", year: "2006", secs: 653, ext: "mp4", poster: "ElephantsDreamPoster.jpg",
    url: "https://archive.org/download/ElephantsDream/ed_1024_512kb.mp4",
    director: "Bassam Kurdali", cast: "Tygo Gernandt, Cas Jansen", genre: "Animation, Science Fiction", rating: "5.6",
    plot: "Two men explore a strange machine that only one of them seems to see. The first open movie by the Blender Foundation (CC BY 2.5)." },
  { id: 3, tmdb: "45745", name: "Sintel", year: "2010", secs: 888, ext: "mp4", poster: "Sintel_poster.jpg",
    url: "https://archive.org/download/Sintel/sintel-2048-surround.mp4",
    director: "Colin Levy", cast: "Halina Reijn, Thom Hoffman", genre: "Animation, Fantasy", rating: "7.0",
    plot: "A lonely young woman searches far and wide for the baby dragon she once rescued. An open movie by the Blender Foundation (CC BY 3.0)." },
  { id: 4, tmdb: "133701", name: "Tears of Steel", year: "2012", secs: 734, ext: "mov", poster: "Tos-poster.png",
    url: "https://download.blender.org/demo/movies/ToS/tears_of_steel_720p.mov",
    director: "Ian Hubert", cast: "Derek de Lint, Sergio Hasselbaink, Rogier Schippers, Vanja Rukavina", genre: "Science Fiction", rating: "5.9",
    plot: "In a future Amsterdam, scientists try to save the world from robots by replaying a painful breakup. An open movie by the Blender Foundation (CC BY 3.0)." },
];
const CHANNELS = [
  { id: 1, name: "Big Buck Bunny (test stream)", url: "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8", poster: FILMS[0].poster },
  { id: 2, name: "Tears of Steel (test stream)", url: "https://demo.unified-streaming.com/k8s/features/stable/video/tears-of-steel/tears-of-steel.ism/.m3u8", poster: FILMS[3].poster },
  { id: 3, name: "Apple test pattern", url: "https://devstreaming-cdn.apple.com/videos/streaming/examples/img_bipbop_adv_example_fmp4/master.m3u8", poster: "" },
  { id: 4, name: "Apple test pattern 16:9", url: "https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_16x9/bipbop_16x9_variant.m3u8", poster: "" },
];
// The series: the four films in the order they were made, as one season.
const SERIES_ID = 1;
const EPISODES = [FILMS[1], FILMS[0], FILMS[2], FILMS[3]].map((f, i) => ({ id: 101 + i, n: i + 1, film: f }));

const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), {
  status, headers: { "Content-Type": "application/json", "Access-Control-Allow-Origin": "*", "Cache-Control": "no-store" },
});
const hms = (s: number) => [Math.floor(s / 3600), Math.floor(s / 60) % 60, s % 60].map((n) => String(n).padStart(2, "0")).join(":");

Deno.serve(async (req: Request) => {
  const url = new URL(req.url);
  // The public address of this function, whatever the gateway calls it inside.
  const fnBase = `https://${url.host}/functions/v1/xtream-demo`;
  const img = (file: string) => file ? `${fnBase}/img/${encodeURIComponent(file)}` : "";
  const m = url.pathname.match(/\/(player_api\.php|get\.php|movie|series|live|img)(\/.*)?$/);
  const route = m?.[1] ?? "";
  const rest = m?.[2] ?? "";

  // Posters, fetched with a name Wikimedia accepts.
  if (route === "img") {
    const file = decodeURIComponent(rest.slice(1));
    if (!/^[\w.\-]+$/.test(file)) return new Response("Not found", { status: 404 });
    const r = await fetch(commons(file), { headers: { "User-Agent": "Shasha/1.1 (IPTV player app; demo playlist)" } });
    if (!r.ok) return new Response("Not found", { status: 404 });
    return new Response(r.body, { headers: { "Content-Type": r.headers.get("Content-Type") ?? "image/jpeg", "Cache-Control": "public, max-age=604800" } });
  }

  // Streams: /movie/user/pass/1.mp4 → the real file.
  if (route === "movie" || route === "series" || route === "live") {
    const p = rest.match(/^\/([^/]+)\/([^/]+)\/(\d+)(\.\w+)?$/);
    if (!p || p[1] !== USER || p[2] !== PASS) return new Response("Forbidden", { status: 403 });
    const id = Number(p[3]);
    const target = route === "movie" ? FILMS.find((f) => f.id === id)?.url
      : route === "series" ? EPISODES.find((e) => e.id === id)?.film.url
      : CHANNELS.find((c) => c.id === id)?.url;
    if (!target) return new Response("Not found", { status: 404 });
    return new Response(null, { status: 302, headers: { Location: target, "Cache-Control": "no-store" } });
  }

  if (route !== "player_api.php") return new Response("Shasha demo playlist", { status: 404 });

  const ok = url.searchParams.get("username") === USER && url.searchParams.get("password") === PASS;
  const action = url.searchParams.get("action");
  if (!ok) return action ? json([]) : json({ user_info: { auth: 0 } });

  switch (action) {
    case null:
      return json({
        user_info: {
          username: USER, password: PASS, message: "Shasha demo playlist", auth: 1, status: "Active",
          exp_date: "4102444800", is_trial: "0", active_cons: "0", created_at: ADDED, max_connections: "4",
          allowed_output_formats: ["m3u8", "ts"],
        },
        server_info: {
          url: url.host, port: "443", https_port: "443", server_protocol: "https", rtmp_port: "0",
          timezone: "UTC", timestamp_now: Math.floor(Date.now() / 1000), time_now: new Date().toISOString().slice(0, 19).replace("T", " "),
        },
      });
    case "get_live_categories": return json([{ category_id: "1", category_name: "Test streams", parent_id: 0 }]);
    case "get_vod_categories": return json([{ category_id: "10", category_name: "Blender open movies", parent_id: 0 }]);
    case "get_series_categories": return json([{ category_id: "20", category_name: "Blender open movies", parent_id: 0 }]);
    case "get_live_streams":
      return json(CHANNELS.map((c, i) => ({
        num: i + 1, name: c.name, stream_type: "live", stream_id: c.id, stream_icon: img(c.poster), epg_channel_id: null,
        added: ADDED, category_id: "1", custom_sid: "", tv_archive: 0, direct_source: "", tv_archive_duration: 0,
      })));
    case "get_vod_streams":
      return json(FILMS.map((f, i) => ({
        num: i + 1, name: f.name, stream_type: "movie", stream_id: f.id, stream_icon: img(f.poster), rating: f.rating,
        rating_5based: Number(f.rating) / 2, added: ADDED, is_adult: "0", category_id: "10", container_extension: f.ext,
        custom_sid: "", direct_source: "", year: f.year, tmdb: f.tmdb,
      })));
    case "get_vod_info": {
      const f = FILMS.find((x) => String(x.id) === url.searchParams.get("vod_id"));
      if (!f) return json({ info: [], movie_data: {} });
      return json({
        info: {
          name: f.name, tmdb_id: f.tmdb, movie_image: img(f.poster), cover_big: img(f.poster), plot: f.plot, genre: f.genre,
          director: f.director, cast: f.cast, actors: f.cast, releasedate: `${f.year}-01-01`, rating: f.rating,
          duration: hms(f.secs), duration_secs: f.secs, youtube_trailer: "",
        },
        movie_data: { stream_id: f.id, name: f.name, added: ADDED, category_id: "10", container_extension: f.ext, custom_sid: "", direct_source: "" },
      });
    }
    case "get_series":
      return json([{
        num: 1, name: "Blender Open Movies", series_id: SERIES_ID, cover: img(FILMS[2].poster),
        plot: "The Blender Foundation's open movies, made in the open and shared under Creative Commons, one per episode.",
        cast: "", director: "", genre: "Animation", releaseDate: "2006-03-24", last_modified: ADDED, rating: "6.5",
        rating_5based: 3.3, category_id: "20", youtube_trailer: "", episode_run_time: "12",
      }]);
    case "get_series_info": {
      if (url.searchParams.get("series_id") !== String(SERIES_ID)) return json({ seasons: [], info: {}, episodes: {} });
      return json({
        seasons: [{ season_number: 1, name: "Season 1", episode_count: EPISODES.length, cover: img(FILMS[2].poster) }],
        info: {
          name: "Blender Open Movies", cover: img(FILMS[2].poster), genre: "Animation", releaseDate: "2006-03-24", rating: "6.5",
          plot: "The Blender Foundation's open movies, made in the open and shared under Creative Commons, one per episode.",
        },
        episodes: {
          "1": EPISODES.map((e) => ({
            id: String(e.id), episode_num: e.n, title: e.film.name, container_extension: e.film.ext, season: 1, added: ADDED,
            info: { plot: e.film.plot, movie_image: img(e.film.poster), duration: hms(e.film.secs), duration_secs: e.film.secs, releasedate: `${e.film.year}-01-01` },
          })),
        },
      });
    }
    case "get_short_epg":
    case "get_simple_data_table":
      return json({ epg_listings: [] });
    default:
      return json([]);
  }
});
