-- 交代選手が全員同じになった試合（B016 の選手 ID が取れずに紐づけを間違えたもの）を取り直す入力 JSON を作る（2026-12-06）
-- soccer_bm で実行 → 出てきた 1 行（JSON）をファイルに保存して S3 に置く
\pset format unaligned
\pset tuples_only on
WITH bad AS (
  SELECT DISTINCT match_id
  FROM (
    SELECT match_id, side
    FROM match_detail_lineup
    WHERE BTRIM(CAST(lineup_type AS text)) = 'ベンチ' AND NULLIF(BTRIM(sub_in_minute), '') IS NOT NULL
    GROUP BY match_id, side
    HAVING COUNT(*) >= 6 AND COUNT(DISTINCT sub_in_for_player_name) = 1
  ) x
)
SELECT json_agg(json_build_object('url', m.match_url, 'date', to_char(m.match_date, 'YYYY-MM-DD')) ORDER BY m.match_date)
FROM match_detail_match m JOIN bad b ON b.match_id = m.match_id
WHERE NULLIF(BTRIM(m.match_url), '') IS NOT NULL;
\pset format aligned
\pset tuples_only off
