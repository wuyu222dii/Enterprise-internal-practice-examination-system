-- CAP-01 capacity fixture: 5,000 employees, 50 departments, 5 banks of 10,000 questions,
-- 50,000 distinct eligible latest versions (one per question).
--
-- Requirement 17.2 forbids measuring the performance targets on a smaller dataset, so every
-- PERF-01..04 run must happen against this fixture.
--
-- On a fresh disposable database, prior to first encryption migration:
-- psql -v isolated=1 -f scripts/load-test/seed-capacity.sql
\set ON_ERROR_STOP on
-- psql 15+ reads bcrypt hashes from the environment; no plaintext test secret goes to SQL.
\getenv capacity_hash CAPACITY_PASSWORD_HASH
\getenv admin_hash ADMIN_PASSWORD_HASH
\if :{?capacity_hash}
\else
\set capacity_hash '$2a$10$EDmuNZQg5Gx2Eur..7aI2e/gMbowNf3EqcpZ8YRYVWSJxOXL0FeXa'
\endif
\if :{?admin_hash}
\else
\set admin_hash '$2a$10$EDmuNZQg5Gx2Eur..7aI2e/gMbowNf3EqcpZ8YRYVWSJxOXL0FeXa'
\endif

BEGIN;
SELECT set_config('fixture.isolated', :'isolated', true);
DO $$
BEGIN
    IF current_setting('fixture.isolated') <> '1'
       OR EXISTS (SELECT 1 FROM field_encryption_state WHERE key_check IS NOT NULL)
       OR EXISTS (SELECT 1 FROM employees WHERE id NOT IN ('emp_admin','emp_exam'))
       OR EXISTS (SELECT 1 FROM exams WHERE id <> 'exm_demo')
       OR EXISTS (SELECT 1 FROM exam_attempts)
       OR EXISTS (SELECT 1 FROM question_banks WHERE id NOT IN ('qb_demo')) THEN
        RAISE EXCEPTION 'Expected a fresh migration-only database without field encryption';
    END IF;
END $$;

-- 50 departments under the bootstrap root.
INSERT INTO departments (id, name, parent_id, path, status)
SELECT 'dept_cap_' || g, '压测部门' || g, 'dept_root', '/总公司/压测部门' || g, 'active'
FROM generate_series(1, 50) AS g;

-- 5,000 synthetic employees without a first-login password change.
INSERT INTO employees (
    id, employee_no, display_name, department_id, phone, password_hash,
    status, is_admin, has_outage_disposition, must_change_password, failed_login_count
)
SELECT
    'emp_cap_' || g,
    'CAP' || lpad(g::text, 5, '0'),
    '压测员工' || g,
    'dept_cap_' || (1 + (g - 1) % 50),
    NULL,
    :'capacity_hash',
    'active', FALSE, FALSE, FALSE, 0
FROM generate_series(1, 5000) AS g;

-- Separate test principal; leave existing accounts and password policies untouched.
INSERT INTO employees (
    id, employee_no, display_name, department_id, password_hash, status,
    is_admin, has_outage_disposition, must_change_password
)
VALUES ('emp_load_admin', 'CAPADMIN', '压测管理员', 'dept_root', :'admin_hash', 'active',
        TRUE, FALSE, FALSE);

INSERT INTO question_banks (id, name, status, practice_enabled, mock_enabled)
SELECT 'qb_cap_' || g, '容量压测题库' || g, 'active', TRUE, TRUE FROM generate_series(1, 5) AS g;

-- 50 categories so the 50 rule lines can each target a distinct slice.
INSERT INTO categories (id, question_bank_id, name)
SELECT 'cat_cap_' || g, 'qb_cap_' || (1 + (g - 1) / 10), '压测分类' || g
FROM generate_series(1, 50) AS g;

-- 50,000 questions spread evenly across the 50 categories.
INSERT INTO questions (id, question_bank_id, category_id, status)
SELECT 'q_cap_' || g, 'qb_cap_' || (1 + (g - 1) % 50 / 10), 'cat_cap_' || (1 + (g - 1) % 50), 'active'
FROM generate_series(1, 50000) AS g;

-- Historical versions of the same question do not increase the eligible pool.
INSERT INTO question_versions (
    id, question_id, version_no, type, stem,
    options_json, standard_answer, explanation, difficulty, default_score, status
)
SELECT
    'qv_cap_' || q || '_' || v,
    'q_cap_' || q,
    v,
    'singleChoice',
    '压测题 ' || q || ' 版本 ' || v,
    '[{"key":"A","text":"选项A"},{"key":"B","text":"选项B"},{"key":"C","text":"选项C"},{"key":"D","text":"选项D"}]'::jsonb,
    '["B"]'::jsonb,
    '压测题解析',
    'medium',
    1,
    'active'
FROM generate_series(1, 50000) AS q, generate_series(1, 1) AS v;

COMMIT;

ANALYZE departments;
ANALYZE employees;
ANALYZE questions;
ANALYZE question_versions;

SELECT
    (SELECT count(*) FROM employees WHERE id LIKE 'emp_cap%') AS employees,
    (SELECT count(*) FROM departments WHERE id LIKE 'dept_cap%') AS departments,
    (SELECT count(*) FROM questions WHERE id LIKE 'q_cap%') AS questions,
    (SELECT count(*) FROM question_versions WHERE id LIKE 'qv_cap%') AS versions;
