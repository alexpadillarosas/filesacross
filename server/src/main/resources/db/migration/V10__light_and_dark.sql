-- How the screens look for each person. It goes with the account to every computer.
ALTER TABLE core.person
  -- System follows the computer or phone.
  ADD COLUMN mode text NOT NULL DEFAULT 'SYSTEM' CHECK (mode IN ('SYSTEM', 'LIGHT', 'DARK')),
  -- Goes up with each choice, so that a request which arrives late changes nothing any more.
  ADD COLUMN mode_version integer NOT NULL DEFAULT 0 CHECK (mode_version >= 0),
  -- Empty means never chosen, which is shown as Lavender. That differs from choosing Lavender. The
  -- application can't change it until there are others.
  ADD COLUMN palette text CHECK (palette IN ('LAVENDER'));
GRANT UPDATE (mode, mode_version) ON core.person TO filesacross_app;
