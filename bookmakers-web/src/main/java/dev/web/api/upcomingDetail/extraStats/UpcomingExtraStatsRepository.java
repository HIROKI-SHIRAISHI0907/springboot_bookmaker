package dev.web.api.upcomingDetail.extraStats;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import dev.web.repository.bm.StaticFutureTimes;
import dev.web.repository.bm.StaticOverviewSource;

/**
 * 試合予定の詳細の追加の統計（2026-12-13 追加）
 *
 * <p>元データは 2 種類。リーグごとに、統計 CSV から作った統計があればそれだけを使い、無ければ終了済の試合から作る。</p>
 * <ul>
 *   <li>統計（STATS）: team_match_final_stats（BM_M021。試合ごとの最終成績）・team_time_segment_stats（BM_M004。11 の時間帯）</li>
 *   <li>終了済の試合（FINISHED）: static_data。試合の一覧は順位表と同じ {@link StaticOverviewSource}（シーズンの範囲・試合日の決め方も同じ）、
 *       最終の数値は「終了済」の行、時間帯はリアルタイムの各行（スコア・カードの増えた行の時刻）から作る。</li>
 *   <li>team_location_master（soccer_bm_master）: チームの本拠地の緯度・経度</li>
 * </ul>
 */
@Repository
public class UpcomingExtraStatsRepository {

	private final NamedParameterJdbcTemplate bm;

	private final NamedParameterJdbcTemplate master;

	private final StaticFutureTimes staticFutureTimes;

	public UpcomingExtraStatsRepository(@Qualifier("bmJdbcTemplate") NamedParameterJdbcTemplate bm,
			@Qualifier("webMasterJdbcTemplate") NamedParameterJdbcTemplate master,
			StaticFutureTimes staticFutureTimes) {
		this.bm = bm;
		this.master = master;
		this.staticFutureTimes = staticFutureTimes;
	}

	/** チームの最終成績の 1 行（数値が分からないものは null） */
	public static class FinalRow {
		public String team;
		public Integer roundNo;
		public String matchId;
		public String ha;
		public String versus;
		public int goalsFor;
		public int goalsAgainst;
		/** WIN / LOSE / DRAW */
		public String result;
		public int redCard;
		public int oppositeRedCard;
		public int yellow;
		public int oppositeYellow;
		public String weather;
		/** スタッツ（自チーム / 相手） */
		public Double exp;
		public Double oppExp;
		public Double possession;
		public Double oppPossession;
		public Double shots;
		public Double oppShots;
		public Double shotsOn;
		public Double oppShotsOn;
		public Double bigChance;
		public Double oppBigChance;
		public Double corner;
		public Double oppCorner;
		public Double foul;
		public Double oppFoul;
		public Double offside;
		public Double oppOffside;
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

	/** 終了済の試合のリアルタイムの 1 行（時間帯を作る元） */
	public static class SnapshotRow {
		public String matchId;
		public String home;
		public String away;
		public String times;
		public Integer homeScore;
		public Integer awayScore;
		public Integer homeYellow;
		public Integer awayYellow;
		public Integer homeRed;
		public Integer awayRed;
	}

	// =========================================================
	// 統計（STATS）
	// =========================================================

	/** 国・リーグに統計 CSV から作った統計（team_match_final_stats）があるか */
	public boolean hasLeagueStats(String country, String league) {
		Boolean b = bm.queryForObject("SELECT EXISTS (SELECT 1 FROM team_match_final_stats WHERE country = :country AND league = :league)",
				new MapSqlParameterSource("country", country).addValue("league", league), Boolean.class);
		return Boolean.TRUE.equals(b);
	}

	/**
	 * チームの集計に使うシーズン・国・リーグ（統計）。国・リーグを指定したらそこの最新シーズン、無ければチームの最新の行。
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

	/** リーグ・シーズンの全チームの最終成績（順位を出すため全チーム） */
	public List<FinalRow> findLeagueFinals(String season, String country, String league) {
		String sql = """
				SELECT team_name, round_no, match_id, ha, versus_team_name, goals_for, goals_against, result,
				       red_card, opposite_red_card, yellow_card, opposite_yellow_card, weather,
				       exp, opposite_exp, donation, opposite_donation, shoot_all, opposite_shoot_all,
				       shoot_in, opposite_shoot_in, big_chance, opposite_big_chance, corner, opposite_corner,
				       foul, opposite_foul, offside, opposite_offside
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
			r.matchId = rs.getString("match_id");
			r.ha = rs.getString("ha");
			r.versus = rs.getString("versus_team_name");
			r.goalsFor = intOf(rs.getObject("goals_for"));
			r.goalsAgainst = intOf(rs.getObject("goals_against"));
			r.result = rs.getString("result");
			r.redCard = intOf(rs.getObject("red_card"));
			r.oppositeRedCard = intOf(rs.getObject("opposite_red_card"));
			r.yellow = intOf(rs.getObject("yellow_card"));
			r.oppositeYellow = intOf(rs.getObject("opposite_yellow_card"));
			r.weather = rs.getString("weather");
			r.exp = num(rs.getObject("exp"));
			r.oppExp = num(rs.getObject("opposite_exp"));
			r.possession = num(rs.getObject("donation"));
			r.oppPossession = num(rs.getObject("opposite_donation"));
			r.shots = num(rs.getObject("shoot_all"));
			r.oppShots = num(rs.getObject("opposite_shoot_all"));
			r.shotsOn = num(rs.getObject("shoot_in"));
			r.oppShotsOn = num(rs.getObject("opposite_shoot_in"));
			r.bigChance = num(rs.getObject("big_chance"));
			r.oppBigChance = num(rs.getObject("opposite_big_chance"));
			r.corner = num(rs.getObject("corner"));
			r.oppCorner = num(rs.getObject("opposite_corner"));
			r.foul = num(rs.getObject("foul"));
			r.oppFoul = num(rs.getObject("opposite_foul"));
			r.offside = num(rs.getObject("offside"));
			r.oppOffside = num(rs.getObject("opposite_offside"));
			return r;
		});
	}

	/** リーグ・シーズンの全チームの時間帯別の行 */
	public List<SegmentRow> findLeagueSegments(String season, String country, String league) {
		String sql = """
				SELECT match_id, team_name, opponent_team_name, ha, segment_order, time_segment,
				       goal_for, goal_against, red_card, yellow_card
				FROM team_time_segment_stats
				WHERE season = :season
				  AND data_category LIKE :category ESCAPE '\\\\'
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

	// =========================================================
	// 終了済の試合（FINISHED）
	// =========================================================

	/** 終了済の試合の一覧（チーム視点で 1 試合 2 行。順位表と同じ {@link StaticOverviewSource}） */
	public List<FinalRow> findFinishedMatches(String country, String league) {
		String sql = "SELECT team, opponent, ha, match_id, round_no, goals_for, goals_against, result"
				+ " FROM " + StaticOverviewSource.from(StaticOverviewSource.SEASON) + " WHERE season = :season";
		MapSqlParameterSource p = new MapSqlParameterSource("country", country).addValue("league", league)
				.addValue("season", StaticOverviewSource.SEASON)
				.addValue(StaticFutureTimes.PARAM, staticFutureTimes.json(country, league));
		return bm.query(sql, p, (rs, n) -> {
			FinalRow r = new FinalRow();
			r.team = rs.getString("team");
			r.versus = rs.getString("opponent");
			r.ha = rs.getString("ha");
			r.matchId = rs.getString("match_id");
			Object rn = rs.getObject("round_no");
			r.roundNo = rn == null ? null : intOf(rn);
			r.goalsFor = intOf(rs.getObject("goals_for"));
			r.goalsAgainst = intOf(rs.getObject("goals_against"));
			String res = rs.getString("result");
			r.result = "W".equals(res) ? "WIN" : "L".equals(res) ? "LOSE" : "DRAW";
			return r;
		});
	}

	/** 終了済の行（試合ごとに一番新しく取った 1 行）の数値 */
	public static class EndRow {
		public String matchId;
		public String home;
		public String away;
		public String weather;
		public Double[] h = new Double[9];
		public Double[] a = new Double[9];
	}

	/** EndRow.h / a の並び（yellow, red, exp, donation, shoot_all, shoot_in, big_chance, corner, foul）。offside は別 */
	public List<EndRow> findFinishedEndRows(Collection<String> matchIds) {
		List<EndRow> out = new ArrayList<>();
		if (matchIds == null || matchIds.isEmpty()) {
			return out;
		}
		List<String> ids = new ArrayList<>(matchIds);
		for (int i = 0; i < ids.size(); i += 500) {
			String sql = """
					SELECT DISTINCT ON (match_id) match_id, home_team_name, away_team_name, weather,
					       home_yellow_card, away_yellow_card, home_red_card, away_red_card, home_exp, away_exp,
					       home_donation, away_donation, home_shoot_all, away_shoot_all, home_shoot_in, away_shoot_in,
					       home_big_chance, away_big_chance, home_corner, away_corner, home_foul, away_foul,
					       home_offside, away_offside
					FROM static_data
					WHERE match_id IN (:ids) AND BTRIM(times) = '終了済'
					ORDER BY match_id, record_time DESC
					""";
			bm.query(sql, new MapSqlParameterSource("ids", ids.subList(i, Math.min(i + 500, ids.size()))), rs -> {
				EndRow e = new EndRow();
				e.matchId = rs.getString("match_id");
				e.home = rs.getString("home_team_name");
				e.away = rs.getString("away_team_name");
				e.weather = rs.getString("weather");
				String[] cols = { "yellow_card", "red_card", "exp", "donation", "shoot_all", "shoot_in", "big_chance", "corner", "foul" };
				for (int k = 0; k < cols.length; k++) {
					e.h[k] = num(rs.getObject("home_" + cols[k]));
					e.a[k] = num(rs.getObject("away_" + cols[k]));
				}
				e.h = append(e.h, num(rs.getObject("home_offside")));
				e.a = append(e.a, num(rs.getObject("away_offside")));
				out.add(e);
			});
		}
		return out;
	}

	/** 終了済の試合のリアルタイムの行（ペナルティ・取得エラーを除く。通番の順） */
	public List<SnapshotRow> findFinishedSnapshots(Collection<String> matchIds) {
		List<SnapshotRow> out = new ArrayList<>();
		if (matchIds == null || matchIds.isEmpty()) {
			return out;
		}
		List<String> ids = new ArrayList<>(matchIds);
		for (int i = 0; i < ids.size(); i += 500) {
			String sql = """
					SELECT match_id, home_team_name, away_team_name, times, home_score, away_score,
					       home_yellow_card, away_yellow_card, home_red_card, away_red_card
					FROM static_data
					WHERE match_id IN (:ids)
					  AND COALESCE(times, '') NOT LIKE '%ペナルティ%'
					  AND COALESCE(BTRIM(goal_time), '') <> '取得エラー'
					ORDER BY match_id, NULLIF(SUBSTRING(seq_key FROM '([0-9]+)$'), '')::BIGINT NULLS LAST, record_time
					""";
			bm.query(sql, new MapSqlParameterSource("ids", ids.subList(i, Math.min(i + 500, ids.size()))), rs -> {
				SnapshotRow s = new SnapshotRow();
				s.matchId = rs.getString("match_id");
				s.home = rs.getString("home_team_name");
				s.away = rs.getString("away_team_name");
				s.times = rs.getString("times");
				s.homeScore = intOrNull(rs.getObject("home_score"));
				s.awayScore = intOrNull(rs.getObject("away_score"));
				s.homeYellow = intOrNull(rs.getObject("home_yellow_card"));
				s.awayYellow = intOrNull(rs.getObject("away_yellow_card"));
				s.homeRed = intOrNull(rs.getObject("home_red_card"));
				s.awayRed = intOrNull(rs.getObject("away_red_card"));
				out.add(s);
			});
		}
		return out;
	}

	// =========================================================
	// 本拠地
	// =========================================================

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

	// =========================================================
	// 共通
	// =========================================================

	private static final Pattern NUM = Pattern.compile("-?\\d+(?:\\.\\d+)?");

	private static Double[] append(Double[] a, Double v) {
		Double[] b = java.util.Arrays.copyOf(a, a.length + 1);
		b[a.length] = v;
		return b;
	}

	static String escapeLike(String s) {
		return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
	}

	/** 数値・数字の文字列 → int（読めなければ 0） */
	static int intOf(Object o) {
		Double d = num(o);
		return d == null ? 0 : (int) Math.round(d);
	}

	static Integer intOrNull(Object o) {
		Double d = num(o);
		return d == null ? null : (int) Math.round(d);
	}

	/** 数値・「55%」「1.23」のような文字列の最初の数 → Double（読めなければ null） */
	static Double num(Object o) {
		if (o == null) {
			return null;
		}
		if (o instanceof Number) {
			return ((Number) o).doubleValue();
		}
		Matcher m = NUM.matcher(o.toString());
		return m.find() ? Double.valueOf(m.group()) : null;
	}
}
