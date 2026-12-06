-- MySQL 8 does not support IF NOT EXISTS on ADD COLUMN; Flyway runs this once.
ALTER TABLE api_audit_log ADD COLUMN record_hash VARCHAR(64);
ALTER TABLE api_audit_log ADD COLUMN previous_hash VARCHAR(64);
CREATE INDEX idx_audit_record_hash ON api_audit_log (record_hash);
