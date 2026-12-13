-- Shasha online accounts: devices hear at once that something changed. Run once, after schema.sql.
--
-- After each save, a short "changed" message goes to the person's own private channel ("sync:<user id>").
-- It carries none of the data: the devices then read what's new as always. (Supabase's ready-made table
-- feed isn't used: it tells everyone signed in the names of deleted rows.)

begin;

create schema if not exists private;
revoke all on schema private from public, anon, authenticated;

create function private.sync_items_changed() returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
  person uuid := (select auth.uid());
  -- Which run of the app saved it, so that one needn't read its own change again.
  device text := left(nullif(current_setting('request.headers', true), '')::json ->> 'x-shasha-device', 64);
begin
  if person is not null then
    perform realtime.send(jsonb_build_object('from', device), 'changed', 'sync:' || person::text, true);
  end if;
  return null;
end;
$$;

revoke all on function private.sync_items_changed() from public, anon, authenticated;

-- The apps save with "insert … on conflict update", which counts as one insert however many rows it has.
create trigger sync_items_changed
  after insert on public.sync_items
  for each statement execute function private.sync_items_changed();

-- Listening only, and only to one's own channel. Nobody can send: there is no insert policy.
create policy "Hear own changes" on realtime.messages
  for select to authenticated
  using (extension = 'broadcast' and (select realtime.topic()) = 'sync:' || (select auth.uid())::text);

commit;
