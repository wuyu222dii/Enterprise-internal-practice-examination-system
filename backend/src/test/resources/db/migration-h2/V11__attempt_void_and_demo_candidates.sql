ALTER TABLE exam_attempts ADD COLUMN employee_visible_reason TEXT;

-- Only V4's unmodified rule has a known publication pool (the ten V3 versions).
UPDATE exam_rule_lines
SET filter_json = '{"bankId":"qb_demo","type":"singleChoice","candidateVersionIds":["qv_demo_01","qv_demo_02","qv_demo_03","qv_demo_04","qv_demo_05","qv_demo_06","qv_demo_07","qv_demo_08","qv_demo_09","qv_demo_10"]}' FORMAT JSON
WHERE id = 'erl_demo' AND published_version_id = 'epv_demo'
  AND filter_json = '{"bankId":"qb_demo","type":"singleChoice"}' FORMAT JSON;
