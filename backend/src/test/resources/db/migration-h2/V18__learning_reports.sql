ALTER TABLE wrong_book_entries ADD COLUMN review_step INTEGER NOT NULL DEFAULT 0;
ALTER TABLE wrong_book_entries ADD COLUMN review_due_at TIMESTAMP WITH TIME ZONE;
UPDATE wrong_book_entries SET review_due_at = updated_at + INTERVAL '1' DAY
WHERE status = 'cleared' AND wrong_count >= 2 AND question_id IS NOT NULL;
CREATE INDEX idx_wrong_review_due ON wrong_book_entries (employee_id, review_due_at);

-- Freeze the active roster independently of the exam assignment snapshots.
CREATE TABLE learning_roster (
    report_month VARCHAR(7) NOT NULL,
    employee_id VARCHAR(32) NOT NULL REFERENCES employees(id),
    department_path VARCHAR(500) NOT NULL,
    captured_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (report_month, employee_id)
);
CREATE INDEX idx_practice_report_time ON practice_answers (answered_at);
CREATE INDEX idx_mock_report_time ON mock_results (created_at);
