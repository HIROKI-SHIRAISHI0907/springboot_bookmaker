-- ============================================================================
-- 試合ごとのシーズン（2026-12-04 追加）  soccer_bm で実行（まるごと貼れる。何度流しても大丈夫）
--   B008 の最後に、まだシーズンが決まっていない試合を新しい順に（1 回 3,000 試合まで。ふだんは直近 14 日に記録した試合）決めて入れる。
--   今ある試合は、B008 を環境変数 B008_MATCHSEASON_DAYS=0・B008_MATCHSEASON_LIMIT=100000 で 1 回流して埋める。
--   source: FUTURE（試合予定の時刻で決めた）/ RECORD（試合中に記録した最初の時刻で決めた）/
--           UNKNOWN（手動取得しか無い・国リーグが分からない・シーズン情報が無い。season_year は空。1 日ごとに決め直す）
-- ============================================================================
CREATE TABLE IF NOT EXISTS match_season (
  match_id       VARCHAR(20)  PRIMARY KEY,
  country        TEXT,
  league         TEXT,
  season_year    TEXT,                    -- シーズン情報の season_year の書き方（例: 2026 / 2025/2026）。前のシーズンは年をずらしたもの
  match_time     TIMESTAMP,               -- 試合開始日時（日本時間）
  source         VARCHAR(10)  NOT NULL,   -- FUTURE / RECORD / UNKNOWN
  register_id    VARCHAR(255) NOT NULL DEFAULT 'SYSTEM',
  register_time  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_id      VARCHAR(255) NOT NULL DEFAULT 'SYSTEM',
  update_time    TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE  match_season IS '試合ごとのシーズン（B008 が決める）';
COMMENT ON COLUMN match_season.source IS 'FUTURE 試合予定の時刻 / RECORD 試合中の最初の記録 / UNKNOWN 決められない';
CREATE INDEX IF NOT EXISTS idx_match_season_league ON match_season (country, league, season_year);
SELECT COUNT(*) AS match_season_rows FROM match_season;
