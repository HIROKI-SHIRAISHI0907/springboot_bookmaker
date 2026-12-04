-- ブラジル: future_master の国が付いていないカテゴリ（「セリエ A ベターノ - …」「セリエ A …」「セリエ B …」）を
-- 「ブラジル: セリエ A …」「ブラジル: セリエ B …」にそろえる（2026-12-04）soccer_bm_master で実行
-- 対象: どちらかのチームがブラジルのチーム（country_league_master）の行だけ
-- まるごと貼る → 件数を見て COMMIT; / ROLLBACK;
BEGIN;
WITH br AS (
  SELECT DISTINCT normalize(BTRIM(team), NFKC) AS t FROM country_league_master
  WHERE BTRIM(country) = 'ブラジル' AND team IS NOT NULL
), upd AS (
  UPDATE future_master f
  SET game_team_category = 'ブラジル: ' || regexp_replace(BTRIM(f.game_team_category), '^セリエ A ベターノ', 'セリエ A'),
      update_time = CURRENT_TIMESTAMP
  WHERE strpos(f.game_team_category, ':') = 0
    AND BTRIM(f.game_team_category) ~ '^(セリエ A ベターノ|セリエ A|セリエ B)( - |$)'
    AND (normalize(BTRIM(f.home_team_name), NFKC) IN (SELECT t FROM br)
      OR normalize(BTRIM(f.away_team_name), NFKC) IN (SELECT t FROM br))
  RETURNING f.game_team_category AS new
)
SELECT regexp_replace(new, ' - .*$', '') AS league, COUNT(*) AS rows FROM upd GROUP BY 1 ORDER BY 1;
