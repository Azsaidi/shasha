-- Shasha online accounts: the devices signed in to an account. Run once, after live.sql.
--
-- Every sign-in is a row in auth.sessions. The apps add a name to theirs, and can list all of their own
-- account's and sign one out. A device that's signed out loses access at once, not when its token runs out.

begin;

create table private.devices (
  session_id uuid        primary key references auth.sessions (id) on delete cascade,
  name       text        not null check (char_length(name) <= 80),
  -- 'tv', 'phone', 'tablet' or 'computer'.
  kind       text        not null check (kind in ('tv', 'phone', 'tablet', 'computer')),
  version    text        not null check (char_length(version) <= 20),
  seen_at    timestamptz not null default now()
);

-- Signed out from another device (not by a new password, say): such a device also removes what it has of the account.
create table private.signed_out (
  session_id uuid        primary key,
  at         timestamptz not null default now()
);

alter table private.devices enable row level security;
alter table private.signed_out enable row level security;
revoke all on private.devices, private.signed_out from public, anon, authenticated;

-- This request's sign-in, or null once it was signed out (its token works for up to an hour after that).
create function private.live_session() returns uuid
language sql
stable
security definer
set search_path = ''
as $$
  select s.id from auth.sessions s
  where s.id = (auth.jwt() ->> 'session_id')::uuid and s.user_id = auth.uid() and (s.not_after is null or s.not_after > now());
$$;

revoke all on function private.live_session() from public, anon;
-- (For the policy below. The schema itself stays closed, so nobody can call it.)
grant execute on function private.live_session() to authenticated;

create policy "Not after being signed out" on public.sync_items
  as restrictive for all to authenticated
  using ((select private.live_session()) is not null)
  with check ((select private.live_session()) is not null);

-- "This is me, and I'm here." False when this device was signed out.
create function public.note_device(p_name text, p_kind text, p_version text) returns boolean
language plpgsql
security definer
set search_path = ''
as $$
declare
  me uuid := private.live_session();
begin
  if me is null then
    return false;
  end if;
  insert into private.devices (session_id, name, kind, version)
  values (me, left(p_name, 80), p_kind, left(p_version, 20))
  on conflict (session_id) do update set name = excluded.name, kind = excluded.kind, version = excluded.version, seen_at = now();
  return true;
end;
$$;

-- The account's devices, this one first. One with an older Shasha has no name, and its kind is a guess.
create function public.my_devices()
returns table (id uuid, name text, kind text, version text, seen_at timestamptz, this_one boolean)
language sql
stable
security definer
set search_path = ''
as $$
  select s.id, d.name,
    coalesce(d.kind, case when s.user_agent like 'okhttp%' then 'android' when s.user_agent like '%Darwin%' then 'phone' else 'computer' end),
    d.version, greatest(s.created_at, s.refreshed_at at time zone 'utc', d.seen_at), s.id = private.live_session()
  from auth.sessions s left join private.devices d on d.session_id = s.id
  where s.user_id = auth.uid() and private.live_session() is not null and (s.not_after is null or s.not_after > now())
  order by 6 desc, 5 desc;
$$;

-- Signs out one of the account's other devices, or all of them (null).
create function public.sign_out_device(p_id uuid) returns void
language plpgsql
security definer
set search_path = ''
as $$
declare
  me uuid := private.live_session();
  person uuid := auth.uid();
begin
  if me is null then
    raise exception 'signed out' using errcode = '42501';
  end if;
  with gone as (
    delete from auth.sessions s where s.user_id = person and s.id <> me and (p_id is null or s.id = p_id) returning s.id
  )
  insert into private.signed_out (session_id) select g.id from gone g on conflict do nothing;
  delete from private.signed_out o where o.at < now() - interval '1 year';
  -- The one it's about hears it now, if it's on (every device then checks itself).
  perform realtime.send('{"check": true}'::jsonb, 'changed', 'sync:' || person::text, true);
end;
$$;

-- Asked by a device whose sign-in no longer works: was it signed out from another device?
create function public.device_signed_out(p_session uuid) returns boolean
language sql
stable
security definer
set search_path = ''
as $$
  select exists (select from private.signed_out o where o.session_id = p_session);
$$;

revoke all on function public.note_device(text, text, text), public.my_devices(), public.sign_out_device(uuid), public.device_signed_out(uuid)
  from public, anon, authenticated;
grant execute on function public.note_device(text, text, text), public.my_devices(), public.sign_out_device(uuid) to authenticated;
grant execute on function public.device_signed_out(uuid) to anon, authenticated;

commit;
