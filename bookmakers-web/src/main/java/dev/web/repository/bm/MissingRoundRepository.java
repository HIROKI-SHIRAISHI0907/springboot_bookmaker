package dev.web.repository.bm;

import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import dev.web.repository.master.MissingRoundMasterRepository.TeamRound;

/**
 * ラウンドが欠けているチームの一覧（突合確認参照 bm_a011。2026-12-04 追加）の bm 側の読み取り
 * <p>リアルタイムデータ（static_data）の「チーム × ラウンド」。そのシーズンの試合（match_season）だけ。</p>
 * @author shiraishitoshio
 */
@Repository
public class MissingRoundRepository {

	private final NamedParameterJdbcTemplate bmJdbcTemplate;

	public MissingRoundRepository(@Qualifier("bmJdbcTemplate") NamedParameterJdbcTemplate bmJdbcTemplate) {
		this.bmJdbcTemplate = bmJdbcTemplate;
	}

	/**
	 * @param seasonYear シーズン（match_season.season_year）
	 */
	public List<TeamRound> findDataTeamRounds(String country, String league, String seasonYear) {
		String sql = "WITH g AS ("
				+ "  SELECT DISTINCT BTRIM(s.match_id) AS mid, BTRIM(s.home_team_name) AS home, BTRIM(s.away_team_name) AS away,"
				+ "         CAST(substring(BTRIM(s.data_category) from ' - ラウンド ([0-9]+)$') AS int) AS round"
				+ "  FROM match_season m"
				+ "  JOIN static_data s ON BTRIM(s.match_id) = m.match_id"
				+ "  WHERE m.country = :country AND m.league = :league AND m.season_year = :seasonYear"
				+ "    AND BTRIM(s.data_category) LIKE :prefix)"
				+ " SELECT DISTINCT team, round FROM ("
				+ "   SELECT home AS team, round FROM g UNION ALL SELECT away, round FROM g) x"
				+ " WHERE round IS NOT NULL";
		MapSqlParameterSource p = new MapSqlParameterSource()
				.addValue("country", country)
				.addValue("league", league)
				.addValue("seasonYear", seasonYear)
				.addValue("prefix", country + ": " + league + " - ラウンド %");
		List<TeamRound> out = new ArrayList<>();
		bmJdbcTemplate.query(sql, p, rs -> {
			TeamRound t = new TeamRound();
			t.team = rs.getString("team");
			t.round = rs.getInt("round");
			out.add(t);
		});
		return out;
	}
}
