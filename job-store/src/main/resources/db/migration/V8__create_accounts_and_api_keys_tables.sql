-- An account owns jobs and sessions, and everyone who holds one of its keys shares them. It is not
-- a person: later, several people can belong to one account.
CREATE TABLE accounts (
  id          UUID PRIMARY KEY,
  name        VARCHAR(64) NOT NULL UNIQUE,
  created_at  TIMESTAMPTZ NOT NULL
);

-- A key lets a program in as its account. The key itself is never stored, only its SHA-256, so
-- nobody can get in with what they read here. A revoked key keeps its row and so its name: a name
-- always means the same key.
CREATE TABLE api_keys (
  id          UUID PRIMARY KEY,
  account_id  UUID NOT NULL REFERENCES accounts (id),
  name        VARCHAR(64) NOT NULL,
  hash        VARCHAR(64) NOT NULL UNIQUE,
  created_at  TIMESTAMPTZ NOT NULL,
  revoked_at  TIMESTAMPTZ,
  UNIQUE (account_id, name)
);
