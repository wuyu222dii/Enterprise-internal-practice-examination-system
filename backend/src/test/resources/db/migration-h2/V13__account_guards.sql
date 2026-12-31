-- Existing accounts without an archive phone can be completed by an administrator.
-- Resolve any duplicate non-empty phones before upgrading. Never reassign a phone silently.
UPDATE employees SET phone = NULL WHERE TRIM(phone) = '';
CREATE UNIQUE INDEX uq_employee_phone ON employees (phone);
ALTER TABLE employees ADD COLUMN failed_login_times VARCHAR(255);
