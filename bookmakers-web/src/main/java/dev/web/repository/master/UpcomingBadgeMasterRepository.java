package dev.web.repository.master;

import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import lombok.Data;
import lombok.extern.slf4j.Slf4j;

/**
 * 試合予定の詳細のアイコン用（soccer_bm_master。2026-12-04 追加）
 * <ul>
 *   <li>{@link #findZone}: リーグの順位の圏（league_zone_master）とリーグレベル・チーム数（country_league_master）</li>
 *   <li>{@link #findDerbyName}: ダービーの組み合わせ（derby_master）</li>
 * </ul>
 * 国・リーグ・チーム名は前後空白を除いて NFKC 正規化して比べる。取れないときはアイコンを出さないだけ（例外は投げない）。
 * @author shiraishitoshio
 */
@Slf4j
@Repository
public class UpcomingBadgeMasterRepository {

	/** リーグの圏の設定（未設定の圏は 0） */
	@Data
	public static class ZoneRow {
		private Integer leagueLevel;
		private int teamCount;
		private int top;
		private int topPo;
		private int bottomPo;
		private int bottom;
	}

	private static final String K_COUNTRY = "normalize(BTRIM(country), NFKC) = normalize(BTRIM(CAST(:country AS text)), NFKC)";
	private static final String K_LEAGUE = "normalize(BTRIM(league), NFKC) = normalize(BTRIM(CAST(:league AS text)), NFKC)";

	private final NamedParameterJdbcTemplate masterJdbcTemplate;

	public UpcomingBadgeMasterRepository(@Qualifier("webMasterJdbcTemplate") NamedParameterJdbcTemplate masterJdbcTemplate) {
		this.masterJdbcTemplate = masterJdbcTemplate;
	}

	/** 圏の設定とリーグレベル・チーム数（圏が未設定なら 4 つとも 0。取れなければ null） */
	public ZoneRow findZone(String country, String league) {
		String sql = "SELECT z.top_count, z.top_po_count, z.bottom_po_count, z.bottom_count,"
				+ " (SELECT MIN(league_level) FROM country_league_master WHERE " + K_COUNTRY + " AND " + K_LEAGUE + ") AS league_level,"
				+ " (SELECT COUNT(DISTINCT team) FROM country_league_master WHERE " + K_COUNTRY + " AND " + K_LEAGUE
				+ "   AND del_flg = '0')::INTEGER AS team_count"
				+ " FROM (SELECT 1) AS one LEFT JOIN league_zone_master z ON "
				+ K_COUNTRY.replace("BTRIM(country)", "BTRIM(z.country)") + " AND " + K_LEAGUE.replace("BTRIM(league)", "BTRIM(z.league)")
				+ " LIMIT 1";
		try {
			List<ZoneRow> l = masterJdbcTemplate.query(sql, new MapSqlParameterSource("country", country).addValue("league", league),
					(rs, n) -> {
						ZoneRow z = new ZoneRow();
						z.setTop(rs.getInt("top_count"));
						z.setTopPo(rs.getInt("top_po_count"));
						z.setBottomPo(rs.getInt("bottom_po_count"));
						z.setBottom(rs.getInt("bottom_count"));
						z.setLeagueLevel((Integer) rs.getObject("league_level", Integer.class));
						z.setTeamCount(rs.getInt("team_count"));
						return z;
					});
			return l.isEmpty() ? null : l.get(0);
		} catch (Exception e) {
			log.warn("[UpcomingBadge] 圏の設定を取れませんでした e={}", e.toString());
			return null;
		}
	}

	/**
	 * ダービー名（ダービーでなければ null。ダービーだが名前が無ければ空文字）。ホーム・アウェーの並びは問わない。
	 */
	public String findDerbyName(String country, String home, String away) {
		String a = "normalize(BTRIM(CAST(:home AS text)), NFKC)";
		String b = "normalize(BTRIM(CAST(:away AS text)), NFKC)";
		String t1 = "normalize(BTRIM(team1), NFKC)";
		String t2 = "normalize(BTRIM(team2), NFKC)";
		String sql = "SELECT COALESCE(BTRIM(derby_name), '') FROM derby_master WHERE del_flg = '0' AND " + K_COUNTRY
				+ " AND ((" + t1 + " = " + a + " AND " + t2 + " = " + b + ") OR (" + t1 + " = " + b + " AND " + t2 + " = " + a + "))"
				+ " ORDER BY id LIMIT 1";
		try {
			List<String> l = masterJdbcTemplate.queryForList(sql,
					new MapSqlParameterSource("country", country).addValue("home", home).addValue("away", away), String.class);
			return l.isEmpty() ? null : l.get(0);
		} catch (Exception e) {
			log.warn("[UpcomingBadge] ダービーを取れませんでした e={}", e.toString());
			return null;
		}
	}
}
