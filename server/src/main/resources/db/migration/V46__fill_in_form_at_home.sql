-- Whoever fills in the form on the public page of a practice can search the Old Practices (G-10). How
-- often is counted here, so that no program copies them all. It only adds, so the release before it works
-- with it too. It repeats no list of another migration.
--
-- One row for each browser, for each network and, with IPv6, for the wide network around it, for one hour from
-- its first search. It belongs to no practice, because a network is counted over all pages. All are only hashes
-- with a key of the server, and what was searched stands nowhere.
CREATE TABLE core.page_search_count (
  counted text NOT NULL CHECK (counted IN ('BROWSER', 'NETWORK', 'WIDE_NETWORK')),
  key_hash bytea NOT NULL CHECK (length(key_hash) = 32),
  started_at timestamptz NOT NULL,
  searches integer NOT NULL CHECK (searches > 0),
  PRIMARY KEY (counted, key_hash)
);
CREATE INDEX ON core.page_search_count (started_at);
GRANT SELECT, INSERT, DELETE ON core.page_search_count TO filesacross_app;
GRANT UPDATE (started_at, searches) ON core.page_search_count TO filesacross_app;
