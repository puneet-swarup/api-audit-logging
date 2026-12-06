ALTER TABLE api_audit_log ADD COLUMN IF NOT EXISTS record_hash VARCHAR(64);
ALTER TABLE api_audit_log ADD COLUMN IF NOT EXISTS previous_hash VARCHAR(64);
CREATE INDEX IF NOT EXISTS idx_audit_record_hash ON api_audit_log (record_hash);
