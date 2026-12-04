package dev.web.repository.bm;

import java.time.OffsetDateTime;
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
	 * リアルタイムデータのある「チーム × ラウンド」（2026-12-04 変更: match_season に無い試合も見る）
	 * <ul>
	 *   <li>match_season でそのシーズンと分かっている試合</li>
	 *   <li>match_season にまだ無い試合は、シーズン開始の 14 日前以降に取れた行（手動取得の行は除く。取り直した日が入るため）</li>
	 * </ul>
	 * @param seasonYear シーズン（match_season.season_year）
	 * @param from シーズン開始日時（null なら match_season の試合だけ）
	 */
	public List<TeamRound> findDataTeamRounds(String country, String league, String seasonYear, OffsetDateTime from) {
		String sql = "WITH g AS ("
				+ "  SELECT DISTINCT BTRIM(s.match_id) AS mid, BTRIM(s.home_team_name) AS home, BTRIM(s.away_team_name) AS away,"
				+ "         CAST(substring(BTRIM(s.data_category) from ' - ラウンド ([0-9]+)$') AS int) AS round"
				+ "  FROM static_data s"
				+ "  WHERE BTRIM(s.data_category) LIKE :prefix"
				+ "    AND (EXISTS (SELECT 1 FROM match_season m WHERE m.match_id = BTRIM(s.match_id)"
				+ "                 AND m.country = :country AND m.league = :league AND m.season_year = :seasonYear)"
				+ "      OR (CAST(:from AS timestamptz) IS NOT NULL"
				+ "          AND NOT EXISTS (SELECT 1 FROM match_season m WHERE m.match_id = BTRIM(s.match_id))"
				+ "          AND s.record_time >= CAST(:from AS timestamptz) - INTERVAL '14 days'"
				+ "          AND COALESCE(BTRIM(CAST(s.add_manual_flg AS text)), '') <> '1')))"
				+ " SELECT DISTINCT team, round FROM ("
				+ "   SELECT home AS team, round FROM g UNION ALL SELECT away, round FROM g) x"
				+ " WHERE round IS NOT NULL";
		MapSqlParameterSource p = new MapSqlParameterSource()
				.addValue("country", country)
				.addValue("league", league)
				.addValue("seasonYear", seasonYear == null ? "" : seasonYear)
				.addValue("from", from)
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
