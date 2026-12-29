-- Opens the files of its session and nothing else. An agent's model gets it, to move files with
-- curl: it never sees the agent's API key. Unlike an API key it is kept as it is, not as a hash,
-- because the API shows it again, such as to another agent that goes on in the session.
ALTER TABLE sessions ADD COLUMN files_key VARCHAR(64) UNIQUE;

-- Sessions from before get one that nobody was told.
UPDATE sessions SET files_key = gen_random_uuid()::text;

ALTER TABLE sessions ALTER COLUMN files_key SET NOT NULL;
