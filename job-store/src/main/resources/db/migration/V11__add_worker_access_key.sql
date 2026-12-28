-- What the API has to show on a worker's internal port. The worker makes up a new one at every
-- start. A worker from before has none until it registers again.
ALTER TABLE workers ADD COLUMN access_key VARCHAR(64) NOT NULL DEFAULT '';

-- The default was only for the rows already there.
ALTER TABLE workers ALTER COLUMN access_key DROP DEFAULT;
