-- csv_detail_manage.source_type に 04（中断再開）を追加する（soccer_bm。2026-12-08）
-- 先に csv_detail_manage_source_type.sql（01 / 02 / 03）を流してあること。何度流しても同じ結果になる。
BEGIN;
ALTER TABLE csv_detail_manage DROP CONSTRAINT IF EXISTS csv_detail_manage_source_type_check;
ALTER TABLE csv_detail_manage ADD CONSTRAINT csv_detail_manage_source_type_check CHECK (source_type IN ('01', '02', '03', '04'));
COMMENT ON COLUMN csv_detail_manage.source_type IS '作られ方: 01=自動作成（B011 がリアルタイムデータから作成）/ 02=手動作成（手動データ。BM_M097）/ 03=欠け値（B011 の CSV で手動取得の行 add_manual_flg=1 を含む）/ 04=中断再開（途中で中断し別の日に再開した試合。B006 は取り込まない）';
SELECT conname, pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid = 'csv_detail_manage'::regclass AND conname = 'csv_detail_manage_source_type_check';
