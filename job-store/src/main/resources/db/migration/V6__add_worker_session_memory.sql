-- The memory a worker may give its sessions, in MB: the memory and /workspace of each of its
-- live sessions add up to at most this. A worker from before has none until it registers again.
ALTER TABLE workers ADD COLUMN session_memory_mb INT NOT NULL DEFAULT 0;

-- The default was only for the rows already there.
ALTER TABLE workers ALTER COLUMN session_memory_mb DROP DEFAULT;
