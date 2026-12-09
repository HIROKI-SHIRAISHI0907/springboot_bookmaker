-- 2026-12-09 統計処理（B011・B006）の実行判定（soccer_bm）
-- 前回 B011・B006 が終わったときの入力データの状態（件数・最終登録日時・最終更新日時）を残し、
-- 次の 4:00 に何も変わっていなければ B011・B006 を動かさない（bookmakers-app StatRunGate）。
CREATE TABLE IF NOT EXISTS stat_run_gate (
    gate_key       VARCHAR(32)  NOT NULL,
    fingerprint    TEXT         NOT NULL,
    last_run_time  TIMESTAMPTZ,
    last_skip_time TIMESTAMPTZ,
    skip_count     INTEGER      NOT NULL DEFAULT 0,
    del_flg        CHAR(1)      NOT NULL DEFAULT '0',
    register_id    VARCHAR(64),
    register_time  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_id      VARCHAR(64),
    update_time    TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT stat_run_gate_pk PRIMARY KEY (gate_key)
);
COMMENT ON TABLE stat_run_gate IS '統計処理（B011・B006）の実行判定。前回の実行後の入力データの状態';
COMMENT ON COLUMN stat_run_gate.gate_key IS 'キー（STAT）';
COMMENT ON COLUMN stat_run_gate.fingerprint IS '入力テーブルの 件数/最終登録日時/最終更新日時';
COMMENT ON COLUMN stat_run_gate.last_run_time IS '最後に B011・B006 を動かした日時';
COMMENT ON COLUMN stat_run_gate.last_skip_time IS '最後に見送った日時';
COMMENT ON COLUMN stat_run_gate.skip_count IS '続けて見送った回数';
