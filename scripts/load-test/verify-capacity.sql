-- Read-only postconditions for the exact exam and request prefix printed by the runner.
-- psql -v exam_id=... -v employees=500 -v scenario=sustained -v run_id=... -f ...
\set ON_ERROR_STOP on
BEGIN READ ONLY;
SET LOCAL fixture.exam = :'exam_id';
SET LOCAL fixture.people = :'employees';
SET LOCAL fixture.scenario = :'scenario';
SET LOCAL fixture.run_id = :'run_id';
\if :{?duration}
SET LOCAL fixture.duration = :'duration';
\else
SET LOCAL fixture.duration = '100s';
\endif
DO $$
DECLARE
    exam text := current_setting('fixture.exam');
    people int := current_setting('fixture.people')::int;
    scenario text := current_setting('fixture.scenario');
    run text := current_setting('fixture.run_id');
    duration text := current_setting('fixture.duration');
    seconds int := left(duration,-1)::int * CASE right(duration,1) WHEN 'h' THEN 3600 WHEN 'm' THEN 60 ELSE 1 END;
    version text;
    verified int;
BEGIN
    SELECT published_version_id INTO STRICT version FROM exams
    WHERE id=exam AND created_by='emp_load_admin' AND description='CAP-01 fixture';
    IF scenario NOT IN ('sustained','open','manual','timeout') OR people NOT BETWEEN 1 AND 500
       OR (SELECT count(*) FROM exam_assignments WHERE published_version_id=version) <> 2000
       OR (SELECT count(*) FROM exam_attempts WHERE exam_id=exam) <> people
       OR (SELECT count(DISTINCT employee_id) FROM exam_attempts WHERE exam_id=exam
           AND published_version_id=version AND attempt_number=1 AND NOT voided) <> people THEN
        RAISE EXCEPTION 'Incorrect exam, assignment count or attempt count';
    END IF;

    IF scenario IN ('sustained','open','timeout') THEN
        -- Each position must belong to the correct frozen rule. Each rule contributes two items.
        WITH pools AS MATERIALIZED (
            SELECT line_order, v.id
            FROM exam_rule_lines r
            CROSS JOIN LATERAL jsonb_array_elements_text(r.filter_json->'candidateVersionIds') v(id)
            WHERE published_version_id=version AND draw_count=2 AND score_per_question=1
                AND jsonb_array_length(r.filter_json->'candidateVersionIds')=1000
        ), papers AS (
            SELECT a.id FROM exam_attempts a JOIN exam_paper_items i ON a.id=i.exam_attempt_id
            LEFT JOIN pools p ON i.question_version_id=p.id AND (i.item_order+1)/2=p.line_order
            WHERE a.exam_id=exam
            GROUP BY a.id
            HAVING count(*)=100 AND count(DISTINCT p.id)=100 AND min(i.item_order)=1
                AND max(i.item_order)=100 AND bool_and(i.score=1)
        )
        SELECT count(*) INTO verified FROM papers
        WHERE (SELECT count(DISTINCT id) FROM pools)=50000
          AND (SELECT count(DISTINCT line_order) FROM pools)=50;
        IF verified <> people THEN RAISE EXCEPTION 'Incorrect paper or pool size, verified % papers', verified; END IF;
    END IF;

    WITH events AS (
        SELECT a.id, count(*) FILTER (WHERE l.action_type='attempt.start') AS starts,
               count(*) FILTER (WHERE l.action_type='attempt.submit') AS submits,
               count(*) FILTER (WHERE l.action_type='attempt.score') AS scores
        FROM exam_attempts a LEFT JOIN audit_logs l ON a.id=l.target_id AND l.outcome='success'
        WHERE a.exam_id=exam GROUP BY a.id
    )
    SELECT count(*) INTO verified FROM events WHERE starts=1 AND submits=scores
       AND submits=CASE WHEN scenario IN ('manual','timeout') THEN 1 ELSE 0 END;
    IF verified <> people THEN RAISE EXCEPTION 'Missing or duplicate start/submit/score audit records'; END IF;

    IF scenario='sustained' THEN
        SELECT count(*) INTO verified FROM (
            SELECT a.employee_id FROM exam_attempts a JOIN employees e ON e.id=a.employee_id
            JOIN audit_logs l ON l.actor_employee_id=e.id AND l.request_id=run || '-' || e.employee_no
            WHERE a.exam_id=exam AND l.action_type='auth.login' AND l.outcome='success'
            GROUP BY a.employee_id HAVING count(*)=1
        ) logins;
        IF verified <> people THEN RAISE EXCEPTION 'Incomplete first login audit, verified %', verified; END IF;
    END IF;

    IF scenario IN ('sustained','open') THEN
        IF EXISTS (SELECT 1 FROM exam_attempts WHERE exam_id=exam AND attempt_status<>'inProgress') THEN
            RAISE EXCEPTION 'Not all papers remain open';
        END IF;
    ELSE
        SELECT count(*) INTO verified FROM exam_attempts a JOIN exam_results r ON r.exam_attempt_id=a.id
        WHERE a.exam_id=exam AND a.attempt_status='completed' AND a.submit_reason=scenario
          AND a.submitted_at IS NOT NULL AND r.official_valid AND r.max_score=100
          AND r.total_score=CASE WHEN scenario='timeout' THEN 1 ELSE 100 END
          AND (scenario='manual' OR (a.submitted_at >= a.expires_at + interval '20 seconds'
            AND greatest(a.submitted_at, r.created_at) <= a.expires_at + interval '60 seconds'));
        IF verified <> people THEN RAISE EXCEPTION 'Submission, score or timeout deadline mismatch'; END IF;
        IF scenario='timeout' AND (SELECT count(DISTINCT expires_at) FROM exam_attempts WHERE exam_id=exam) <> 1 THEN
            RAISE EXCEPTION 'Expiries were not simultaneous';
        END IF;
    END IF;

    IF scenario <> 'open' THEN
        -- Answers keep only their latest version. Summing versions recovers the number of
        -- sequential writes, including multiple passes through the same 100-item paper.
        WITH saved AS (
            SELECT a.id, item.item_order, ans.answer_version,
                   sum(ans.answer_version) OVER (PARTITION BY a.id) AS writes,
                   ans.save_status='saved' AND ans.confirmed_at IS NOT NULL
                      AND (scenario<>'timeout' OR ans.confirmed_at<a.expires_at) AS confirmed
            FROM exam_attempts a JOIN exam_answers ans ON a.id=ans.exam_attempt_id
            LEFT JOIN exam_paper_items item ON item.id=ans.paper_item_id AND item.exam_attempt_id=a.id
            WHERE a.exam_id=exam
        )
        SELECT count(*) INTO verified FROM (
            SELECT id FROM saved GROUP BY id,writes
            HAVING bool_and(confirmed AND item_order IS NOT NULL AND item_order<=writes
                      AND answer_version=1+(writes-item_order)/100)
               AND count(*)=least(100,writes)
               AND CASE scenario
                     WHEN 'timeout' THEN writes=1
                     WHEN 'manual' THEN writes=100
                     ELSE writes BETWEEN (seconds+19)/20 AND (seconds+19)/20 + CASE WHEN seconds>=1800 THEN 3 ELSE 0 END
                   END
        ) answers;
        IF verified <> people THEN RAISE EXCEPTION 'Saved answer count/version mismatch'; END IF;
    END IF;
    RAISE NOTICE 'Verified % employees, exam %, scenario %', people, exam, scenario;
END $$;
COMMIT;
