-- What a session's code may reach: OFF, ALLOWLIST (only allowed_hosts) or PUBLIC. Kept in its row,
-- so changing an environment later does not change the sessions that have it. Sessions from before
-- had no network.
ALTER TABLE sessions
  ADD COLUMN network        VARCHAR(20) NOT NULL DEFAULT 'OFF',
  ADD COLUMN allowed_hosts  TEXT[]      NOT NULL DEFAULT '{}';

-- The most a worker gives, so the API places a networked session only where it can run. A worker
-- from before gives none until it registers again.
ALTER TABLE workers ADD COLUMN max_network VARCHAR(20) NOT NULL DEFAULT 'OFF';

-- The defaults were only for the rows already there.
ALTER TABLE sessions
  ALTER COLUMN network DROP DEFAULT,
  ALTER COLUMN allowed_hosts DROP DEFAULT;
ALTER TABLE workers ALTER COLUMN max_network DROP DEFAULT;
