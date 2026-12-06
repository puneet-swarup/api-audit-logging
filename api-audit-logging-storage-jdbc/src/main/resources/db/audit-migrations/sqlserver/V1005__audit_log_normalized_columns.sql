IF COL_LENGTH('api_audit_log', 'actor') IS NULL
    ALTER TABLE api_audit_log ADD actor NVARCHAR(255) NULL;
IF COL_LENGTH('api_audit_log', 'action') IS NULL
    ALTER TABLE api_audit_log ADD action NVARCHAR(255) NULL;
IF COL_LENGTH('api_audit_log', 'resource') IS NULL
    ALTER TABLE api_audit_log ADD resource NVARCHAR(1024) NULL;
IF COL_LENGTH('api_audit_log', 'outcome') IS NULL
    ALTER TABLE api_audit_log ADD outcome NVARCHAR(16) NULL;
IF NOT EXISTS (SELECT 1 FROM sys.indexes WHERE name = 'idx_audit_outcome' AND object_id = OBJECT_ID('api_audit_log'))
    CREATE INDEX idx_audit_outcome ON api_audit_log (outcome);
