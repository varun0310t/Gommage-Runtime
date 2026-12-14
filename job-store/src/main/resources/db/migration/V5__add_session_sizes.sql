-- A session is started at a size: a preset of CPU, memory, /workspace and processes. The numbers
-- are kept in its row, so changing a size later does not change the sessions that have it.
-- Sessions from before sizes have none, and got 64 MB of /workspace and 64 processes.
ALTER TABLE sessions
  ADD COLUMN size          VARCHAR(40),
  ADD COLUMN workspace_mb  INT NOT NULL DEFAULT 64,
  ADD COLUMN processes     INT NOT NULL DEFAULT 64;

-- The defaults were only for the rows already there.
ALTER TABLE sessions
  ALTER COLUMN workspace_mb DROP DEFAULT,
  ALTER COLUMN processes DROP DEFAULT;
