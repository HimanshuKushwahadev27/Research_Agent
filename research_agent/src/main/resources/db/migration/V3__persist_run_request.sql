ALTER TABLE runs
    ADD COLUMN run_request_json TEXT NOT NULL DEFAULT '{}';
