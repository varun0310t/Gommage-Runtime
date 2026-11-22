-- One row per worker process that can hold sessions. A worker writes its row when it starts and
-- refreshes last_seen_at every few seconds; a worker whose row has gone stale counts as gone.
CREATE TABLE workers (
  id            VARCHAR(64) PRIMARY KEY,
  base_url      VARCHAR(255) NOT NULL,
  max_sessions  INT NOT NULL,
  started_at    TIMESTAMPTZ NOT NULL,
  last_seen_at  TIMESTAMPTZ NOT NULL
);

-- A session is a sandbox container that stays alive between execs. worker_id is set when the
-- row is inserted, so a session that is still starting already counts against its worker's room.
-- There is no foreign key to workers, so old worker rows can be deleted without touching the
-- sessions that ended on them.
CREATE TABLE sessions (
  id                UUID PRIMARY KEY,
  status            VARCHAR(20) NOT NULL,
  environment       VARCHAR(40) NOT NULL,
  cpu_millicores    INT NOT NULL,
  memory_mb         INT NOT NULL,
  idle_timeout_sec  INT NOT NULL,
  max_lifetime_sec  INT NOT NULL,
  worker_id         VARCHAR(64) NOT NULL,
  container_id      VARCHAR(80),
  end_reason        VARCHAR(20),
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  last_used_at      TIMESTAMPTZ,
  ended_at          TIMESTAMPTZ
);

-- Counting a worker's live sessions when placing a new one, and finding them when the worker is lost.
CREATE INDEX idx_sessions_worker_live ON sessions (worker_id) WHERE status IN ('STARTING', 'ACTIVE');
