-- Which account a job or session belongs to, and the name of the key that started it. Every row has
-- an account. Only rows from before there were keys have no created_by.
ALTER TABLE jobs
  ADD COLUMN account_id  UUID REFERENCES accounts (id),
  ADD COLUMN created_by  VARCHAR(64);
ALTER TABLE sessions
  ADD COLUMN account_id  UUID REFERENCES accounts (id),
  ADD COLUMN created_by  VARCHAR(64);

-- Rows from before go to an account of their own. A key made for it shows them again.
INSERT INTO accounts (id, name, created_at)
SELECT gen_random_uuid(), 'legacy', now()
WHERE EXISTS (SELECT 1 FROM jobs) OR EXISTS (SELECT 1 FROM sessions)
ON CONFLICT (name) DO NOTHING;

UPDATE jobs SET account_id = (SELECT id FROM accounts WHERE name = 'legacy');
UPDATE sessions SET account_id = (SELECT id FROM accounts WHERE name = 'legacy');

ALTER TABLE jobs ALTER COLUMN account_id SET NOT NULL;
ALTER TABLE sessions ALTER COLUMN account_id SET NOT NULL;

-- Listing what an account has, newest first.
CREATE INDEX idx_jobs_account_created ON jobs (account_id, created_at);
CREATE INDEX idx_sessions_account_created ON sessions (account_id, created_at);
