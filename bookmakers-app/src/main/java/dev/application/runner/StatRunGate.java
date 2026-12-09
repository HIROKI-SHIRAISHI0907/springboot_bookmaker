package dev.application.runner;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * 4:00 の統計処理（B011 統計CSV作成・B006 統計CSV取り込み）を、前回から何も変わっていなければ動かさない（2026-12-09 追加）
 *
 * <p>直っていない試合しか残っていない日は、B011・B006 が毎回同じ理由で失敗するだけなので動かさない。</p>
 * <ul>
 *   <li>入力になるテーブルの「件数・最後の登録日時・最後の更新日時」を指紋（fingerprint）にして、
 *       前回 B011・B006 が終わったときの指紋（stat_run_gate）と同じなら動かさない。</li>
 *   <li>入力: soccer_bm の static_data（新しい試合・データカテゴリの統一・非表示）・csv_detail_manage、
 *       soccer_bm_master の future_master・country_league_master・country_league_season_master（シーズン登録）・
 *       league_name_alias（リーグ名の読み替え）・all_league_scrape_master・stat_size_finalize_master（CSV作成前詳細設定）。
 *       analyze_error_match（エラーの記録）は入力ではないので見ない。</li>
 *   <li>指紋は B011・B006 が終わった後に取って保存する（自分の更新で次の日に動いてしまわないように）。
 *       途中で落ちた（exit 9）ときは保存しない（次の日は動く）。</li>
 *   <li>動かさない日が {@link #DEFAULT_MAX_SKIP_DAYS} 日続いたら、変わっていなくても動かす（念のため）。
 *       日数は環境変数 STAT_GATE_MAX_SKIP_DAYS。</li>
 *   <li>止めない: 環境変数 BM_FORCE=true（管理画面から手動で起動したとき）、STAT_GATE=false（この仕組みを使わない）。
 *       stat_run_gate が無い・指紋を取れないときも動かす。</li>
 *   <li>B018（終了済データだけの試合の反映）は日数で対象が変わるため、止めない（B011 の続きで毎回動く）。</li>
 * </ul>
 */
@Slf4j
@Component
public class StatRunGate {

	/** B011・B006 で共通のキー（同じ入力を見るため） */
	public static final String KEY_STAT = "STAT";

	/** 変わっていなくても動かすまでの日数 */
	static final int DEFAULT_MAX_SKIP_DAYS = 7;

	/** soccer_bm の入力テーブル */
	static final List<String> BM_TABLES = List.of("static_data", "csv_detail_manage");

	/** soccer_bm_master の入力テーブル */
	static final List<String> MASTER_TABLES = List.of("future_master", "country_league_master",
			"country_league_season_master", "league_name_alias", "all_league_scrape_master", "stat_size_finalize_master");

	private final JdbcTemplate bm;

	private final JdbcTemplate master;

	public StatRunGate(@Qualifier("bmDataSource") DataSource bmDataSource,
			@Qualifier("masterDataSource") DataSource masterDataSource) {
		this.bm = new JdbcTemplate(bmDataSource);
		this.master = new JdbcTemplate(masterDataSource);
	}

	/** 判定の結果 */
	public static final class Decision {
		public final boolean run;
		public final String reason;

		Decision(boolean run, String reason) {
			this.run = run;
			this.reason = reason;
		}
	}

	/**
	 * 動かすか。
	 *
	 * @param job ログ用（B011 / B006）
	 */
	public Decision decide(String job) {
		if (isTrue(System.getenv("BM_FORCE"))) {
			return new Decision(true, "BM_FORCE=true（手動の起動）");
		}
		if (isFalse(System.getenv("STAT_GATE"))) {
			return new Decision(true, "STAT_GATE=false");
		}
		try {
			List<Map<String, Object>> rows = bm.queryForList(
					"SELECT fingerprint, last_run_time FROM stat_run_gate WHERE gate_key = ? AND del_flg = '0'", KEY_STAT);
			if (rows.isEmpty()) {
				return new Decision(true, "前回の記録なし（初回）");
			}
			String saved = (String) rows.get(0).get("fingerprint");
			Object lastRun = rows.get(0).get("last_run_time");
			Instant last = lastRun instanceof Timestamp ? ((Timestamp) lastRun).toInstant() : null;
			int maxDays = maxSkipDays();
			if (last == null || Duration.between(last, Instant.now()).toDays() >= maxDays) {
				return new Decision(true, "前回の実行から " + maxDays + " 日以上たったため（念のため実行）");
			}
			String now = fingerprint();
			if (!now.equals(saved)) {
				return new Decision(true, "前回の実行から変わったデータあり: " + diff(saved, now));
			}
			markSkipped();
			return new Decision(false, "前回の実行（" + last + "）から入力のデータ・マスタが変わっていない"
					+ "（新しい試合も、シーズン・データカテゴリ・リーグ名・CSV作成条件の修正も無い）");
		} catch (Exception e) {
			log.warn("[StatRunGate] 判定できないため実行します job={}, e={}", job, e.toString());
			return new Decision(true, "判定できない（" + e.getClass().getSimpleName() + "）");
		}
	}

	/** B011・B006 が終わった後に、今の指紋を保存する（失敗しても処理は止めない） */
	public void saveAfterRun(String job) {
		if (isFalse(System.getenv("STAT_GATE"))) {
			return;
		}
		try {
			String fp = fingerprint();
			int n = bm.update("""
					INSERT INTO stat_run_gate (gate_key, fingerprint, last_run_time, last_skip_time, skip_count, del_flg,
					    register_id, register_time, update_id, update_time)
					VALUES (?, ?, CURRENT_TIMESTAMP, NULL, 0, '0', ?, CURRENT_TIMESTAMP, ?, CURRENT_TIMESTAMP)
					ON CONFLICT (gate_key) DO UPDATE SET fingerprint = EXCLUDED.fingerprint,
					    last_run_time = CURRENT_TIMESTAMP, skip_count = 0, del_flg = '0',
					    update_id = EXCLUDED.update_id, update_time = CURRENT_TIMESTAMP
					""", KEY_STAT, fp, job, job);
			log.info("[StatRunGate] 実行後の状態を保存しました job={}, rows={}", job, n);
		} catch (Exception e) {
			log.warn("[StatRunGate] 実行後の状態を保存できませんでした（次回は実行されます） job={}, e={}", job, e.toString());
		}
	}

	/**
	 * 見送った日に、続きの B018 が終わった後の状態で指紋を取り直す（last_run_time は変えない）。
	 * B018 の登録（csv_detail_manage など）で、次の日に B011・B006 が動いてしまわないようにする。
	 */
	public void refreshAfterSkip() {
		if (isFalse(System.getenv("STAT_GATE"))) {
			return;
		}
		try {
			bm.update("UPDATE stat_run_gate SET fingerprint = ?, update_id = 'GATE', update_time = CURRENT_TIMESTAMP"
					+ " WHERE gate_key = ?", fingerprint(), KEY_STAT);
		} catch (Exception e) {
			log.warn("[StatRunGate] 見送り後の状態を保存できませんでした e={}", e.toString());
		}
	}

	private void markSkipped() {
		try {
			bm.update("UPDATE stat_run_gate SET last_skip_time = CURRENT_TIMESTAMP, skip_count = skip_count + 1,"
					+ " update_id = 'GATE', update_time = CURRENT_TIMESTAMP WHERE gate_key = ?", KEY_STAT);
		} catch (Exception e) {
			log.warn("[StatRunGate] 見送りを記録できませんでした e={}", e.toString());
		}
	}

	// =========================================================
	// 指紋
	// =========================================================

	/** 入力テーブルの「件数・最後の登録日時・最後の更新日時」をつないだもの（テーブル名=件数/登録/更新;…） */
	String fingerprint() {
		List<String> parts = new ArrayList<>();
		for (String t : BM_TABLES) {
			parts.add(tablePart(bm, t));
		}
		for (String t : MASTER_TABLES) {
			parts.add(tablePart(master, t));
		}
		return String.join(";", parts);
	}

	/** 1 テーブル分（テーブルが無ければ「名前=none」、日時の列が無ければその部分は「-」） */
	static String tablePart(JdbcTemplate jdbc, String table) {
		Integer exists = jdbc.queryForObject(
				"SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = current_schema() AND table_name = ?",
				Integer.class, table);
		if (exists == null || exists == 0) {
			return table + "=none";
		}
		List<String> cols = jdbc.queryForList(
				"SELECT column_name FROM information_schema.columns WHERE table_schema = current_schema() AND table_name = ?"
						+ " AND column_name IN ('register_time', 'update_time')",
				String.class, table);
		String reg = cols.contains("register_time") ? "COALESCE(CAST(MAX(register_time) AS text), '')" : "'-'";
		String upd = cols.contains("update_time") ? "COALESCE(CAST(MAX(update_time) AS text), '')" : "'-'";
		// テーブル名は固定の一覧からだけ渡す（外からの値は入らない）
		String v = jdbc.queryForObject("SELECT COUNT(*) || '/' || " + reg + " || '/' || " + upd + " FROM " + table, String.class);
		return table + "=" + v;
	}

	/** 変わったテーブルの名前（ログ用） */
	static String diff(String before, String after) {
		if (before == null) {
			return "前回の記録なし";
		}
		List<String> changed = new ArrayList<>();
		String[] a = after.split(";");
		for (String p : a) {
			if (!(";" + before + ";").contains(";" + p + ";")) {
				int i = p.indexOf('=');
				changed.add(i > 0 ? p.substring(0, i) : p);
			}
		}
		return changed.isEmpty() ? "（並びの違い）" : String.join(", ", changed);
	}

	static int maxSkipDays() {
		String v = System.getenv("STAT_GATE_MAX_SKIP_DAYS");
		try {
			int n = v == null || v.isBlank() ? DEFAULT_MAX_SKIP_DAYS : Integer.parseInt(v.trim());
			return n <= 0 ? DEFAULT_MAX_SKIP_DAYS : n;
		} catch (NumberFormatException e) {
			return DEFAULT_MAX_SKIP_DAYS;
		}
	}

	private static boolean isTrue(String v) {
		return v != null && "true".equalsIgnoreCase(v.trim());
	}

	private static boolean isFalse(String v) {
		return v != null && "false".equalsIgnoreCase(v.trim());
	}
}
