-- ============================================================================
-- 統計テーブルの旧リーグ名を新しい名前にそろえる（2026-12-08 追加）  統計の DB（soccer_bm）で実行（まるごと貼れる）
--   リーグ名を置き換えた（league_name_alias に旧名 → 新名を登録した）あと、置き換え前に集計した統計の行を新しい名前にする。
--   これからの統計は B006 / BM_M097 が旧名の CSV を新しい名前に読み替えて集計するので、この SQL は 1 回だけでよい。
--   country と league の列を持つテーブルを全部見る。
--   1) v_update := false のまま流す → 旧名の行が何件あるかだけ出る（何も変えない）
--   2) v_update := true にして流す → 新しい名前に変える。新しい名前の行と重なるテーブル（同じチームの集計が両方にある等）は
--      変えずにメッセージを出す（そのテーブルは足し合わせが必要なので、そのリーグ分を消して作り直す）
-- ============================================================================
DO $$
DECLARE
  v_country  text    := 'ブラジル';            -- 国
  v_old      text    := 'セリエ A ベターノ';   -- 旧リーグ名
  v_new      text    := 'セリエ A';            -- 新リーグ名
  v_update   boolean := false;                 -- true で変える
  t record; n bigint;
BEGIN
  FOR t IN
    SELECT c1.table_schema AS s, c1.table_name AS tb
    FROM information_schema.columns c1
    JOIN information_schema.columns c2 ON c2.table_schema = c1.table_schema AND c2.table_name = c1.table_name AND c2.column_name = 'league'
    JOIN information_schema.tables it ON it.table_schema = c1.table_schema AND it.table_name = c1.table_name AND it.table_type = 'BASE TABLE'
    WHERE c1.column_name = 'country' AND c1.table_schema = 'public'
    ORDER BY c1.table_name
  LOOP
    EXECUTE format('SELECT count(*) FROM %I.%I WHERE country = $1 AND league = $2', t.s, t.tb) INTO n USING v_country, v_old;
    CONTINUE WHEN n = 0;
    IF NOT v_update THEN
      RAISE NOTICE '% : 旧名の行 % 件', t.tb, n;
      CONTINUE;
    END IF;
    BEGIN
      EXECUTE format('UPDATE %I.%I SET league = $3 WHERE country = $1 AND league = $2', t.s, t.tb) USING v_country, v_old, v_new;
      RAISE NOTICE '% : % 件を新しい名前に変えました', t.tb, n;
    EXCEPTION WHEN unique_violation THEN
      RAISE NOTICE '% : 新しい名前の行と重なるため変えていません（% 件）。このテーブルは作り直しが必要です', t.tb, n;
    END;
  END LOOP;
END $$;
