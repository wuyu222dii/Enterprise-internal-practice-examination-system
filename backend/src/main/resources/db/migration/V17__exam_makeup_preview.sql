-- Legacy exams remain independent. A draft's last successful preview guards old bodyless publish clients.
ALTER TABLE exams ADD COLUMN makeup_of VARCHAR(32) REFERENCES exams(id);
ALTER TABLE exams ADD COLUMN preview_token VARCHAR(64);
CREATE INDEX idx_exams_makeup_of ON exams(makeup_of);
ALTER TABLE exam_attempts ADD COLUMN attention_reason VARCHAR(200);
