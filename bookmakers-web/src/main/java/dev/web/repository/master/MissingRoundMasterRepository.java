package dev.web.repository.master;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import dev.common.util.DateOffsetDecisionUtil;
import dev.web.api.dashboard.support.LeagueVisibility;

/**
 * ラウンドが欠けているチームの一覧（突合確認参照 bm_a011。2026-12-04 追加）の master 側の読み取り
 * <ul>
 *   <li>対象のリーグとシーズン（country_league_season_master。有効・開始日あり・スクレイピング対象）</li>
 *   <li>リーグのチーム（country_league_master。有効な行。リーグに有効な行が 1 つも無ければ無効な行＝シーズン終了で無効になったリーグ）</li>
 *   <li>試合予定（future_master）の、シーズン開始から今までの「チーム × ラウンド」</li>
 * </ul>
 * @author shiraishitoshio
 */
@Repository
public class MissingRoundMasterRepository {

	private final NamedParameterJdbcTemplate masterJdbcTemplate;

	public MissingRoundMasterRepository(@Qualifier("webMasterJdbcTemplate") NamedParameterJdbcTemplate masterJdbcTemplate) {
		this.masterJdbcTemplate = masterJdbcTemplate;
	}

	/** 対象のリーグ 1 つ */
	public static class LeagueSeason {
		public String country;
		public String league;
		public String seasonYear;
		public OffsetDateTime start;
	}

	/** チーム × ラウンド 1 件 */
	public static class TeamRound {
		public String team;
		public int round;
		/** 試合予定の日時が今より前か（リアルタイムデータは常に true。2026-12-04 追加） */
		public boolean past = true;
	}

	/**
	 * 対象のリーグ（国・リーグが空なら絞らない）
	 */
	public List<LeagueSeason> findLeagueSeasons(String country, String league) {
		String sql = "SELECT BTRIM(m.country) AS country, BTRIM(m.league) AS league, BTRIM(m.season_year) AS season_year,"
				+ " m.start_season_date"
				+ " FROM country_league_season_master m"
				+ " WHERE m.del_flg = '0' AND m.start_season_date IS NOT NULL"
				+ " AND (CAST(:country AS text) = '' OR BTRIM(m.country) = CAST(:country AS text))"
				+ " AND (CAST(:league AS text) = '' OR BTRIM(m.league) = CAST(:league AS text))"
				+ " AND " + LeagueVisibility.SCRAPE_VISIBLE
				+ " ORDER BY 1, 2";
		MapSqlParameterSource p = new MapSqlParameterSource()
				.addValue("country", country == null ? "" : country.trim())
				.addValue("league", league == null ? "" : league.trim());
		return masterJdbcTemplate.query(sql, p, (rs, n) -> {
			LeagueSeason s = new LeagueSeason();
			s.country = rs.getString("country");
			s.league = rs.getString("league");
			s.seasonYear = rs.getString("season_year");
			s.start = DateOffsetDecisionUtil.getOffsetDateTime(rs, "start_season_date");
			return s;
		});
	}

	/**
	 * リーグのチーム（有効な行。1 つも無ければ無効な行）
	 */
	public List<String> findTeams(String country, String league) {
		String sql = "WITH t AS ("
				+ "  SELECT BTRIM(team) AS team, del_flg FROM country_league_master"
				+ "  WHERE BTRIM(country) = :country AND BTRIM(league) = :league AND NULLIF(BTRIM(team), '') IS NOT NULL)"
				+ " SELECT DISTINCT team FROM t"
				+ " WHERE del_flg = '0' OR NOT EXISTS (SELECT 1 FROM t a WHERE a.del_flg = '0')"
				+ " ORDER BY 1";
		return masterJdbcTemplate.queryForList(sql,
				new MapSqlParameterSource("country", country).addValue("league", league), String.class);
	}

	/**
	 * 試合予定の「チーム × ラウンド」（シーズン開始の 1 日前から。カテゴリ「国: リーグ - ラウンド N」）。
	 * 2026-12-04 変更: これからの試合（延期で後ろにずれた試合など）も返す（past = false）
	 */
	public List<TeamRound> findFutureTeamRounds(String country, String league, OffsetDateTime start) {
		String sql = "SELECT x.team, x.round, BOOL_OR(x.future_time <= CURRENT_TIMESTAMP) AS past FROM ("
				+ "  SELECT BTRIM(home_team_name) AS team, CAST(substring(game_team_category from ' - ラウンド ([0-9]+)$') AS int) AS round,"
				+ "         future_time FROM future_master WHERE game_team_category LIKE :prefix"
				+ "  UNION ALL"
				+ "  SELECT BTRIM(away_team_name), CAST(substring(game_team_category from ' - ラウンド ([0-9]+)$') AS int),"
				+ "         future_time FROM future_master WHERE game_team_category LIKE :prefix"
				+ ") x"
				+ " WHERE x.round IS NOT NULL AND x.future_time >= :from"
				+ " GROUP BY x.team, x.round";
		MapSqlParameterSource p = new MapSqlParameterSource()
				.addValue("prefix", country + ": " + league + " - ラウンド %")
				.addValue("from", start.minusDays(1));
		List<TeamRound> out = new ArrayList<>();
		masterJdbcTemplate.query(sql, p, rs -> {
			TeamRound t = new TeamRound();
			t.team = rs.getString("team");
			t.round = rs.getInt("round");
			t.past = rs.getBoolean("past");
			out.add(t);
		});
		return out;
	}
}
