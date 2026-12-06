package dev.web.repository.master;

import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import dev.common.util.DateOffsetDecisionUtil;
import dev.web.api.bm_a043.LeagueZoneDTO;

/**
 * 順位の圏の設定（league_zone_master。2026-12-04 追加）
 * @author shiraishitoshio
 */
@Repository
public class LeagueZoneWebRepository {

	private final NamedParameterJdbcTemplate masterJdbcTemplate;

	public LeagueZoneWebRepository(@Qualifier("webMasterJdbcTemplate") NamedParameterJdbcTemplate masterJdbcTemplate) {
		this.masterJdbcTemplate = masterJdbcTemplate;
	}

	/**
	 * シーズン情報の有効なリーグと、その圏の設定（国 → リーグレベル → リーグ の順）
	 */
	public List<LeagueZoneDTO> findAll() {
		String sql = """
				WITH s AS (
				  SELECT DISTINCT BTRIM(country) AS country, BTRIM(league) AS league
				  FROM country_league_season_master WHERE del_flg = '0'
				), t AS (
				  SELECT BTRIM(country) AS country, BTRIM(league) AS league,
				         MIN(league_level) AS league_level,
				         COUNT(DISTINCT team) FILTER (WHERE del_flg = '0')::INTEGER AS team_count
				  FROM country_league_master GROUP BY 1, 2
				)
				SELECT s.country, s.league, t.league_level, COALESCE(t.team_count, 0) AS team_count,
				       z.top_from, z.top_to, z.top_po_from, z.top_po_to,
				       z.bottom_po_from, z.bottom_po_to, z.bottom_from, z.bottom_to, z.update_time, z.update_id
				FROM s
				LEFT JOIN t ON t.country = s.country AND t.league = s.league
				LEFT JOIN league_zone_master z ON BTRIM(z.country) = s.country AND BTRIM(z.league) = s.league
				ORDER BY s.country COLLATE "ja-x-icu", t.league_level NULLS LAST, s.league COLLATE "ja-x-icu"
				""";
		return masterJdbcTemplate.query(sql, new MapSqlParameterSource(), (rs, n) -> {
			LeagueZoneDTO d = new LeagueZoneDTO();
			d.setCountry(rs.getString("country"));
			d.setLeague(rs.getString("league"));
			d.setLeagueLevel((Integer) rs.getObject("league_level", Integer.class));
			d.setTeamCount(rs.getInt("team_count"));
			d.setTopFrom(rs.getObject("top_from", Integer.class));
			d.setTopTo(rs.getObject("top_to", Integer.class));
			d.setTopPoFrom(rs.getObject("top_po_from", Integer.class));
			d.setTopPoTo(rs.getObject("top_po_to", Integer.class));
			d.setBottomPoFrom(rs.getObject("bottom_po_from", Integer.class));
			d.setBottomPoTo(rs.getObject("bottom_po_to", Integer.class));
			d.setBottomFrom(rs.getObject("bottom_from", Integer.class));
			d.setBottomTo(rs.getObject("bottom_to", Integer.class));
			d.setUpdateTime(DateOffsetDecisionUtil.getJstLocalDateTimeString(rs, "update_time"));
			d.setUpdateId(rs.getString("update_id"));
			return d;
		});
	}

	/** 登録・更新（2026-12-06 変更: 順位の範囲。v = [topFrom, topTo, topPoFrom, topPoTo, bottomPoFrom, bottomPoTo, bottomFrom, bottomTo]） */
	public int upsert(String country, String league, Integer[] v, String user) {
		String sql = """
				INSERT INTO league_zone_master (country, league, top_from, top_to, top_po_from, top_po_to,
				                                bottom_po_from, bottom_po_to, bottom_from, bottom_to,
				                                register_id, register_time, update_id, update_time)
				VALUES (:country, :league, :v0, :v1, :v2, :v3, :v4, :v5, :v6, :v7,
				        :user, CURRENT_TIMESTAMP, :user, CURRENT_TIMESTAMP)
				ON CONFLICT (country, league) DO UPDATE SET
				  top_from = EXCLUDED.top_from, top_to = EXCLUDED.top_to,
				  top_po_from = EXCLUDED.top_po_from, top_po_to = EXCLUDED.top_po_to,
				  bottom_po_from = EXCLUDED.bottom_po_from, bottom_po_to = EXCLUDED.bottom_po_to,
				  bottom_from = EXCLUDED.bottom_from, bottom_to = EXCLUDED.bottom_to,
				  update_id = EXCLUDED.update_id, update_time = CURRENT_TIMESTAMP
				""";
		MapSqlParameterSource p = new MapSqlParameterSource()
				.addValue("country", country).addValue("league", league).addValue("user", user);
		for (int i = 0; i < 8; i++) {
			p.addValue("v" + i, v[i], java.sql.Types.SMALLINT);
		}
		return masterJdbcTemplate.update(sql, p);
	}

	/** 設定を消す（全部空にしたとき） */
	public int delete(String country, String league) {
		return masterJdbcTemplate.update("DELETE FROM league_zone_master WHERE BTRIM(country) = :country AND BTRIM(league) = :league",
				new MapSqlParameterSource("country", country).addValue("league", league));
	}
}
