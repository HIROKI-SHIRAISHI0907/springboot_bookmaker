-- ============================================================================
-- team_monthly_score_summary（BM_M003）を surface_overview_match（BM_M031）から作り直す（2026-12-09）  soccer_bm で実行
--   BM_M003 は加算型（ON CONFLICT で足し込み）のため、B018 が毎朝同じ試合を取り込み直していた間に 2〜4 倍になっていた。
--   surface_overview_match は試合ごとの上書き（同じ試合は 1 行）なので、そこから得点を月ごとに合計し直す。
--   月は試合の開始日時（match_time）の月。BM_M003 の「最初の記録時刻の月」とは日付をまたぐ試合だけずれることがある。
--   ラウンド番号の無い試合は surface_overview_match に無いため、作り直した後は数えない。
--   1) まず SELECT だけ（BEGIN の前まで）流して件数を見る → 2) BEGIN〜COMMIT を流す。
-- ============================================================================

-- 1) 作り直した後の行数・得点の合計（確認用）
SELECT COUNT(*) AS rows_after, SUM(goals) AS goals_after
FROM (SELECT country, league, team, ha, game_year, SUM(goals_for) AS goals
      FROM surface_overview_match
      WHERE game_year IS NOT NULL AND game_month BETWEEN 1 AND 12 AND goals_for IS NOT NULL
      GROUP BY 1, 2, 3, 4, 5) x;

BEGIN;
CREATE TEMP TABLE tmss_backup ON COMMIT DROP AS SELECT * FROM team_monthly_score_summary;
DELETE FROM team_monthly_score_summary;
INSERT INTO team_monthly_score_summary (
  seq, country, league, team_name, ha, year,
  jar_sum_score, feb_sum_score, mar_sum_score, apr_sum_score, may_sum_score, jun_sum_score,
  jul_sum_score, aug_sum_score, sep_sum_score, oct_sum_score, nov_sum_score, dec_sum_score,
  register_id, register_time, update_id, update_time)
SELECT BTRIM(country) || '|' || BTRIM(league) || '|' || BTRIM(team) || '|' || BTRIM(ha) || '|' || CAST(game_year AS text),
       BTRIM(country), BTRIM(league), BTRIM(team), BTRIM(ha), game_year,
       SUM(goals_for) FILTER (WHERE game_month = 1),  SUM(goals_for) FILTER (WHERE game_month = 2),
       SUM(goals_for) FILTER (WHERE game_month = 3),  SUM(goals_for) FILTER (WHERE game_month = 4),
       SUM(goals_for) FILTER (WHERE game_month = 5),  SUM(goals_for) FILTER (WHERE game_month = 6),
       SUM(goals_for) FILTER (WHERE game_month = 7),  SUM(goals_for) FILTER (WHERE game_month = 8),
       SUM(goals_for) FILTER (WHERE game_month = 9),  SUM(goals_for) FILTER (WHERE game_month = 10),
       SUM(goals_for) FILTER (WHERE game_month = 11), SUM(goals_for) FILTER (WHERE game_month = 12),
       'REBUILD', CURRENT_TIMESTAMP, 'REBUILD', CURRENT_TIMESTAMP
FROM surface_overview_match
WHERE game_year IS NOT NULL AND game_month BETWEEN 1 AND 12 AND goals_for IS NOT NULL
GROUP BY BTRIM(country), BTRIM(league), BTRIM(team), BTRIM(ha), game_year;
-- 月の空欄（その月に試合なし）は 0 にそろえる
UPDATE team_monthly_score_summary SET
  jar_sum_score = COALESCE(jar_sum_score, '0'), feb_sum_score = COALESCE(feb_sum_score, '0'),
  mar_sum_score = COALESCE(mar_sum_score, '0'), apr_sum_score = COALESCE(apr_sum_score, '0'),
  may_sum_score = COALESCE(may_sum_score, '0'), jun_sum_score = COALESCE(jun_sum_score, '0'),
  jul_sum_score = COALESCE(jul_sum_score, '0'), aug_sum_score = COALESCE(aug_sum_score, '0'),
  sep_sum_score = COALESCE(sep_sum_score, '0'), oct_sum_score = COALESCE(oct_sum_score, '0'),
  nov_sum_score = COALESCE(nov_sum_score, '0'), dec_sum_score = COALESCE(dec_sum_score, '0');
SELECT (SELECT COUNT(*) FROM tmss_backup) AS rows_before, (SELECT COUNT(*) FROM team_monthly_score_summary) AS rows_after;
COMMIT;
