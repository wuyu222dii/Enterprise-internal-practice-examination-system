-- Pre-upgrade names are unknown. Never label a historical version with today's taxonomy.
ALTER TABLE question_versions ADD COLUMN category_id_snapshot VARCHAR(32);
ALTER TABLE question_versions ADD COLUMN category_name_snapshot VARCHAR(200);
ALTER TABLE question_versions ADD COLUMN knowledge_point_id_snapshot VARCHAR(32);
ALTER TABLE question_versions ADD COLUMN knowledge_point_name_snapshot VARCHAR(200);

ALTER TABLE import_tasks ADD COLUMN last_activity_at TIMESTAMPTZ;
UPDATE import_tasks SET last_activity_at = GREATEST(created_at, updated_at);
ALTER TABLE import_tasks ALTER COLUMN last_activity_at SET DEFAULT CURRENT_TIMESTAMP;
ALTER TABLE import_tasks ALTER COLUMN last_activity_at SET NOT NULL;
CREATE INDEX idx_import_last_activity ON import_tasks(last_activity_at);
ALTER TABLE import_tasks ADD COLUMN completed_at TIMESTAMPTZ;
ALTER TABLE import_tasks ADD COLUMN template_version VARCHAR(24);
UPDATE import_tasks SET completed_at = updated_at WHERE status = 'completed';
