-- The other eight palettes, for a person and as the start for a practice. Empty means never chosen:
-- then the one of the practice counts, and without that Lavender. Until now nobody could choose one,
-- so everything that is stored is empty. It only allows more, so the release before works with it.
ALTER TABLE core.person
  DROP CONSTRAINT person_palette_check,
  ADD CONSTRAINT person_palette_check CHECK (palette IN ('BLUE', 'WHITE', 'EUCALYPTUS', 'LAVENDER',
    'SUNSET', 'SEA', 'LAGOON', 'MANGO', 'FLAMINGO')),
  -- Goes up with each choice, as the one of the mode does.
  ADD COLUMN palette_version integer NOT NULL DEFAULT 0 CHECK (palette_version >= 0);
GRANT UPDATE (palette, palette_version) ON core.person TO filesacross_app;

ALTER TABLE core.practice
  ADD COLUMN palette text CHECK (palette IN ('BLUE', 'WHITE', 'EUCALYPTUS', 'LAVENDER', 'SUNSET',
    'SEA', 'LAGOON', 'MANGO', 'FLAMINGO'));
GRANT UPDATE (palette) ON core.practice TO filesacross_app;
