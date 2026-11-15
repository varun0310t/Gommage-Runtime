CREATE TABLE jobs (
  id                UUID PRIMARY KEY,
  status            VARCHAR(20) NOT NULL,
  language          VARCHAR(20) NOT NULL,
  code              TEXT NOT NULL,
  stdin             TEXT,
  cpu_millis        INT NOT NULL,
  memory_mb         INT NOT NULL,
  timeout_sec       INT NOT NULL,
  exit_code         INT,
  stdout            TEXT,
  stderr            TEXT,
  output_truncated  BOOLEAN NOT NULL DEFAULT FALSE,
  duration_ms       BIGINT,
  peak_memory_bytes BIGINT,
  failure_reason    VARCHAR(40),
  worker_id         VARCHAR(64),
  container_id      VARCHAR(80),
  attempt           INT NOT NULL DEFAULT 0,
  heartbeat_at      TIMESTAMPTZ,
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  started_at        TIMESTAMPTZ,
  finished_at       TIMESTAMPTZ
);

-- Listing jobs by status, newest first, and counting queued jobs.
CREATE INDEX idx_jobs_status_created ON jobs (status, created_at);

-- Finding running jobs whose worker stopped sending heartbeats.
CREATE INDEX idx_jobs_running_heartbeat ON jobs (heartbeat_at) WHERE status = 'RUNNING';
