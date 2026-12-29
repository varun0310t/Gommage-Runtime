-- A person who signs in to the website. GitHub's number for them never changes. Their name can, and
-- someone else can then take it.
CREATE TABLE users (
  id           UUID PRIMARY KEY,
  github_id    BIGINT NOT NULL UNIQUE,
  github_name  VARCHAR(64) NOT NULL,
  created_at   TIMESTAMPTZ NOT NULL
);

-- Which accounts a person belongs to: for now only their own. A team would be an account with
-- several people.
CREATE TABLE members (
  user_id     UUID NOT NULL REFERENCES users (id),
  account_id  UUID NOT NULL REFERENCES accounts (id),
  PRIMARY KEY (user_id, account_id)
);
