package dev.web.api.upcomingDetail.extraStats;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 試合予定の詳細の追加の統計（2026-12-13 追加）
 * <ul>
 *   <li>team_match_final_stats（soccer_bm・BM_M021）: 試合ごとの最終成績（得点・失点・勝敗・退場・天気）</li>
 *   <li>team_time_segment_stats（soccer_bm・BM_M004）: 11 の時間帯ごとの得点・失点・退場</li>
 *   <li>team_location_master（soccer_bm_master）: チームの本拠地の緯度・経度</li>
 * </ul>
 */
@Repository
public class UpcomingExtraStatsRepository {

	private final NamedParameterJdbcTemplate bm;

	private final NamedParameterJdbcTemplate master;

	public UpcomingExtraStatsRepository(@Qualifier("bmJdbcTemplate") NamedParameterJdbcTemplate bm,
			@Qualifier("webMasterJdbcTemplate") NamedParameterJdbcTemplate master) {
		this.bm = bm;
		this.master = master;
	}

	/** チームの最終成績の 1 行 */
	public static class FinalRow {
		public String team;
		public Integer roundNo;
		public int yellow;
		public int oppositeYellow;
		public String matchId;
		public String ha;
		public String versus;
		public int goalsFor;
		public int goalsAgainst;
		public String result;
		public int redCard;
		public int oppositeRedCard;
		public String weather;
	}

	/** 時間帯の 1 行 */
	public static class SegmentRow {
		public String matchId;
		public String team;
		public String opponent;
		public String ha;
		public int order;
		public String segment;
		public int goalFor;
		public int goalAgainst;
		public int redCard;
		public int yellowCard;
	}

	/** チームの位置 */
	public static class Location {
		public String team;
		public String country;
		public double lat;
		public double lon;
	}

	/**
	 * チームの集計に使うシーズン・国・リーグ。国・リーグを指定したらそこの最新シーズン、無ければチームの最新の行。
	 * @return {season, country, league}。無ければ null
	 */
	public String[] findSeason(String team, String country, String league) {
		MapSqlParameterSource p = new MapSqlParameterSource("team", team).addValue("country", country).addValue("league", league);
		String sql = """
				SELECT season, country, league
				FROM team_match_final_stats
				WHERE team_name = :team
				  AND (CAST(:country AS text) IS NULL OR country = :country)
				  AND (CAST(:league AS text) IS NULL OR league = :league)
				ORDER BY season DESC, update_time DESC NULLS LAST
				LIMIT 1
				""";
		List<String[]> r = bm.query(sql, p, (rs, n) -> new String[] { rs.getString("season"), rs.getString("country"), rs.getString("league") });
		return r.isEmpty() ? null : r.get(0);
	}

	/** リーグ・シーズンの全チームの最終成績（2026-12-13: 順位を出すため全チーム） */
	public List<FinalRow> findLeagueFinals(String season, String country, String league) {
		String sql = """
				SELECT team_name, round_no, match_id, ha, versus_team_name, goals_for, goals_against, result,
				       red_card, opposite_red_card, yellow_card, opposite_yellow_card, weather
				FROM team_match_final_stats
				WHERE season = :season AND country = :country AND league = :league
				""";
		MapSqlParameterSource p = new MapSqlParameterSource("season", season)
				.addValue("country", country).addValue("league", league);
		return bm.query(sql, p, (rs, n) -> {
			FinalRow r = new FinalRow();
			r.team = rs.getString("team_name");
			Object rn = rs.getObject("round_no");
			r.roundNo = rn == null ? null : intOf(rn);
			r.yellow = intOf(rs.getObject("yellow_card"));
			r.oppositeYellow = intOf(rs.getObject("opposite_yellow_card"));
			r.matchId = rs.getString("match_id");
			r.ha = rs.getString("ha");
			r.versus = rs.getString("versus_team_name");
			r.goalsFor = intOf(rs.getObject("goals_for"));
			r.goalsAgainst = intOf(rs.getObject("goals_against"));
			r.result = rs.getString("result");
			r.redCard = intOf(rs.getObject("red_card"));
			r.oppositeRedCard = intOf(rs.getObject("opposite_red_card"));
			r.weather = rs.getString("weather");
			return r;
		});
	}

	/** リーグ・シーズンの全チームの時間帯別の行（2026-12-13: 順位を出すため全チーム） */
	public List<SegmentRow> findLeagueSegments(String season, String country, String league) {
		String sql = """
				SELECT match_id, team_name, opponent_team_name, ha, segment_order, time_segment,
				       goal_for, goal_against, red_card, yellow_card
				FROM team_time_segment_stats
				WHERE season = :season
				  AND data_category LIKE :category ESCAPE '\\'
				""";
		MapSqlParameterSource p = new MapSqlParameterSource("season", season)
				.addValue("category", escapeLike(country + ": " + league + " - ") + "%");
		return bm.query(sql, p, (rs, n) -> {
			SegmentRow r = new SegmentRow();
			r.matchId = rs.getString("match_id");
			r.team = rs.getString("team_name");
			r.opponent = rs.getString("opponent_team_name");
			r.ha = rs.getString("ha");
			r.order = intOf(rs.getObject("segment_order"));
			r.segment = rs.getString("time_segment");
			r.goalFor = intOf(rs.getObject("goal_for"));
			r.goalAgainst = intOf(rs.getObject("goal_against"));
			r.redCard = intOf(rs.getObject("red_card"));
			r.yellowCard = intOf(rs.getObject("yellow_card"));
			return r;
		});
	}

	/** チームの本拠地（緯度・経度があるもの） */
	public List<Location> findLocations(Collection<String> teams) {
		if (teams == null || teams.isEmpty()) {
			return new ArrayList<>();
		}
		String sql = """
				SELECT team_name, country,
				       COALESCE(latitude, latitude_en) AS lat, COALESCE(longitude, longitude_en) AS lon
				FROM team_location_master
				WHERE team_name IN (:teams)
				  AND COALESCE(latitude, latitude_en) IS NOT NULL
				  AND COALESCE(longitude, longitude_en) IS NOT NULL
				""";
		return master.query(sql, new MapSqlParameterSource("teams", teams), (rs, n) -> {
			Location l = new Location();
			l.team = rs.getString("team_name");
			l.country = rs.getString("country");
			l.lat = rs.getDouble("lat");
			l.lon = rs.getDouble("lon");
			return l;
		});
	}

	static String escapeLike(String s) {
		return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
	}

	/** 数値・数字の文字列 → int（読めなければ 0） */
	static int intOf(Object o) {
		if (o == null) {
			return 0;
		}
		if (o instanceof Number) {
			return ((Number) o).intValue();
		}
		try {
			return (int) Math.round(Double.parseDouble(o.toString().trim()));
		} catch (NumberFormatException e) {
			return 0;
		}
	}
}
