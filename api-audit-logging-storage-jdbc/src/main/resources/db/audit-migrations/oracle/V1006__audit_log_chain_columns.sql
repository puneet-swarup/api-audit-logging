DECLARE
  column_count NUMBER;
BEGIN
  SELECT COUNT(*) INTO column_count FROM user_tab_columns WHERE table_name = 'API_AUDIT_LOG' AND column_name = 'RECORD_HASH';
  IF column_count = 0 THEN EXECUTE IMMEDIATE 'ALTER TABLE api_audit_log ADD record_hash VARCHAR2(64)'; END IF;
  SELECT COUNT(*) INTO column_count FROM user_tab_columns WHERE table_name = 'API_AUDIT_LOG' AND column_name = 'PREVIOUS_HASH';
  IF column_count = 0 THEN EXECUTE IMMEDIATE 'ALTER TABLE api_audit_log ADD previous_hash VARCHAR2(64)'; END IF;
  SELECT COUNT(*) INTO column_count FROM user_indexes WHERE table_name = 'API_AUDIT_LOG' AND index_name = 'IDX_AUDIT_RECORD_HASH';
  IF column_count = 0 THEN EXECUTE IMMEDIATE 'CREATE INDEX idx_audit_record_hash ON api_audit_log (record_hash)'; END IF;
END;
