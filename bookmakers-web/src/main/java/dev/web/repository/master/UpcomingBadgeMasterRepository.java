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

	/** リーグの圏の設定（順位の範囲。未設定の圏は null。2026-12-06 変更: チーム数 → 範囲） */
	@Data
	public static class ZoneRow {
		private Integer leagueLevel;
		private int teamCount;
		private Integer topFrom;
		private Integer topTo;
		private Integer topPoFrom;
		private Integer topPoTo;
		private Integer bottomPoFrom;
		private Integer bottomPoTo;
		private Integer bottomFrom;
		private Integer bottomTo;

		/** 範囲に入っているか（範囲が未設定なら false） */
		public static boolean in(Integer from, Integer to, int rank) {
			return from != null && to != null && from <= rank && rank <= to;
		}

		public boolean inTop(int rank) {
			return in(topFrom, topTo, rank);
		}

		public boolean inTopPo(int rank) {
			return in(topPoFrom, topPoTo, rank);
		}

		public boolean inBottomPo(int rank) {
			return in(bottomPoFrom, bottomPoTo, rank);
		}

		public boolean inBottom(int rank) {
			return in(bottomFrom, bottomTo, rank);
		}
	}

	private static final String K_COUNTRY = "normalize(BTRIM(country), NFKC) = normalize(BTRIM(CAST(:country AS text)), NFKC)";
	private static final String K_LEAGUE = "normalize(BTRIM(league), NFKC) = normalize(BTRIM(CAST(:league AS text)), NFKC)";

	private final NamedParameterJdbcTemplate masterJdbcTemplate;

	public UpcomingBadgeMasterRepository(@Qualifier("webMasterJdbcTemplate") NamedParameterJdbcTemplate masterJdbcTemplate) {
		this.masterJdbcTemplate = masterJdbcTemplate;
	}

	/** 圏の設定とリーグレベル・チーム数（圏が未設定なら範囲は全部 null。取れなければ null） */
	public ZoneRow findZone(String country, String league) {
		String sql = "SELECT z.top_from, z.top_to, z.top_po_from, z.top_po_to, z.bottom_po_from, z.bottom_po_to, z.bottom_from, z.bottom_to,"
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
						z.setTopFrom(rs.getObject("top_from", Integer.class));
						z.setTopTo(rs.getObject("top_to", Integer.class));
						z.setTopPoFrom(rs.getObject("top_po_from", Integer.class));
						z.setTopPoTo(rs.getObject("top_po_to", Integer.class));
						z.setBottomPoFrom(rs.getObject("bottom_po_from", Integer.class));
						z.setBottomPoTo(rs.getObject("bottom_po_to", Integer.class));
						z.setBottomFrom(rs.getObject("bottom_from", Integer.class));
						z.setBottomTo(rs.getObject("bottom_to", Integer.class));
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
