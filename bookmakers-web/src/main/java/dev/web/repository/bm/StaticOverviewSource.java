package dev.web.repository.bm;

/**
 * 統計（surface_overview_match）がまだ無いリーグのための、static_data から作る代わりのデータ（2026-11-28 追加）。
 *
 * <p>surface_overview_match と同じ列名の副問い合わせ（チーム視点で 1 試合 2 行）を返す。
 * 画面の SQL は「FROM surface_overview_match」を {@link #from(String)} に置き換えるだけで同じように使える。
 * season は固定の {@link #SEASON}（"STATIC"）なので、WHERE season = :season もそのまま使える。</p>
 *
 * <p>統計ができたリーグは surface_overview_match を使う（こちらは毎回 static_data を集計するので重い）。
 * 呼び出し側は「最新シーズンが無いときだけ {@link #SEASON} を渡す」こと。</p>
 *
 * <p>作り方（bookmakers-app BM_M031 SurfaceOverviewStat と同じ考え方）</p>
 * <ul>
 *   <li>対象: 直近 {@value #WINDOW_DAYS} 日の、このリーグ（data_category の「国: リーグ」）の行。
 *       「ラウンド 1」があれば一番新しいラウンド 1 の 14 日前から（前のシーズンを混ぜない）。取得エラー行は除く。
 *       ラウンド 1 の日付は手動取得（add_manual_flg = '1'）の行を見ない（record_time が取り直した日で、試合の日ではないため。
 *       見ると開始が後ろにずれて、前半の節が丸ごと抜けていた。2026-11-29 修正）。</li>
 *   <li>1 試合 = match_id（無ければ ホーム・アウェー・ラウンド）。終了済（またはペナルティ）の行がある試合だけ。行は通番の数値順。</li>
 *   <li>スコア: 終了済の行のスコア（2026-12-05 追加）。無ければペナルティ以外で、スコアの入った最後の行。
 *       PK: ペナルティの最後の行（試合本体が同点のときだけ）。</li>
 *   <li>前半: 最初のハーフタイム（第一ハーフ）の行（最終スコア以下のときだけ）。後半 = 最終 − 前半。</li>
 *   <li>先制: 両者無得点 N / 最初に点が入った行が片方だけなら T / O / それ以外 U。</li>
 *   <li>推移が分かる（flow_known）: ペナルティ以外の行が 2 行以上。リードされた（ever_trailed）: どこかの行で負けていた。</li>
 *   <li>phase（序盤・中盤・終盤）は総ラウンド数が要るので null（そのアイコンは出ない）。</li>
 *   <li>team_rank: 最後の行のサイト表示の順位。</li>
 * </ul>
 *
 * <p>試合の日付（2026-12-01 変更）: 管理画面「試合日時補正」で入れた日時（match_date_override）→
 * 試合予定マスタ（future_master）の試合予定日時（試合 ID で突き合わせ。:futureJson）→
 * 無ければリアルタイムで取れた行（手動取得以外）の最初の record_time。
 * 手動取得（終了済データ取得の取り直し）の record_time は取り直した日なので使わない
 * （前のシーズンの試合を今シーズンに取り直すと、今シーズンの試合に混ざっていた）。
 * 手動取得の行しか無く、試合予定マスタにも無い試合は、日付が分からないので数えない（「試合日時補正」で日時を入れれば数える）。
 * 2026-12-05 追加: ただし match_season（B008 が付ける試合 → シーズン）でそのリーグの一番新しいシーズンの試合と分かっていれば数える。
 * 範囲の始まり（その日以降の試合だけ）は、シーズン情報の開始日時の 1 日前（2026-12-04 追加）→
 * 第 1 節の各試合の最初のリアルタイムの行のうち一番新しいもの → 試合予定マスタの第 1 節 の 14 日前。
 * （2026-12-04 変更: 以前は第 1 節のリアルタイムの行の一番新しい record_time を使っていたため、
 *   第 1 節を後から取り直した行（手動取得でない行）があると始まりが後ろにずれ、J3 の第 1〜3 節が丸ごと抜けていた）</p>
 * 取れていない試合があると、勝ち点などは実際より少なくなる（画面に注意書きを出す）。
 * :country / :league / :futureJson（{@link StaticFutureTimes#json}）のパラメータを使う。
 * @author shiraishitoshio
 */
public final class StaticOverviewSource {

	/** 終了済の試合から作ったデータのシーズン（固定値） */
	public static final String SEASON = "STATIC";

	/** 見る日数 */
	/**
	 * 見る日数（2026-12-05 変更: 300 → 400。ブラジルのように 1 月末に始まって 12 月に終わるシーズンは 300 日では
	 * 第 1〜2 節が範囲の外になっていた。前のシーズンの試合は「範囲の始まり」（シーズン開始日時など）で除く）
	 */
	static final int WINDOW_DAYS = 400;

	private StaticOverviewSource() {
	}

	/** 1 試合のキー（match_id、無ければ「ホーム|アウェー|ラウンド」）の SQL 式。alias は static_data の行の別名（例: "y"） */
	public static String matchKeyExpr(String home, String away, String matchId, String roundNo) {
		return "COALESCE(" + matchId + ", " + key(home) + " || '|' || " + key(away) + " || '|' || COALESCE(" + roundNo + "::text, ''))";
	}

	/** 統計から作ったデータか */
	public static boolean isStatic(String season) {
		return SEASON.equals(season);
	}

	/** FROM に書くもの（統計なら surface_overview_match、STATIC なら代わりの副問い合わせ） */
	public static String from(String season) {
		return isStatic(season) ? DERIVED : "surface_overview_match";
	}

	private static String key(String expr) {
		return "normalize(BTRIM(" + expr + "), NFKC)";
	}

	private static final String ORDER_ASC = "ORDER BY seq_no NULLS LAST, record_time";
	private static final String ORDER_DESC = "ORDER BY seq_no DESC NULLS LAST, record_time DESC";

	private static String side(boolean home) {
		String t = home ? "home" : "away";
		String o = home ? "away" : "home";
		String gf = home ? "fh" : "fa";
		String ga = home ? "fa" : "fh";
		String hf = home ? "hh" : "hta";
		String ha = home ? "hta" : "hh";
		String f1f = home ? "f1h" : "f1a";
		String f1a = home ? "f1a" : "f1h";
		String pf = home ? "ph" : "pa";
		String pa = home ? "pa" : "ph";
		return " SELECT '" + SEASON + "'::text AS season, country, league,"
				+ " " + t + " AS team, " + o + " AS opponent, '" + (home ? "H" : "A") + "'::text AS ha,"
				+ " match_id, round_no, NULL::text AS phase, match_date AS match_time,"
				+ " " + gf + " AS goals_for, " + ga + " AS goals_against,"
				+ " CASE WHEN " + gf + " > " + ga + " THEN 'W' WHEN " + gf + " < " + ga + " THEN 'L' ELSE 'D' END AS result,"
				+ " CASE WHEN " + gf + " > " + ga + " THEN 3 WHEN " + gf + " < " + ga + " THEN 0 ELSE 1 END AS points,"
				+ " CASE WHEN ht_ok THEN " + hf + " END AS goals_for_1st,"
				+ " CASE WHEN ht_ok THEN " + gf + " - " + hf + " END AS goals_for_2nd,"
				+ " CASE WHEN ht_ok THEN " + ha + " END AS goals_against_1st,"
				+ " CASE WHEN ht_ok THEN " + ga + " - " + ha + " END AS goals_against_2nd,"
				+ " CASE WHEN " + gf + " = 0 AND " + ga + " = 0 THEN 'N'"
				+ "      WHEN " + f1f + " IS NULL THEN 'U'"
				+ "      WHEN " + f1f + " > 0 AND " + f1a + " = 0 THEN 'T'"
				+ "      WHEN " + f1a + " > 0 AND " + f1f + " = 0 THEN 'O' ELSE 'U' END AS first_goal,"
				+ " (n_regular >= 2) AS flow_known,"
				+ " COALESCE(" + (home ? "away_led" : "home_led") + ", FALSE) AS ever_trailed,"
				+ " COALESCE(" + (home ? "home_led" : "away_led") + ", FALSE) AS ever_led,"
				+ " CASE WHEN BTRIM(" + t + "_rank) ~ '^[0-9]+$' THEN BTRIM(" + t + "_rank)::INTEGER END AS team_rank,"
				+ " (" + pf + " IS NOT NULL AND fh = fa) AS pk_flg,"
				+ " CASE WHEN fh = fa THEN " + pf + " END AS pk_goals_for,"
				+ " CASE WHEN fh = fa THEN " + pa + " END AS pk_goals_against"
				+ " FROM gg";
	}

	private static final String DERIVED = "(WITH y AS ("
			+ " SELECT BTRIM(d.home_team_name) AS home_team_name, BTRIM(d.away_team_name) AS away_team_name,"
			+ "        BTRIM(d.times) AS times, d.record_time, NULLIF(BTRIM(d.match_id), '') AS match_id,"
			+ "        CAST(d.home_rank AS text) AS home_rank, CAST(d.away_rank AS text) AS away_rank,"
			+ "        CASE WHEN BTRIM(d.home_score) ~ '^[0-9]+$' THEN BTRIM(d.home_score)::INTEGER END AS hs,"
			+ "        CASE WHEN BTRIM(d.away_score) ~ '^[0-9]+$' THEN BTRIM(d.away_score)::INTEGER END AS aws,"
			+ "        NULLIF(SUBSTRING(d.seq_key FROM '([0-9]+)$'), '')::BIGINT AS seq_no,"
			+ "        NULLIF(SUBSTRING(normalize(d.data_category, NFKC) FROM 'ラウンド\\s*([0-9]+)'), '')::INTEGER AS round_no,"
			+ "        BTRIM(split_part(d.data_category, ':', 1)) AS country,"
			+ "        BTRIM(split_part(split_part(d.data_category, ':', 2), ' - ', 1)) AS league,"
			+ "        (COALESCE(d.times, '') LIKE '%ペナルティ%') AS pk,"
			+ "        (BTRIM(COALESCE(CAST(d.add_manual_flg AS text), '')) = '1') AS manual"
			+ " FROM static_data d"
			+ " WHERE d.record_time >= CURRENT_TIMESTAMP - INTERVAL '" + WINDOW_DAYS + " days'"
			+ "   AND " + key("split_part(d.data_category, ':', 1)") + " = " + key("CAST(:country AS text)")
			+ "   AND " + key("split_part(split_part(d.data_category, ':', 2), ' - ', 1)") + " = " + key("CAST(:league AS text)")
			+ "   AND COALESCE(BTRIM(d.goal_time), '') <> '取得エラー'"
			+ "   AND COALESCE(BTRIM(d.goal_team_member), '') <> '取得エラー'"
			+ "), f AS ("
			+ " SELECT x.mid, CAST(x.t AS timestamp) AS t, x.r"
			+ " FROM json_to_recordset(CAST(:" + StaticFutureTimes.PARAM + " AS json)) AS x(mid text, t text, r integer)"
			+ "), st AS ("
			+ " SELECT COALESCE((SELECT MAX(t) FROM f WHERE mid = '" + StaticFutureTimes.SEASON_START_MID + "') - INTERVAL '1 day',"
			+ "                 (SELECT MAX(ft) FROM (SELECT MIN(record_time) AS ft FROM y WHERE round_no = 1 AND NOT manual"
			+ "                    GROUP BY COALESCE(match_id, home_team_name || '|' || away_team_name)) q) - INTERVAL '14 days',"
			+ "                 (SELECT MAX(t) FROM f WHERE r = 1 AND t <= CURRENT_TIMESTAMP) - INTERVAL '14 days',"
			+ "                 CURRENT_TIMESTAMP - INTERVAL '" + WINDOW_DAYS + " days') AS from_time"
			+ "), z AS ("
			+ " SELECT y.*, " + matchKeyExpr("y.home_team_name", "y.away_team_name", "y.match_id", "y.round_no") + " AS mk"
			+ " FROM y"
			+ "), g AS ("
			+ " SELECT mk, MAX(round_no) AS round_no, MAX(country) AS country, MAX(league) AS league, MAX(match_id) AS match_id,"
			+ "  (ARRAY_AGG(home_team_name " + ORDER_DESC + ") FILTER (WHERE NOT pk))[1] AS home,"
			+ "  (ARRAY_AGG(away_team_name " + ORDER_DESC + ") FILTER (WHERE NOT pk))[1] AS away,"
			// 最終スコア: 終了済の行のスコア（一番新しく取った行）を優先。無ければペナルティ以外でスコアの入った最後の行（2026-12-05 変更）
			+ "  COALESCE((ARRAY_AGG(hs ORDER BY record_time DESC) FILTER (WHERE times = '終了済' AND hs IS NOT NULL AND aws IS NOT NULL))[1],"
			+ "           (ARRAY_AGG(hs " + ORDER_DESC + ") FILTER (WHERE NOT pk AND hs IS NOT NULL AND aws IS NOT NULL))[1]) AS fh,"
			+ "  COALESCE((ARRAY_AGG(aws ORDER BY record_time DESC) FILTER (WHERE times = '終了済' AND hs IS NOT NULL AND aws IS NOT NULL))[1],"
			+ "           (ARRAY_AGG(aws " + ORDER_DESC + ") FILTER (WHERE NOT pk AND hs IS NOT NULL AND aws IS NOT NULL))[1]) AS fa,"
			+ "  (ARRAY_AGG(hs " + ORDER_ASC + ") FILTER (WHERE NOT pk AND times IN ('ハーフタイム', '第一ハーフ') AND hs IS NOT NULL AND aws IS NOT NULL))[1] AS hh,"
			+ "  (ARRAY_AGG(aws " + ORDER_ASC + ") FILTER (WHERE NOT pk AND times IN ('ハーフタイム', '第一ハーフ') AND hs IS NOT NULL AND aws IS NOT NULL))[1] AS hta,"
			+ "  (ARRAY_AGG(hs " + ORDER_ASC + ") FILTER (WHERE NOT pk AND hs + aws > 0))[1] AS f1h,"
			+ "  (ARRAY_AGG(aws " + ORDER_ASC + ") FILTER (WHERE NOT pk AND hs + aws > 0))[1] AS f1a,"
			+ "  BOOL_OR(hs > aws) FILTER (WHERE NOT pk) AS home_led,"
			+ "  BOOL_OR(aws > hs) FILTER (WHERE NOT pk) AS away_led,"
			+ "  COUNT(*) FILTER (WHERE NOT pk) AS n_regular,"
			+ "  (ARRAY_AGG(record_time " + ORDER_DESC + ") FILTER (WHERE NOT pk))[1] AS match_time,"
			+ "  MIN(record_time) FILTER (WHERE NOT manual) AS live_time,"
			+ "  (ARRAY_AGG(home_rank " + ORDER_DESC + ") FILTER (WHERE NOT pk))[1] AS home_rank,"
			+ "  (ARRAY_AGG(away_rank " + ORDER_DESC + ") FILTER (WHERE NOT pk))[1] AS away_rank,"
			+ "  (ARRAY_AGG(hs " + ORDER_DESC + ") FILTER (WHERE pk AND hs IS NOT NULL AND aws IS NOT NULL))[1] AS ph,"
			+ "  (ARRAY_AGG(aws " + ORDER_DESC + ") FILTER (WHERE pk AND hs IS NOT NULL AND aws IS NOT NULL))[1] AS pa"
			+ " FROM z"
			+ " WHERE mk IN (SELECT mk FROM z WHERE times = '終了済' OR pk)"
			+ " GROUP BY mk"
			+ "), gg AS ("
			+ " SELECT g.*, (hh IS NOT NULL AND hta IS NOT NULL AND hh <= fh AND hta <= fa) AS ht_ok,"
			+ "        COALESCE(ov.match_time, fm.t, g.live_time) AS match_date"
			+ " FROM g LEFT JOIN f fm ON fm.mid = g.match_id"
			+ " LEFT JOIN match_date_override ov ON ov.match_key = g.mk AND ov.del_flg = '0'"
			+ " WHERE fh IS NOT NULL AND fa IS NOT NULL AND home IS NOT NULL AND away IS NOT NULL"
			+ "   AND (COALESCE(ov.match_time, fm.t, g.live_time) >= (SELECT from_time FROM st)"
			// 日付が分からない試合（手動取得の行しか無く、試合予定マスタにも無い）は、match_season でそのリーグの
			// 一番新しいシーズンの試合と分かっていれば数える（2026-12-05 追加。ブラジルの第 3〜21 節がまとめて抜けていた）
			+ "        OR (COALESCE(ov.match_time, fm.t, g.live_time) IS NULL AND EXISTS ("
			+ "             SELECT 1 FROM match_season ms WHERE ms.match_id = g.match_id"
			+ "               AND ms.season_year = (SELECT MAX(m2.season_year) FROM match_season m2"
			+ "                                     WHERE m2.country = ms.country AND m2.league = ms.league))))"
			+ ")"
			+ side(true)
			+ " UNION ALL"
			+ side(false)
			+ ") som";
}
