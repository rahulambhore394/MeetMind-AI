-- Two foreign keys were left out of V3, so deleting a meeting failed on PostgreSQL whenever that
-- meeting had live translations or a processed recording (audio metadata row). H2 hid this because
-- local runs create the schema with ddl-auto instead of running these migrations.
--
-- Both tables hold child data of the meeting, so they cascade like every other table in V3.
DELETE FROM live_translations WHERE meeting_id NOT IN (SELECT id FROM meetings);
ALTER TABLE live_translations DROP CONSTRAINT IF EXISTS live_translations_meeting_id_fkey;
ALTER TABLE live_translations ADD CONSTRAINT live_translations_meeting_id_fkey
    FOREIGN KEY (meeting_id) REFERENCES meetings(id) ON DELETE CASCADE;

DELETE FROM audio_metadata WHERE recording_id NOT IN (SELECT id FROM meeting_recordings);
ALTER TABLE audio_metadata DROP CONSTRAINT IF EXISTS audio_metadata_recording_id_fkey;
ALTER TABLE audio_metadata ADD CONSTRAINT audio_metadata_recording_id_fkey
    FOREIGN KEY (recording_id) REFERENCES meeting_recordings(id) ON DELETE CASCADE;
