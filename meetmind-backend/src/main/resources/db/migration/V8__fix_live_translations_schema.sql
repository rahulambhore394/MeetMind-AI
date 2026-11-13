-- Fix live_translations column constraints to match JPA model
ALTER TABLE live_translations ALTER COLUMN original_text DROP NOT NULL;
ALTER TABLE live_translations ALTER COLUMN is_final SET DEFAULT FALSE;

