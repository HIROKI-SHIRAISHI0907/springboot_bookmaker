package dev.web.repository.master;

import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import lombok.extern.slf4j.Slf4j;

/**
 * 試合直前のラインアップ（2026-12-04 追加）: 試合予定マスタ（future_master）から試合ID（mid）を引く
 * @author shiraishitoshio
 */
@Slf4j
@Repository
public class PreMatchMasterRepository {

	private final NamedParameterJdbcTemplate masterJdbcTemplate;

	public PreMatchMasterRepository(@Qualifier("webMasterJdbcTemplate") NamedParameterJdbcTemplate masterJdbcTemplate) {
		this.masterJdbcTemplate = masterJdbcTemplate;
	}

	/**
	 * 国・ホーム・アウェーが同じ試合のうち、試合日時が at（無ければ今）に一番近いものの mid（無ければ null）。
	 * at は「yyyy-MM-dd HH:mm」など（日本時間）。
	 */
	public String findMid(String country, String home, String away, String at) {
		String k = "normalize(BTRIM(%s), NFKC)";
		String sql = "SELECT substring(game_link from 'mid=([^&#]+)') AS mid FROM future_master"
				+ " WHERE COALESCE(BTRIM(CAST(del_flg AS text)), '0') = '0' AND game_link LIKE '%mid=%'"
				+ " AND " + String.format(k, "home_team_name") + " = " + String.format(k, "CAST(:home AS text)")
				+ " AND " + String.format(k, "away_team_name") + " = " + String.format(k, "CAST(:away AS text)")
				+ " AND (CAST(:country AS text) = '' OR " + String.format(k, "split_part(game_team_category, ':', 1)")
				+ " = " + String.format(k, "CAST(:country AS text)") + ")"
				+ " AND future_time BETWEEN now() - INTERVAL '30 days' AND now() + INTERVAL '30 days'"
				+ " ORDER BY ABS(EXTRACT(EPOCH FROM (future_time - COALESCE("
				+ "   (CAST(NULLIF(CAST(:at AS text), '') AS timestamp) AT TIME ZONE 'Asia/Tokyo'), now()))))"
				+ " LIMIT 1";
		try {
			List<String> l = masterJdbcTemplate.queryForList(sql, new MapSqlParameterSource()
					.addValue("country", country == null ? "" : country)
					.addValue("home", home).addValue("away", away)
					.addValue("at", at == null ? "" : at.replace('T', ' ').replaceAll("([+-]\\d{2}:?\\d{2}|Z)$", "")),
					String.class);
			return l.isEmpty() ? null : l.get(0);
		} catch (Exception e) {
			log.warn("[PreMatch] 試合ID を引けませんでした e={}", e.toString());
			return null;
		}
	}
}
