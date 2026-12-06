-- MySQL 8 does not support IF NOT EXISTS on ADD COLUMN; Flyway runs this once.
ALTER TABLE api_audit_log ADD COLUMN actor VARCHAR(255);
ALTER TABLE api_audit_log ADD COLUMN action VARCHAR(255);
ALTER TABLE api_audit_log ADD COLUMN resource VARCHAR(1024);
ALTER TABLE api_audit_log ADD COLUMN outcome VARCHAR(16);
CREATE INDEX idx_audit_outcome ON api_audit_log (outcome);
