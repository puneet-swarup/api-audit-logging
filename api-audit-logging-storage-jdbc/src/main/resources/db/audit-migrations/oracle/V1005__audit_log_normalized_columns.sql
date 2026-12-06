DECLARE
  column_count NUMBER;
BEGIN
  SELECT COUNT(*) INTO column_count FROM user_tab_columns WHERE table_name = 'API_AUDIT_LOG' AND column_name = 'ACTOR';
  IF column_count = 0 THEN EXECUTE IMMEDIATE 'ALTER TABLE api_audit_log ADD actor VARCHAR2(255)'; END IF;
  SELECT COUNT(*) INTO column_count FROM user_tab_columns WHERE table_name = 'API_AUDIT_LOG' AND column_name = 'ACTION';
  IF column_count = 0 THEN EXECUTE IMMEDIATE 'ALTER TABLE api_audit_log ADD action VARCHAR2(255)'; END IF;
  SELECT COUNT(*) INTO column_count FROM user_tab_columns WHERE table_name = 'API_AUDIT_LOG' AND column_name = 'RESOURCE';
  IF column_count = 0 THEN EXECUTE IMMEDIATE 'ALTER TABLE api_audit_log ADD resource VARCHAR2(1024)'; END IF;
  SELECT COUNT(*) INTO column_count FROM user_tab_columns WHERE table_name = 'API_AUDIT_LOG' AND column_name = 'OUTCOME';
  IF column_count = 0 THEN EXECUTE IMMEDIATE 'ALTER TABLE api_audit_log ADD outcome VARCHAR2(16)'; END IF;
  SELECT COUNT(*) INTO column_count FROM user_indexes WHERE table_name = 'API_AUDIT_LOG' AND index_name = 'IDX_AUDIT_OUTCOME';
  IF column_count = 0 THEN EXECUTE IMMEDIATE 'CREATE INDEX idx_audit_outcome ON api_audit_log (outcome)'; END IF;
END;
