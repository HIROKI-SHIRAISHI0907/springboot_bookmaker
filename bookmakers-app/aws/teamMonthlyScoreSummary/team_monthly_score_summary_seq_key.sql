-- team_monthly_score_summary の seq を「国|リーグ|チーム|H/A|年」に付け替える（soccer_bm。2026-12-07）
-- bookmakers-app の TeamMonthlyScoreSummaryWriter（登録または加算: INSERT … ON CONFLICT (seq)）をデプロイする前に流すこと。
-- 何度流しても同じ結果になる。
BEGIN;

-- ① 今の seq の型・長さ（確認用）
SELECT data_type, character_maximum_length FROM information_schema.columns
WHERE table_schema = current_schema() AND table_name = 'team_monthly_score_summary' AND column_name = 'seq';

-- ② seq の長さが足りなければ 400 文字まで広げる
DO $$
DECLARE n int;
BEGIN
  SELECT character_maximum_length INTO n FROM information_schema.columns
  WHERE table_schema = current_schema() AND table_name = 'team_monthly_score_summary' AND column_name = 'seq';
  IF n IS NOT NULL AND n < 400 THEN
    ALTER TABLE team_monthly_score_summary ALTER COLUMN seq TYPE varchar(400);
    RAISE NOTICE 'seq を varchar(%) から varchar(400) に広げました', n;
  END IF;
END $$;

-- ③ 同じキー（国・リーグ・チーム・H/A・年）の行が複数あれば、12 か月分を合算して 1 行にする
WITH d AS (
  SELECT ctid AS id,
       ROW_NUMBER() OVER (PARTITION BY BTRIM(COALESCE(country, '')) || '|' || BTRIM(COALESCE(league, '')) || '|' || BTRIM(COALESCE(team_name, '')) || '|' || BTRIM(COALESCE(ha, '')) || '|' || BTRIM(COALESCE(CAST(year AS text), '')) ORDER BY seq) AS rn,
       COUNT(*) OVER w AS n,
       SUM(CAST(COALESCE(NULLIF(BTRIM(CAST(jar_sum_score AS text)), ''), '0') AS INTEGER)) OVER w AS jar,
       SUM(CAST(COALESCE(NULLIF(BTRIM(CAST(feb_sum_score AS text)), ''), '0') AS INTEGER)) OVER w AS feb,
       SUM(CAST(COALESCE(NULLIF(BTRIM(CAST(mar_sum_score AS text)), ''), '0') AS INTEGER)) OVER w AS mar,
       SUM(CAST(COALESCE(NULLIF(BTRIM(CAST(apr_sum_score AS text)), ''), '0') AS INTEGER)) OVER w AS apr,
       SUM(CAST(COALESCE(NULLIF(BTRIM(CAST(may_sum_score AS text)), ''), '0') AS INTEGER)) OVER w AS may,
       SUM(CAST(COALESCE(NULLIF(BTRIM(CAST(jun_sum_score AS text)), ''), '0') AS INTEGER)) OVER w AS jun,
       SUM(CAST(COALESCE(NULLIF(BTRIM(CAST(jul_sum_score AS text)), ''), '0') AS INTEGER)) OVER w AS jul,
       SUM(CAST(COALESCE(NULLIF(BTRIM(CAST(aug_sum_score AS text)), ''), '0') AS INTEGER)) OVER w AS aug,
       SUM(CAST(COALESCE(NULLIF(BTRIM(CAST(sep_sum_score AS text)), ''), '0') AS INTEGER)) OVER w AS sep,
       SUM(CAST(COALESCE(NULLIF(BTRIM(CAST(oct_sum_score AS text)), ''), '0') AS INTEGER)) OVER w AS oct,
       SUM(CAST(COALESCE(NULLIF(BTRIM(CAST(nov_sum_score AS text)), ''), '0') AS INTEGER)) OVER w AS nov,
       SUM(CAST(COALESCE(NULLIF(BTRIM(CAST(dec_sum_score AS text)), ''), '0') AS INTEGER)) OVER w AS dec
  FROM team_monthly_score_summary
  WINDOW w AS (PARTITION BY BTRIM(COALESCE(country, '')) || '|' || BTRIM(COALESCE(league, '')) || '|' || BTRIM(COALESCE(team_name, '')) || '|' || BTRIM(COALESCE(ha, '')) || '|' || BTRIM(COALESCE(CAST(year AS text), '')))
), upd AS (
  UPDATE team_monthly_score_summary t SET
       jar_sum_score = d.jar,
       feb_sum_score = d.feb,
       mar_sum_score = d.mar,
       apr_sum_score = d.apr,
       may_sum_score = d.may,
       jun_sum_score = d.jun,
       jul_sum_score = d.jul,
       aug_sum_score = d.aug,
       sep_sum_score = d.sep,
       oct_sum_score = d.oct,
       nov_sum_score = d.nov,
       dec_sum_score = d.dec,
       update_time = CURRENT_TIMESTAMP
  FROM d WHERE t.ctid = d.id AND d.rn = 1 AND d.n > 1
  RETURNING 1
), del AS (
  DELETE FROM team_monthly_score_summary t USING d WHERE t.ctid = d.id AND d.rn > 1
  RETURNING 1
)
SELECT (SELECT COUNT(*) FROM upd) AS merged_keys, (SELECT COUNT(*) FROM del) AS deleted_rows;

-- ④ seq を付け替える
UPDATE team_monthly_score_summary
SET seq = BTRIM(COALESCE(country, '')) || '|' || BTRIM(COALESCE(league, '')) || '|' || BTRIM(COALESCE(team_name, '')) || '|' || BTRIM(COALESCE(ha, '')) || '|' || BTRIM(COALESCE(CAST(year AS text), ''))
WHERE seq IS DISTINCT FROM BTRIM(COALESCE(country, '')) || '|' || BTRIM(COALESCE(league, '')) || '|' || BTRIM(COALESCE(team_name, '')) || '|' || BTRIM(COALESCE(ha, '')) || '|' || BTRIM(COALESCE(CAST(year AS text), ''));

-- ⑤ seq に一意制約が無ければ付ける（主キーなどで既にあれば何もしない）
DO $$
BEGIN
  IF NOT EXISTS (
    SELECT 1 FROM pg_index i
    JOIN pg_attribute a ON a.attrelid = i.indrelid AND a.attnum = ANY (i.indkey)
    WHERE i.indrelid = 'team_monthly_score_summary'::regclass AND i.indisunique AND i.indnatts = 1 AND a.attname = 'seq'
  ) THEN
    CREATE UNIQUE INDEX uq_team_monthly_score_summary_seq ON team_monthly_score_summary (seq);
    RAISE NOTICE 'seq に一意制約を付けました';
  END IF;
END $$;

-- ⑥ 確認（付け替え後の件数と例）
SELECT COUNT(*) AS rows, COUNT(DISTINCT seq) AS seqs, MIN(seq) AS example FROM team_monthly_score_summary;
