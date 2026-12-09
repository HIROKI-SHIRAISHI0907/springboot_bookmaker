package dev.web.api.bm_a099;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * 未反映データの「次の対応」を決める（2026-12-09 追加）
 *
 * <p>4:00 の統計処理（B011 → B006 → B018）は、直っていない試合を毎回同じ理由で失敗する。
 * 何を直せば次の 4:00 で反映されるかと、もう直っているか（反映見込み）を画面にアイコンで出す。</p>
 * <table border="1">
 *   <caption>種別ごとの対応</caption>
 *   <tr><th>種別</th><th>対応</th><th>反映見込み（READY）の判定</th></tr>
 *   <tr><td>SEASON_NOT_FOUND / SEASON_RESOLVE_FAILED</td><td>シーズンデータを登録（/admin/season）</td>
 *       <td>国・リーグのシーズンの行（有効・開始日あり）がある。リーグ名の別名（league_name_alias）・空白や全角半角の違いも見る</td></tr>
 *   <tr><td>INVALID_CATEGORY / ROUND_NOT_FOUND</td><td>データカテゴリを統一（/admin/data-category）</td>
 *       <td>同じ試合（match_id、無ければホーム・アウェー）の static_data に「国: リーグ - ラウンド N」の行がある</td></tr>
 *   <tr><td>CSV_CONDITION_SKIPPED</td><td>統計用CSV作成前詳細設定の条件を見直す（/admin/sub-input）</td><td>判定しない（CHECK）</td></tr>
 *   <tr><td>MISSING_VALUE / INVALID_VALUE</td><td>チーム名が空ならデータカテゴリ統一、それ以外は終了済データの取り直し（/admin/ingested）</td><td>判定しない（CHECK）</td></tr>
 *   <tr><td>上記以外（CSV_CREATE_FAILED・STAT_IMPORT_FAILED・UNEXPECTED など）</td><td>開発で調査（詳細のスタックトレース）</td><td>DEV</td></tr>
 * </table>
 * <p>対応済み（resolved_flg = true）の行には付けない。判定に失敗したときは CHECK にする（一覧は出す）。</p>
 */
@Slf4j
@Component
public class AnalyzeErrorActionJudge {

	private static final Pattern WS = Pattern.compile("\\s+");

	/** 「国: リーグ - ラウンド N」の形 */
	private static final Pattern ROUND_CATEGORY = Pattern.compile("^[^:]+:.+ラウンド\\s*[0-9]+\\s*$");

	/** IN 句 1 回の件数 */
	private static final int IN_CHUNK = 500;

	private final NamedParameterJdbcTemplate bmJdbcTemplate;

	private final NamedParameterJdbcTemplate masterJdbcTemplate;

	public AnalyzeErrorActionJudge(
			@Qualifier("bmJdbcTemplate") NamedParameterJdbcTemplate bmJdbcTemplate,
			@Qualifier("webMasterJdbcTemplate") NamedParameterJdbcTemplate masterJdbcTemplate) {
		this.bmJdbcTemplate = bmJdbcTemplate;
		this.masterJdbcTemplate = masterJdbcTemplate;
	}

	/** 一覧の各行に「次の対応」を入れる */
	public void apply(List<AnalyzeErrorDTO> items) {
		if (items == null || items.isEmpty()) {
			return;
		}
		Seasons seasons = needsSeason(items.stream().map(AnalyzeErrorDTO::getErrorType)) ? loadSeasons() : null;
		Map<String, Set<String>> categories = loadCategories(items);
		for (AnalyzeErrorDTO d : items) {
			if (Boolean.TRUE.equals(d.getResolvedFlg())) {
				continue;
			}
			d.setAction(judge(d.getErrorType(), d.getErrorField(), d.getCountry(), d.getLeague(), seasons,
					categories == null ? null : categories.get(matchKey(d))));
		}
	}

	/** 集計の各行に「次の対応」を入れる（データカテゴリは試合ごとに判定が要るので、集計では「要対応」と対応だけ出す） */
	public void applySummary(List<AnalyzeErrorSummaryDTO> list) {
		if (list == null || list.isEmpty()) {
			return;
		}
		Seasons seasons = needsSeason(list.stream().map(AnalyzeErrorSummaryDTO::getErrorType)) ? loadSeasons() : null;
		for (AnalyzeErrorSummaryDTO s : list) {
			if (s.getUnresolvedCount() == null || s.getUnresolvedCount() <= 0) {
				continue;
			}
			AnalyzeErrorAction a = judge(s.getErrorType(), s.getErrorField(), s.getCountry(), s.getLeague(), seasons, null);
			if ("CATEGORY".equals(a.getCode())) {
				a.setState(AnalyzeErrorAction.TODO);
				a.setNote("試合ごとの状態は一覧で確認");
			}
			s.setAction(a);
		}
	}

	// =========================================================
	// 判定
	// =========================================================

	static AnalyzeErrorAction judge(String errorType, String errorField, String country, String league,
			Seasons seasons, Set<String> categories) {
		String type = errorType == null ? "" : errorType.trim();
		switch (type) {
		case "SEASON_NOT_FOUND":
		case "SEASON_RESOLVE_FAILED": {
			String label = "シーズンデータを登録";
			if (isBlank(country) || isBlank(league)) {
				return AnalyzeErrorAction.of("SEASON", label, AnalyzeErrorAction.CHECK, "国・リーグが分からない",
						"/admin/season", "シーズンデータ取得情報");
			}
			if (seasons == null) {
				return AnalyzeErrorAction.of("SEASON", label, AnalyzeErrorAction.CHECK, "シーズンデータを読めませんでした",
						"/admin/season", "シーズンデータ取得情報");
			}
			String hit = seasons.find(country, league);
			return hit != null
					? AnalyzeErrorAction.of("SEASON", label, AnalyzeErrorAction.READY,
							"シーズンデータ登録済み（" + hit + "）。次の 4:00 で反映見込み", "/admin/season", "シーズンデータ取得情報")
					: AnalyzeErrorAction.of("SEASON", label, AnalyzeErrorAction.TODO,
							"「" + country.trim() + ": " + league.trim() + "」のシーズンデータ（開始日）が無い", "/admin/season", "シーズンデータ取得情報");
		}
		case "INVALID_CATEGORY":
		case "ROUND_NOT_FOUND": {
			String label = "INVALID_CATEGORY".equals(type) ? "データカテゴリ（国・リーグ）を統一" : "データカテゴリ（ラウンド）を統一";
			if (categories == null) {
				return AnalyzeErrorAction.of("CATEGORY", label, AnalyzeErrorAction.CHECK, "試合を特定できない",
						"/admin/data-category", "データカテゴリ統一管理");
			}
			String ok = categories.stream().filter(c -> ROUND_CATEGORY.matcher(c.trim()).matches()).findFirst().orElse(null);
			return ok != null
					? AnalyzeErrorAction.of("CATEGORY", label, AnalyzeErrorAction.READY,
							"「" + ok.trim() + "」に統一済み。次の 4:00 で反映見込み", "/admin/data-category", "データカテゴリ統一管理")
					: AnalyzeErrorAction.of("CATEGORY", label, AnalyzeErrorAction.TODO,
							"「国: リーグ - ラウンド N」のデータカテゴリが無い", "/admin/data-category", "データカテゴリ統一管理");
		}
		case "CSV_CONDITION_SKIPPED":
			return AnalyzeErrorAction.of("CONDITION", "CSV作成の条件を見直す", AnalyzeErrorAction.CHECK,
					"条件を変えて CSV ができれば、次の実行で自動で対応済みになる", "/admin/sub-input", "統計用CSV作成前詳細設定");
		case "MISSING_VALUE":
		case "INVALID_VALUE": {
			String f = errorField == null ? "" : errorField;
			if (f.contains("homeTeamName") || f.contains("awayTeamName")) {
				return AnalyzeErrorAction.of("CATEGORY", "チーム名を補正", AnalyzeErrorAction.CHECK,
						"チーム名が空。データカテゴリ統一でホーム・アウェーを直す", "/admin/data-category", "データカテゴリ統一管理");
			}
			return AnalyzeErrorAction.of("DATA", "終了済データを取り直す", AnalyzeErrorAction.CHECK,
					"値が空・読めない。終了済データの取得で取り直す（取り直しても同じなら開発で調査）", "/admin/ingested",
					"試合予定・リアルタイムデータ突合確認参照");
		}
		default:
			return AnalyzeErrorAction.of("DEV", "開発で調査", AnalyzeErrorAction.DEV,
					"画面の設定では直らない。詳細のスタックトレース・ログを確認", null, null);
		}
	}

	private static boolean needsSeason(java.util.stream.Stream<String> types) {
		return types.anyMatch(t -> "SEASON_NOT_FOUND".equals(t) || "SEASON_RESOLVE_FAILED".equals(t));
	}

	// =========================================================
	// シーズン
	// =========================================================

	/** 国・リーグのシーズン（squash した「国|リーグ」→ season_year）と別名 */
	static final class Seasons {
		final Map<String, String> byKey = new HashMap<>();
		/** squash した「国|別名」→ 正しいリーグ名 */
		final Map<String, String> alias = new HashMap<>();

		String find(String country, String league) {
			String hit = byKey.get(key(country, league));
			if (hit != null) {
				return hit;
			}
			String to = alias.get(key(country, league));
			return to == null ? null : byKey.get(key(country, to));
		}
	}

	private Seasons loadSeasons() {
		try {
			Seasons s = new Seasons();
			masterJdbcTemplate.query("SELECT country, league, season_year FROM country_league_season_master"
					+ " WHERE del_flg = '0' AND start_season_date IS NOT NULL", new MapSqlParameterSource(), rs -> {
						String y = rs.getString("season_year");
						s.byKey.putIfAbsent(key(rs.getString("country"), rs.getString("league")),
								isBlank(y) ? "開始日あり" : y.trim());
					});
			try {
				masterJdbcTemplate.query("SELECT country, alias_league, league FROM league_name_alias WHERE del_flg = '0'",
						new MapSqlParameterSource(), rs -> {
							s.alias.put(key(rs.getString("country"), rs.getString("alias_league")), rs.getString("league"));
						});
			} catch (Exception e) {
				log.warn("[AnalyzeErrorActionJudge] リーグ名の別名を読めませんでした e={}", e.toString());
			}
			return s;
		} catch (Exception e) {
			log.warn("[AnalyzeErrorActionJudge] シーズンデータを読めませんでした e={}", e.toString());
			return null;
		}
	}

	// =========================================================
	// データカテゴリ
	// =========================================================

	/** データカテゴリの判定が要る行の、試合ごとの static_data のカテゴリ（キーは {@link #matchKey}）。失敗したら null */
	private Map<String, Set<String>> loadCategories(List<AnalyzeErrorDTO> items) {
		List<AnalyzeErrorDTO> targets = new ArrayList<>();
		for (AnalyzeErrorDTO d : items) {
			if (!Boolean.TRUE.equals(d.getResolvedFlg())
					&& ("INVALID_CATEGORY".equals(d.getErrorType()) || "ROUND_NOT_FOUND".equals(d.getErrorType()))
					&& matchKey(d) != null) {
				targets.add(d);
			}
		}
		if (targets.isEmpty()) {
			return null;
		}
		Map<String, Set<String>> out = new HashMap<>();
		try {
			Set<String> mids = new LinkedHashSet<>();
			Set<String> homes = new LinkedHashSet<>();
			for (AnalyzeErrorDTO d : targets) {
				if (!isBlank(d.getMatchId())) {
					mids.add(d.getMatchId().trim());
				} else {
					homes.add(d.getHomeTeamName().trim());
				}
				out.putIfAbsent(matchKey(d), new LinkedHashSet<>());
			}
			for (List<String> chunk : chunks(mids)) {
				bmJdbcTemplate.query("SELECT DISTINCT match_id, data_category FROM static_data WHERE match_id IN (:ids)",
						new MapSqlParameterSource("ids", chunk), rs -> {
							Set<String> set = out.get("M|" + rs.getString("match_id"));
							if (set != null && rs.getString("data_category") != null) {
								set.add(rs.getString("data_category"));
							}
						});
			}
			for (List<String> chunk : chunks(homes)) {
				bmJdbcTemplate.query("SELECT DISTINCT home_team_name, away_team_name, data_category FROM static_data"
						+ " WHERE home_team_name IN (:homes)", new MapSqlParameterSource("homes", chunk), rs -> {
							Set<String> set = out.get("T|" + rs.getString("home_team_name") + "|" + rs.getString("away_team_name"));
							if (set != null && rs.getString("data_category") != null) {
								set.add(rs.getString("data_category"));
							}
						});
			}
			return out;
		} catch (Exception e) {
			log.warn("[AnalyzeErrorActionJudge] データカテゴリを読めませんでした e={}", e.toString());
			return null;
		}
	}

	/** 試合のキー（match_id があれば M|match_id、無ければ T|ホーム|アウェー。どちらも無ければ null） */
	static String matchKey(AnalyzeErrorDTO d) {
		if (!isBlank(d.getMatchId())) {
			return "M|" + d.getMatchId().trim();
		}
		if (!isBlank(d.getHomeTeamName()) && !isBlank(d.getAwayTeamName())) {
			return "T|" + d.getHomeTeamName().trim() + "|" + d.getAwayTeamName().trim();
		}
		return null;
	}

	private static List<List<String>> chunks(Set<String> values) {
		List<String> list = new ArrayList<>(values);
		List<List<String>> out = new ArrayList<>();
		for (int i = 0; i < list.size(); i += IN_CHUNK) {
			out.add(list.subList(i, Math.min(i + IN_CHUNK, list.size())));
		}
		return out;
	}

	/** 「国|リーグ」を NFKC・空白なしにしたキー */
	static String key(String country, String league) {
		return squash(country) + "|" + squash(league);
	}

	static String squash(String s) {
		if (s == null) {
			return "";
		}
		return WS.matcher(Normalizer.normalize(s, Normalizer.Form.NFKC)).replaceAll("");
	}

	private static boolean isBlank(String s) {
		return s == null || s.isBlank();
	}
}
