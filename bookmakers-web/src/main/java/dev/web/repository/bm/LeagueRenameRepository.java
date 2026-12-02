package dev.web.repository.bm;

import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import dev.web.api.bm_a042.LeagueNameStatDTO;

/**
 * リーグ名の置き換え（static_data.data_category。soccer_bm。2026-12-02 追加）
 * <p>data_category は「国: リーグ」か「国: リーグ - ラウンド N」。「国: リーグ」の部分だけを置き換え、
 * 後ろ（" - ラウンド N" など）はそのまま残す。「国: リーグ」が完全に一致する行か、その後ろが " - " で始まる行だけが対象
 * （「セリエ A」で「セリエ A ベターノ」が引っかからない）。</p>
 * @author shiraishitoshio
 */
@Repository
public class LeagueRenameRepository {

	/** 「国: リーグ」の部分 */
	private static final String PREFIX = "split_part(data_category, ' - ', 1)";

	/** :prefix に一致する行 */
	private static final String MATCH = "(data_category = :prefix OR left(data_category, char_length(:prefix) + 3) = :prefix || ' - ')";

	private static final String STAT_COLUMNS = " COUNT(*) AS row_cnt, COUNT(DISTINCT NULLIF(BTRIM(match_id), '')) AS matches,"
			+ " to_char(MIN(record_time), 'YYYY-MM-DD') AS first_day, to_char(MAX(record_time), 'YYYY-MM-DD') AS last_day,"
			+ " MIN(NULLIF(SUBSTRING(normalize(data_category, NFKC) FROM 'ラウンド\\s*([0-9]+)'), '')::INTEGER) AS min_round,"
			+ " MAX(NULLIF(SUBSTRING(normalize(data_category, NFKC) FROM 'ラウンド\\s*([0-9]+)'), '')::INTEGER) AS max_round";

	private final NamedParameterJdbcTemplate bmJdbcTemplate;

	public LeagueRenameRepository(@Qualifier("bmJdbcTemplate") NamedParameterJdbcTemplate bmJdbcTemplate) {
		this.bmJdbcTemplate = bmJdbcTemplate;
	}

	private static RowMapper<LeagueNameStatDTO> mapper() {
		return (rs, i) -> {
			LeagueNameStatDTO d = new LeagueNameStatDTO();
			String p = rs.getString("prefix");
			int c = p == null ? -1 : p.indexOf(':');
			d.setCountry(c < 0 ? p : p.substring(0, c).trim());
			d.setLeague(c < 0 ? "" : p.substring(c + 1).trim());
			d.setRows(rs.getLong("row_cnt"));
			d.setMatches(rs.getLong("matches"));
			d.setFirstDay(rs.getString("first_day"));
			d.setLastDay(rs.getString("last_day"));
			int min = rs.getInt("min_round");
			d.setMinRound(rs.wasNull() ? null : min);
			int max = rs.getInt("max_round");
			d.setMaxRound(rs.wasNull() ? null : max);
			return d;
		};
	}

	/** 「国: リーグ」ごとの件数（country を指定するとその国だけ） */
	public List<LeagueNameStatDTO> findLeagueStats(String country) {
		String sql = "SELECT " + PREFIX + " AS prefix," + STAT_COLUMNS
				+ " FROM static_data WHERE data_category LIKE '%:%'"
				+ (country == null || country.isBlank() ? "" : " AND split_part(data_category, ':', 1) = :country")
				+ " GROUP BY 1 ORDER BY 1";
		return bmJdbcTemplate.query(sql, new MapSqlParameterSource("country", country == null ? null : country.trim()), mapper());
	}

	/** 「国: リーグ」1 つの件数（行が無ければ null） */
	public LeagueNameStatDTO findStat(String prefix) {
		String sql = "SELECT CAST(:prefix AS text) AS prefix," + STAT_COLUMNS + " FROM static_data WHERE " + MATCH;
		List<LeagueNameStatDTO> list = bmJdbcTemplate.query(sql, new MapSqlParameterSource("prefix", prefix), mapper());
		return list.isEmpty() || list.get(0).getRows() == 0 ? null : list.get(0);
	}

	/** 旧と新の両方に行がある試合（match_id）の数 */
	public long countOverlapMatches(String fromPrefix, String toPrefix) {
		String sql = "SELECT COUNT(*) FROM ("
				+ " SELECT DISTINCT NULLIF(BTRIM(match_id), '') AS mid FROM static_data WHERE " + MATCH.replace(":prefix", ":fromPrefix")
				+ " INTERSECT"
				+ " SELECT DISTINCT NULLIF(BTRIM(match_id), '') AS mid FROM static_data WHERE " + MATCH.replace(":prefix", ":toPrefix")
				+ ") x WHERE mid IS NOT NULL";
		MapSqlParameterSource p = new MapSqlParameterSource().addValue("fromPrefix", fromPrefix).addValue("toPrefix", toPrefix);
		Long n = bmJdbcTemplate.queryForObject(sql, p, Long.class);
		return n == null ? 0L : n;
	}

	/** 「国: 旧リーグ」→「国: 新リーグ」（後ろの " - ラウンド N" などは残す） */
	public int rename(String fromPrefix, String toPrefix) {
		String sql = "UPDATE static_data SET"
				+ " data_category = :toPrefix || substr(data_category, char_length(:fromPrefix) + 1),"
				+ " update_time = CURRENT_TIMESTAMP"
				+ " WHERE " + MATCH.replace(":prefix", ":fromPrefix");
		MapSqlParameterSource p = new MapSqlParameterSource().addValue("fromPrefix", fromPrefix).addValue("toPrefix", toPrefix);
		return bmJdbcTemplate.update(sql, p);
	}
}
