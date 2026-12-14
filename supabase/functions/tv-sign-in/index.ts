// Lets a signed-in phone sign a TV in to the same account: answers with a ticket that works once, for the
// caller's own account only. The phone hands it to the TV, which trades it for a sign-in of its own.
// No email is sent.

const url = Deno.env.get("SUPABASE_URL")!;

/** The project's secret key; it never leaves this function. */
function secretKey(): string {
  const keys = JSON.parse(Deno.env.get("SUPABASE_SECRET_KEYS") ?? "{}");
  return keys.default ?? Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";
}

const answer = (status: number, body: Record<string, string>) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json", "Cache-Control": "no-store" },
  });

Deno.serve(async (request) => {
  if (request.method !== "POST") return answer(405, { code: "method_not_allowed" });

  // Who's asking? The sign-in server knows (it also refuses a device that was signed out a moment ago).
  const me = await fetch(`${url}/auth/v1/user`, {
    headers: {
      apikey: request.headers.get("apikey") ?? "",
      Authorization: request.headers.get("Authorization") ?? "",
    },
  });
  const user = me.ok ? await me.json() : null;
  if (!user?.id || !user.email || user.is_anonymous) return answer(401, { code: "signed_out" });

  const key = secretKey();
  const made = await fetch(`${url}/auth/v1/admin/generate_link`, {
    method: "POST",
    headers: { apikey: key, Authorization: `Bearer ${key}`, "Content-Type": "application/json" },
    body: JSON.stringify({ type: "magiclink", email: user.email }),
  });
  const link = made.ok ? await made.json() : null;
  // (Only ever for the account that asked.)
  if (!link?.hashed_token || link.id !== user.id) {
    console.error("no ticket", made.status);
    return answer(502, { code: "no_ticket" });
  }
  return answer(200, { ticket: link.hashed_token });
});
