-- qits-3212: an agent's move to another execution target. qits-system pins a lease to the target that
-- holds its work volume, so a move is: the daemon checks and packs the agent's state (the bundle), the
-- lease is ended, the work volume purged, and a new lease asked for pinned to (or avoiding) a target.
--
-- state      REQUESTED | PACKED | MOVING | RESTORING (open), then DONE | REFUSED | FAILED (final)
-- findings   what the daemon's check reported (a REFUSED move says why)
-- bundle     the packed state the daemon uploads before READY; cleared when the move is DONE
-- At most one open move per agent (agent_migration_open_uq). Rows are never deleted.

create table agent_migration (
  id uuid primary key,
  agent_id uuid not null references agent(id),
  state varchar(16) not null,
  pin_target_id uuid,                     -- the target the operator named
  avoid_target_id uuid,                   -- else the target the agent ran on, to be avoided
  from_target_id uuid,                    -- the target the agent's lease ran on when asked
  force boolean not null,                 -- skip the busy and not-running checks and the daemon's answer
  findings text[] not null default '{}',
  detail text,
  bundle bytea,
  bundle_session_id varchar(128),
  requested_by varchar(256) not null,
  requested_at timestamptz not null,
  updated_at timestamptz not null
);
create unique index agent_migration_open_uq on agent_migration (agent_id)
  where state not in ('DONE', 'REFUSED', 'FAILED');
create index agent_migration_agent_idx on agent_migration (agent_id, requested_at);
