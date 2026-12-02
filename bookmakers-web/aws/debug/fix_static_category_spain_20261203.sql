-- スペイン（ラ・リーガ / 2部）static_data の data_category を試合ID単位で直す（2026-12-03）
-- 対象: 同じ「ホーム＋アウェー＋現在のカテゴリ」に別シーズンの試合が混ざっていて、一括アップロード（キー指定）では直せない試合
-- 使い方: psql（soccer_bm）で 1 つずつ貼る → 件数を見て COMMIT; / ROLLBACK;

BEGIN;

CREATE TEMP TABLE fixsp (mid text PRIMARY KEY, cat text NOT NULL);
INSERT INTO fixsp (mid, cat) VALUES
('CIrbR4BN','スペイン: ラ・リーガ - ラウンド 23'),
('QesGrLbl','スペイン: ラ・リーガ - ラウンド 27'),
('4tB6m4o9','スペイン: ラ・リーガ - ラウンド 30'),
('tp9sPrLs','スペイン: ラ・リーガ - ラウンド 34'),
('6ots82LG','スペイン: ラ・リーガ - ラウンド 3'),
('KSIgZvKF','スペイン: ラ・リーガ - ラウンド 3'),
('GvI6ON5c','スペイン: ラ・リーガ - ラウンド 3'),
('Au6uQzs2','スペイン: ラ・リーガ - ラウンド 4'),
('MFH8mVvQ','スペイン: ラ・リーガ - ラウンド 4'),
('6qH1XIlS','スペイン: ラ・リーガ - ラウンド 4'),
('pWui9o1n','スペイン: ラ・リーガ - ラウンド 5'),
('SC0Jfnng','スペイン: ラ・リーガ - ラウンド 5'),
('rNqB5OH8','スペイン: ラ・リーガ - ラウンド 6'),
('00B1PI8s','スペイン: ラ・リーガ - ラウンド 7'),
('2a6TnEYO','スペイン: ラ・リーガ 2部 - ラウンド 8');

SELECT BTRIM(s.match_id) AS mid, BTRIM(s.data_category) AS now, f.cat AS new, COUNT(*) AS rows
FROM static_data s JOIN fixsp f ON f.mid = BTRIM(s.match_id)
WHERE BTRIM(COALESCE(s.data_category, '')) IS DISTINCT FROM f.cat
GROUP BY 1, 2, 3 ORDER BY 1;

UPDATE static_data s
SET data_category = f.cat, update_time = CURRENT_TIMESTAMP
FROM fixsp f
WHERE f.mid = BTRIM(s.match_id)
  AND BTRIM(COALESCE(s.data_category, '')) IS DISTINCT FROM f.cat;

-- 件数を見てから COMMIT;（おかしければ ROLLBACK;）
