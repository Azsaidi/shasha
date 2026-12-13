-- Shasha online accounts: run once in Supabase → SQL Editor.
--
-- Everything that syncs (IPTV profiles, favourites, watch history, searches, settings) is one
-- small row each, so two devices changing different things never overwrite each other.
-- Each person can only reach their own rows.

begin;

create table public.sync_items (
  user_id    uuid        not null default auth.uid() references auth.users (id) on delete cascade,
  -- What the row is, e.g. "profile:…", "history:…", "setting:…".
  id         text        not null check (char_length(id) between 1 and 300),
  data       jsonb       check (octet_length(data::text) <= 65536),
  -- Deleted things stay as a marker, so the other devices remove them too.
  deleted    boolean     not null default false,
  -- When it changed on the device: the newest change wins.
  changed_at timestamptz not null default now(),
  -- When the server got it: devices ask for everything since their last sync.
  server_at  timestamptz not null default now(),
  primary key (user_id, id)
);

create index sync_items_recent on public.sync_items (user_id, server_at);

create function public.sync_items_before_write() returns trigger
language plpgsql
set search_path = ''
as $$
begin
  -- A device whose clock runs ahead mustn't win forever.
  new.changed_at := least(new.changed_at, now());
  if tg_op = 'UPDATE' then
    -- An older change arriving late is ignored.
    if new.changed_at < old.changed_at then
      return null;
    end if;
    new.user_id := old.user_id;
  end if;
  new.server_at := clock_timestamp();
  return new;
end;
$$;

create trigger sync_items_before_write
  before insert or update on public.sync_items
  for each row execute function public.sync_items_before_write();

alter table public.sync_items enable row level security;

create policy "Read own rows" on public.sync_items
  for select to authenticated using ((select auth.uid()) = user_id);
create policy "Add own rows" on public.sync_items
  for insert to authenticated with check ((select auth.uid()) = user_id);
create policy "Change own rows" on public.sync_items
  for update to authenticated using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);
create policy "Delete own rows" on public.sync_items
  for delete to authenticated using ((select auth.uid()) = user_id);

-- Signed-in people only.
revoke all on public.sync_items from anon, authenticated;
grant select, insert, update, delete on public.sync_items to authenticated;

-- "Delete my account" in the app: removes the signed-in person and, with them, all their rows.
create function public.delete_my_account() returns void
language sql
security definer
set search_path = ''
as $$
  delete from auth.users where id = auth.uid();
$$;

revoke all on function public.delete_my_account() from public, anon;
grant execute on function public.delete_my_account() to authenticated;

commit;
