// Read-only relay to PublicMetaDB's skip times (intro, recap, credits), so the app never carries
// the PublicMetaDB key (a secret here: PMDB_KEY). Only GET, only numbers: nothing can be changed
// through it.
//   GET /functions/v1/skips?tmdb_id=603&media_type=movie
//   GET /functions/v1/skips?tmdb_id=1405&media_type=tv&season=1&episode=2
// Answers PublicMetaDB's JSON ({ items: [...] }), or { items: [] } when there's nothing.

const headers = {
  "Content-Type": "application/json",
  "Access-Control-Allow-Origin": "*",
  // Times rarely change: phones and TVs can keep the answer for a day.
  "Cache-Control": "public, max-age=86400",
};

const empty = (status = 200) => new Response(JSON.stringify({ items: [] }), { status, headers });

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response(null, { headers: { ...headers, "Access-Control-Allow-Headers": "*" } });
  if (req.method !== "GET") return empty(405);
  const key = Deno.env.get("PMDB_KEY");
  if (!key) return empty();

  const url = new URL(req.url);
  const id = url.searchParams.get("tmdb_id") ?? "";
  const type = url.searchParams.get("media_type") ?? "";
  const season = url.searchParams.get("season");
  const episode = url.searchParams.get("episode");
  const number = /^[0-9]{1,9}$/;
  if (!number.test(id) || (type !== "movie" && type !== "tv")) return empty(400);
  if (type === "tv" && !(season && episode && number.test(season) && number.test(episode))) return empty(400);

  const query = new URLSearchParams({ tmdb_id: id, media_type: type, perPage: "30" });
  if (type === "tv") {
    query.set("season", season!);
    query.set("episode", episode!);
  }
  try {
    const answer = await fetch(`https://publicmetadb.com/api/external/skips?${query}`, {
      headers: { Authorization: `Bearer ${key}`, Accept: "application/json" },
      signal: AbortSignal.timeout(8000),
    });
    if (!answer.ok) return empty();
    const json = await answer.json();
    // Only the times: who submitted them stays out.
    const items = (Array.isArray(json?.items) ? json.items : []).map((x: Record<string, unknown>) => ({
      season: x.season, episode: x.episode, source: x.source,
      intro_start_ms: x.intro_start_ms, intro_end_ms: x.intro_end_ms,
      recap_start_ms: x.recap_start_ms, recap_end_ms: x.recap_end_ms,
      credits_start_ms: x.credits_start_ms, credits_end_ms: x.credits_end_ms,
    }));
    return new Response(JSON.stringify({ items }), { headers });
  } catch {
    return empty();
  }
});
