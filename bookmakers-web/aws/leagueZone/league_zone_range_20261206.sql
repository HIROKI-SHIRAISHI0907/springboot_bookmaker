-- ============================================================================
-- 順位の圏の設定を「チーム数」から「順位の範囲（何位〜何位）」に変える（2026-12-06）  soccer_bm_master で実行
--   まるごと貼れる。何度流しても大丈夫（2 回目以降は何もしない）。
--   1) 範囲の列（*_from / *_to）を足す
--   2) 今のチーム数の設定を範囲に直して入れる（下位はチーム数＝country_league_master の有効なチーム数から計算）
--   3) チーム数の列（top_count など）を消す
-- ============================================================================
ALTER TABLE league_zone_master ADD COLUMN IF NOT EXISTS top_from       SMALLINT;  -- 優勝・昇格（1 部は優勝、2 部以下は自動昇格）
ALTER TABLE league_zone_master ADD COLUMN IF NOT EXISTS top_to         SMALLINT;
ALTER TABLE league_zone_master ADD COLUMN IF NOT EXISTS top_po_from    SMALLINT;  -- 昇格プレーオフ
ALTER TABLE league_zone_master ADD COLUMN IF NOT EXISTS top_po_to      SMALLINT;
ALTER TABLE league_zone_master ADD COLUMN IF NOT EXISTS bottom_po_from SMALLINT;  -- 降格プレーオフ・入れ替え戦
ALTER TABLE league_zone_master ADD COLUMN IF NOT EXISTS bottom_po_to   SMALLINT;
ALTER TABLE league_zone_master ADD COLUMN IF NOT EXISTS bottom_from    SMALLINT;  -- 自動降格
ALTER TABLE league_zone_master ADD COLUMN IF NOT EXISTS bottom_to      SMALLINT;

DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM information_schema.columns
             WHERE table_name = 'league_zone_master' AND column_name = 'top_count') THEN
    EXECUTE $q$
      UPDATE league_zone_master z SET
        top_from       = CASE WHEN COALESCE(z.top_count, 0) > 0 THEN 1 END,
        top_to         = CASE WHEN COALESCE(z.top_count, 0) > 0 THEN z.top_count END,
        top_po_from    = CASE WHEN COALESCE(z.top_po_count, 0) > 0 THEN COALESCE(z.top_count, 0) + 1 END,
        top_po_to      = CASE WHEN COALESCE(z.top_po_count, 0) > 0 THEN COALESCE(z.top_count, 0) + z.top_po_count END,
        bottom_po_from = CASE WHEN COALESCE(z.bottom_po_count, 0) > 0 AND t.n > 0 THEN t.n - COALESCE(z.bottom_count, 0) - z.bottom_po_count + 1 END,
        bottom_po_to   = CASE WHEN COALESCE(z.bottom_po_count, 0) > 0 AND t.n > 0 THEN t.n - COALESCE(z.bottom_count, 0) END,
        bottom_from    = CASE WHEN COALESCE(z.bottom_count, 0) > 0 AND t.n > 0 THEN t.n - z.bottom_count + 1 END,
        bottom_to      = CASE WHEN COALESCE(z.bottom_count, 0) > 0 AND t.n > 0 THEN t.n END
      FROM (
        SELECT z2.id,
               (SELECT COUNT(DISTINCT m.team) FILTER (WHERE m.del_flg = '0')::INTEGER
                  FROM country_league_master m
                 WHERE normalize(BTRIM(m.country), NFKC) = normalize(BTRIM(z2.country), NFKC)
                   AND normalize(BTRIM(m.league), NFKC) = normalize(BTRIM(z2.league), NFKC)) AS n
        FROM league_zone_master z2
      ) t
      WHERE t.id = z.id
        AND z.top_from IS NULL AND z.top_po_from IS NULL AND z.bottom_po_from IS NULL AND z.bottom_from IS NULL
    $q$;
    ALTER TABLE league_zone_master DROP COLUMN top_count;
    ALTER TABLE league_zone_master DROP COLUMN top_po_count;
    ALTER TABLE league_zone_master DROP COLUMN bottom_po_count;
    ALTER TABLE league_zone_master DROP COLUMN bottom_count;
  END IF;
END $$;

COMMENT ON TABLE league_zone_master IS '順位の圏（優勝・昇格 / 昇格PO / 降格PO / 降格 の順位の範囲。空 = その圏なし）。1 部は上位が優勝';

SELECT country, league, top_from, top_to, top_po_from, top_po_to, bottom_po_from, bottom_po_to, bottom_from, bottom_to
FROM league_zone_master ORDER BY country, league;
