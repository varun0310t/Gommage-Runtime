-- heartbeat_at was meant for a heartbeat per running job, and was never written. A worker's row
-- in the workers table does that job for all of its jobs at once: the API fails the RUNNING jobs
-- of a worker that has stopped refreshing it. The (status, created_at) index finds RUNNING jobs.
DROP INDEX idx_jobs_running_heartbeat;
ALTER TABLE jobs DROP COLUMN heartbeat_at;
