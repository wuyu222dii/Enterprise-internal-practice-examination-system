-- Existing versions keep their original grading semantics, even unusual legacy JSON imports.
ALTER TABLE question_versions ADD COLUMN essay_alternatives BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE employees ADD COLUMN wechat_revision BIGINT NOT NULL DEFAULT 0;

-- One opt-in per employee, binding generation, exam and event. Never persist the receiver's OpenID here.
CREATE TABLE exam_subscriptions (
    id VARCHAR(32) PRIMARY KEY,
    employee_id VARCHAR(32) NOT NULL REFERENCES employees(id),
    wechat_revision BIGINT NOT NULL,
    exam_id VARCHAR(32) NOT NULL REFERENCES exams(id) ON DELETE CASCADE,
    event_type VARCHAR(16) NOT NULL,
    template_id VARCHAR(128) NOT NULL,
    state VARCHAR(16) NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(employee_id, wechat_revision, exam_id, event_type)
);
CREATE INDEX idx_subscription_dispatch ON exam_subscriptions(state, updated_at);
