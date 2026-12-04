package dev.web.repository.bm;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import dev.common.util.DateOffsetDecisionUtil;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;

/**
 * 試合予定の詳細のアイコン用（soccer_bm。2026-11-27 追加）
 * <ul>
 *   <li>{@link #findMatches}: チームのシーズンの試合（surface_overview_match。B006 の BM_M031。ラウンド番号のある試合）</li>
 *   <li>{@link #findMetric}: リーグ内の順位を付ける数値（チーム × 値 × 試合数）。統計のビュー（ha = '*'）から</li>
 *   <li>{@link #findStyleLabel}: チームのスタイル（team_style_profile.style_label）</li>
 *   <li>{@link #findTable}: リーグの勝ち点表（予定の試合のラウンドより前。2026-12-04 追加）</li>
 * </ul>
 * 国・リーグ・チーム名は前後空白を除いて NFKC 正規化して比べる（UpcomingDetailRepository と同じ）。
 * 統計がまだ無いリーグは season = {@link StaticOverviewSource#SEASON}（終了済の試合から作ったデータ）。
 * そのときビュー（ボール保持率など）・スタイルは出さない（2026-11-28 追加）。
 * @author shiraishitoshio
 */
@Slf4j
@Repository
public class UpcomingBadgeRepository {

	/** 1 試合（チーム視点） */
	@Data
	public static class MatchRow {
		private int roundNo;
		private String ha;
		private String opponent;
		private String result;
		private int goalsFor;
		private int goalsAgainst;
		private String phase;
		private String firstGoal;
		private boolean flowKnown;
		private boolean everTrailed;
		private Timestamp matchTime;
		/** サイト表示の順位（試合終了の時点。取れなければ null。2026-11-28 追加） */
		private Integer teamRank;
		/** 前半の得点・失点（分からなければ null。2026-12-04 追加） */
		private Integer goalsFor1st;
		private Integer goalsAgainst1st;
		/** リードした時間があったか（2026-12-04 追加） */
		private boolean everLed;
		/** 試合日（日本時間。2026-12-04 追加） */
		private LocalDate matchDate;
	}

	/** 勝ち点表の 1 チーム（2026-12-04 追加） */
	@Data
	public static class TableRow {
		private String team;
		private int played;
		private int points;
		private int goalDiff;
		private int goalsFor;
		/** 反映済みのラウンドの数（同じラウンドが 2 つあっても 1） */
		private int rounds;
		/** シーズンの総ラウンド数（分からなければ null） */
		private Integer totalRounds;
	}

	/** リーグ内の数値 1 チーム分 */
	@Data
	public static class MetricRow {
		private String team;
		private BigDecimal value;
		private int matchCount;
	}

	/**
	 * リーグ内の順位を付ける数値の定義。
	 * sql は「team・value・match_count」を返す。:season / :country / :league を使う。
	 */
	public enum Metric {
		GOALS_FOR("SELECT MAX(team) AS team, AVG(goals_for)::NUMERIC AS value, COUNT(*)::INTEGER AS match_count"
				+ " FROM surface_overview_match" + Where.LEAGUE + " GROUP BY " + Where.key("team")),
		GOALS_AGAINST("SELECT MAX(team) AS team, AVG(goals_against)::NUMERIC AS value, COUNT(*)::INTEGER AS match_count"
				+ " FROM surface_overview_match" + Where.LEAGUE + " GROUP BY " + Where.key("team")),
		POSSESSION(Where.view("team_style_profile", "possession", "sample_match_count")),
		PASS_ACCURACY(Where.view("team_style_profile", "pass_accuracy", "sample_match_count")),
		SHOTS(Where.view("team_attack_stats", "shots_per90", "match_count")),
		SHOTS_ON_TARGET(Where.view("team_attack_stats", "shots_on_target_per90", "match_count")),
		CORNERS(Where.view("team_attack_stats", "corners_per90", "match_count")),
		XG(Where.view("team_efficiency_stats", "CASE WHEN match_count > 0 THEN xg / match_count END", "match_count")),
		FINISHING(Where.view("team_efficiency_stats", "shot_to_goal_rate", "match_count")),
		SHOTS_CONCEDED(Where.view("team_defense_stats", "shots_conceded_per90", "match_count")),
		SAVE_RATE(Where.view("team_defense_stats", "save_rate", "match_count")),
		SCORED_FIRST(Where.view("team_goal_timing_stats", "scored_first_rate", "match_count")),
		LATE_GOALS(Where.view("team_goal_timing_stats", "CASE WHEN match_count > 0 THEN late_goals::NUMERIC / match_count END", "match_count")),
		LATE_CONCEDED(Where.view("team_goal_timing_stats", "CASE WHEN match_count > 0 THEN late_goals_conceded::NUMERIC / match_count END", "match_count")),
		/** 得失点差（合計。2026-12-04 追加） */
		GOAL_DIFF(Where.count("SUM(goals_for - goals_against)")),
		/** 逆転勝ちの数（2026-12-04 追加） */
		COMEBACK_WINS(Where.count("COUNT(*) FILTER (WHERE result = 'W' AND flow_known AND ever_trailed)")),
		/** 逆転負けの数（2026-12-04 追加） */
		COMEBACK_LOSSES(Where.count("COUNT(*) FILTER (WHERE result = 'L' AND flow_known AND ever_led)")),
		/** 退場者の数（static_data の最後の赤カード数を試合ごとに足す。統計のあるリーグだけ。2026-12-04 追加） */
		RED_CARDS("SELECT MAX(s.team) AS team, SUM(COALESCE(r.rc, 0))::NUMERIC AS value, COUNT(*)::INTEGER AS match_count"
				+ " FROM surface_overview_match AS s LEFT JOIN LATERAL ("
				+ "   SELECT MAX(CASE WHEN BTRIM(CAST(CASE WHEN s.ha = 'H' THEN d.home_red_card ELSE d.away_red_card END AS text)) ~ '^[0-9]+$'"
				+ "     THEN BTRIM(CAST(CASE WHEN s.ha = 'H' THEN d.home_red_card ELSE d.away_red_card END AS text))::INTEGER END) AS rc"
				+ "   FROM static_data d WHERE BTRIM(d.match_id) = BTRIM(s.match_id)) r ON TRUE"
				+ Where.LEAGUE + " GROUP BY " + Where.key("s.team"));

		private final String sql;

		Metric(String sql) {
			this.sql = sql;
		}
	}

	/** SQL の部品 */
	private static final class Where {
		static String key(String expr) {
			return "normalize(BTRIM(" + expr + "), NFKC)";
		}

		static final String LEAGUE = " WHERE season = :season"
				+ " AND " + key("country") + " = " + key("CAST(:country AS text)")
				+ " AND " + key("league") + " = " + key("CAST(:league AS text)");

		/** surface_overview_match のチームごとの集計（2026-12-04 追加） */
		static String count(String valueExpr) {
			return "SELECT MAX(team) AS team, (" + valueExpr + ")::NUMERIC AS value, COUNT(*)::INTEGER AS match_count"
					+ " FROM surface_overview_match" + LEAGUE + " GROUP BY " + key("team");
		}

		static String view(String view, String valueExpr, String countCol) {
			return "SELECT team, (" + valueExpr + ")::NUMERIC AS value, " + countCol + "::INTEGER AS match_count"
					+ " FROM " + view + LEAGUE + " AND ha = '*'";
		}
	}

	private final NamedParameterJdbcTemplate bmJdbcTemplate;

	/** 終了済の試合から作るデータの試合予定日時（StaticOverviewSource の :futureJson。2026-12-01 追加） */
	private final StaticFutureTimes staticFutureTimes;

	public UpcomingBadgeRepository(@Qualifier("bmJdbcTemplate") NamedParameterJdbcTemplate bmJdbcTemplate,
			StaticFutureTimes staticFutureTimes) {
		this.bmJdbcTemplate = bmJdbcTemplate;
		this.staticFutureTimes = staticFutureTimes;
	}

	/** チームのシーズンの試合（ラウンド番号のあるものだけ。ラウンド → 試合日時の順） */
	public List<MatchRow> findMatches(String country, String league, String season, String team) {
		String sql = "SELECT round_no, ha, opponent, result, goals_for, goals_against, phase, first_goal,"
				+ " flow_known, ever_trailed, match_time, team_rank, goals_for_1st, goals_against_1st, ever_led"
				+ " FROM " + StaticOverviewSource.from(season) + Where.LEAGUE
				+ " AND " + Where.key("team") + " = " + Where.key("CAST(:team AS text)")
				+ " AND round_no IS NOT NULL"
				+ " ORDER BY round_no, match_time NULLS FIRST";
		try {
			return queryMatches(sql, params(country, league, season).addValue("team", team));
		} catch (Exception e) {
			log.warn("[UpcomingBadge] 試合を取れませんでした season={} e={}", season, e.toString());
			return List.of();
		}
	}

	private List<MatchRow> queryMatches(String sql, MapSqlParameterSource p) {
		return bmJdbcTemplate.query(sql, p, (rs, n) -> {
			MatchRow r = new MatchRow();
			r.setRoundNo(rs.getInt("round_no"));
			r.setHa(rs.getString("ha"));
			r.setOpponent(rs.getString("opponent"));
			r.setResult(rs.getString("result"));
			r.setGoalsFor(rs.getInt("goals_for"));
			r.setGoalsAgainst(rs.getInt("goals_against"));
			r.setPhase(rs.getString("phase"));
			r.setFirstGoal(rs.getString("first_goal"));
			r.setFlowKnown(rs.getBoolean("flow_known"));
			r.setEverTrailed(rs.getBoolean("ever_trailed"));
			r.setMatchTime(rs.getTimestamp("match_time"));
			int tr = rs.getInt("team_rank");
			r.setTeamRank(rs.wasNull() ? null : tr);
			r.setGoalsFor1st((Integer) rs.getObject("goals_for_1st", Integer.class));
			r.setGoalsAgainst1st((Integer) rs.getObject("goals_against_1st", Integer.class));
			r.setEverLed(rs.getBoolean("ever_led"));
			r.setMatchDate(DateOffsetDecisionUtil.getJstDate(rs, "match_time"));
			return r;
		});
	}

	/** リーグ内の数値（値が無いチームは除く）。ビューが無い・失敗したときは空（アイコンを出さないだけ） */
	public List<MetricRow> findMetric(Metric metric, String country, String league, String season) {
		String sql = metric.sql;
		if (StaticOverviewSource.isStatic(season)) {
			// 終了済の試合から作ったデータで出せるのは得点・失点だけ（統計のビューはまだ無い）
			if (!sql.contains("FROM surface_overview_match") || metric == Metric.RED_CARDS) {
				return List.of();
			}
			sql = sql.replace("FROM surface_overview_match", "FROM " + StaticOverviewSource.from(season));
		}
		try {
			List<MetricRow> list = bmJdbcTemplate.query(sql, params(country, league, season), (rs, n) -> {
				MetricRow r = new MetricRow();
				r.setTeam(rs.getString("team"));
				r.setValue(rs.getBigDecimal("value"));
				r.setMatchCount(rs.getInt("match_count"));
				return r;
			});
			List<MetricRow> out = new ArrayList<>();
			for (MetricRow r : list) {
				if (r.getTeam() != null && r.getValue() != null) {
					out.add(r);
				}
			}
			return out;
		} catch (Exception e) {
			log.warn("[UpcomingBadge] {} を取れませんでした e={}", metric, e.toString());
			return List.of();
		}
	}

	/**
	 * リーグの勝ち点表（ラウンド番号のある試合。beforeRound があればそれより前のラウンドだけ。2026-12-04 追加）
	 */
	public List<TableRow> findTable(String country, String league, String season, Integer beforeRound) {
		boolean st = StaticOverviewSource.isStatic(season);
		String sql = "SELECT MAX(team) AS team, COUNT(*)::INTEGER AS played, COALESCE(SUM(points), 0)::INTEGER AS points,"
				+ " COALESCE(SUM(goals_for - goals_against), 0)::INTEGER AS goal_diff, COALESCE(SUM(goals_for), 0)::INTEGER AS goals_for,"
				+ " COUNT(DISTINCT round_no)::INTEGER AS rounds, " + (st ? "NULL::INTEGER" : "MAX(total_rounds)::INTEGER") + " AS total_rounds"
				+ " FROM " + StaticOverviewSource.from(season) + Where.LEAGUE
				+ " AND round_no IS NOT NULL AND (CAST(:before AS integer) IS NULL OR round_no < CAST(:before AS integer))"
				+ " GROUP BY " + Where.key("team");
		try {
			return bmJdbcTemplate.query(sql, params(country, league, season).addValue("before", beforeRound), (rs, n) -> {
				TableRow r = new TableRow();
				r.setTeam(rs.getString("team"));
				r.setPlayed(rs.getInt("played"));
				r.setPoints(rs.getInt("points"));
				r.setGoalDiff(rs.getInt("goal_diff"));
				r.setGoalsFor(rs.getInt("goals_for"));
				r.setRounds(rs.getInt("rounds"));
				r.setTotalRounds((Integer) rs.getObject("total_rounds", Integer.class));
				return r;
			});
		} catch (Exception e) {
			log.warn("[UpcomingBadge] 勝ち点表を取れませんでした e={}", e.toString());
			return List.of();
		}
	}

	/** チームのスタイル（無ければ null） */
	public String findStyleLabel(String country, String league, String season, String team) {
		if (StaticOverviewSource.isStatic(season)) {
			return null;
		}
		try {
			String sql = "SELECT style_label FROM team_style_profile" + Where.LEAGUE + " AND ha = '*'"
					+ " AND " + Where.key("team") + " = " + Where.key("CAST(:team AS text)") + " LIMIT 1";
			List<String> l = bmJdbcTemplate.queryForList(sql, params(country, league, season).addValue("team", team),
					String.class);
			return l.isEmpty() ? null : l.get(0);
		} catch (Exception e) {
			log.warn("[UpcomingBadge] スタイルを取れませんでした e={}", e.toString());
			return null;
		}
	}

	private MapSqlParameterSource params(String country, String league, String season) {
		return new MapSqlParameterSource()
				.addValue("country", country)
				.addValue("league", league)
				.addValue("season", season)
				.addValue(StaticFutureTimes.PARAM, StaticOverviewSource.isStatic(season)
						? staticFutureTimes.json(country, league) : "[]");
	}
}
