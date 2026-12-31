-- A fresh startup with EXAM_FIELD_KEY backfills these fields in FieldMigration before JPA starts.
ALTER TABLE employees ALTER COLUMN phone TYPE VARCHAR(255);
ALTER TABLE employees ADD COLUMN phone_lookup VARCHAR(64);
UPDATE employees SET phone_lookup = phone WHERE phone IS NOT NULL;
CREATE UNIQUE INDEX uq_employee_phone_lookup ON employees (phone_lookup);
ALTER TABLE employees ADD CONSTRAINT employee_phone_index_present CHECK ((phone IS NULL) = (phone_lookup IS NULL));
ALTER TABLE import_tasks ALTER COLUMN confirm_token TYPE VARCHAR(255);
ALTER TABLE sms_verifications ALTER COLUMN phone TYPE VARCHAR(255);
ALTER TABLE sms_verifications ALTER COLUMN verification_token TYPE VARCHAR(255);

CREATE TABLE field_encryption_state (
    id INTEGER PRIMARY KEY,
    key_check VARCHAR(255)
);
INSERT INTO field_encryption_state (id) VALUES (1);
