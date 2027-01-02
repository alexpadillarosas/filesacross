-- One schema per module. The application may look inside, and nothing more: each later migration
-- grants only the rights that its own tables need.
CREATE SCHEMA core;
CREATE SCHEMA transfers;

GRANT USAGE ON SCHEMA core, transfers TO filesacross_app;
