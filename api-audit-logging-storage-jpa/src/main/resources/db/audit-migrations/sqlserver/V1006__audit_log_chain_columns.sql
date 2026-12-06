IF COL_LENGTH('api_audit_log', 'record_hash') IS NULL
    ALTER TABLE api_audit_log ADD record_hash NVARCHAR(64) NULL;
IF COL_LENGTH('api_audit_log', 'previous_hash') IS NULL
    ALTER TABLE api_audit_log ADD previous_hash NVARCHAR(64) NULL;
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'idx_audit_record_hash' AND object_id = OBJECT_ID('api_audit_log'))
    CREATE INDEX idx_audit_record_hash ON api_audit_log (record_hash);
