package dev.web.repository.bm;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import dev.web.api.bm_a041.MatchDateOverrideDTO;

/**
 * 試合日時補正（match_date_override。soccer_bm。2026-12-01 追加）
 * <ul>
 *   <li>{@link #findManualOnly}: 国・リーグの「手動取得の行しか無い試合」と、その日付の決まり方
 *       （手動設定 / 試合予定マスタ / 決められない）。キーは StaticOverviewSource と同じ。</li>
 *   <li>{@link #upsert} / {@link #delete}: 手動設定の登録・解除（解除は del_flg = '1'）。</li>
 * </ul>
 * @author shiraishitoshio
 */
@Repository
public class MatchDateOverrideRepository {

	private static String key(String expr) {
		return "normalize(BTRIM(" + expr + "), NFKC)";
	}

	private final NamedParameterJdbcTemplate bmJdbcTemplate;

	public MatchDateOverrideRepository(@Qualifier("bmJdbcTemplate") NamedParameterJdbcTemplate bmJdbcTemplate) {
		this.bmJdbcTemplate = bmJdbcTemplate;
	}

	/** 手動取得の行しか無い試合（直近 StaticOverviewSource.WINDOW_DAYS 日。未解決 → ラウンドの順） */
	public List<MatchDateOverrideDTO> findManualOnly(String country, String league, String futureJson) {
		String sql = "WITH y AS ("
				+ " SELECT BTRIM(d.home_team_name) AS home_team_name, BTRIM(d.away_team_name) AS away_team_name,"
				+ "        NULLIF(BTRIM(d.match_id), '') AS match_id, d.data_category, BTRIM(d.times) AS times, d.record_time,"
				+ "        NULLIF(SUBSTRING(normalize(d.data_category, NFKC) FROM 'ラウンド\\s*([0-9]+)'), '')::INTEGER AS round_no,"
				+ "        (BTRIM(COALESCE(CAST(d.add_manual_flg AS text), '')) = '1') AS manual"
				+ " FROM static_data d"
				+ " WHERE d.record_time >= CURRENT_TIMESTAMP - INTERVAL '" + StaticOverviewSource.WINDOW_DAYS + " days'"
				+ "   AND " + key("split_part(d.data_category, ':', 1)") + " = " + key("CAST(:country AS text)")
				+ "   AND " + key("split_part(split_part(d.data_category, ':', 2), ' - ', 1)") + " = " + key("CAST(:league AS text)")
				+ "), f AS ("
				+ " SELECT x.mid, CAST(x.t AS timestamp) AS t FROM json_to_recordset(CAST(:futureJson AS json)) AS x(mid text, t text, r integer)"
				+ "), g AS ("
				+ " SELECT " + StaticOverviewSource.matchKeyExpr("home_team_name", "away_team_name", "match_id", "round_no") + " AS mk,"
				+ "        MAX(match_id) AS match_id, MAX(round_no) AS round_no, MAX(data_category) AS data_category,"
				+ "        MAX(home_team_name) AS home, MAX(away_team_name) AS away,"
				+ "        MIN(record_time) AS first_time, MAX(record_time) AS last_time, COUNT(*)::INTEGER AS row_count,"
				+ "        BOOL_OR(times = '終了済') AS fin"
				+ " FROM y"
				+ " GROUP BY 1"
				+ " HAVING BOOL_AND(manual)"
				+ ")"
				+ " SELECT g.*, fm.t AS future_time, o.match_time AS override_time, o.note"
				+ " FROM g"
				+ " LEFT JOIN f fm ON fm.mid = g.match_id"
				+ " LEFT JOIN match_date_override o ON o.match_key = g.mk AND o.del_flg = '0'"
				+ " ORDER BY (o.match_time IS NULL AND fm.t IS NULL) DESC, g.round_no NULLS LAST, g.home";
		return bmJdbcTemplate.query(sql, new MapSqlParameterSource()
				.addValue("country", country == null ? "" : country)
				.addValue("league", league == null ? "" : league)
				.addValue("futureJson", futureJson == null ? "[]" : futureJson), (rs, n) -> {
					MatchDateOverrideDTO d = new MatchDateOverrideDTO();
					d.setMatchKey(rs.getString("mk"));
					d.setMatchId(rs.getString("match_id"));
					int r = rs.getInt("round_no");
					d.setRoundNo(rs.wasNull() ? null : r);
					d.setDataCategory(rs.getString("data_category"));
					d.setHome(rs.getString("home"));
					d.setAway(rs.getString("away"));
					d.setFirstRecordTime(text(rs.getTimestamp("first_time")));
					d.setLastRecordTime(text(rs.getTimestamp("last_time")));
					d.setRowCount(rs.getInt("row_count"));
					d.setFin(rs.getBoolean("fin"));
					d.setFutureTime(text(rs.getTimestamp("future_time")));
					d.setOverrideTime(text(rs.getTimestamp("override_time")));
					d.setNote(rs.getString("note"));
					d.setStatus(d.getOverrideTime() != null ? "OVERRIDE" : d.getFutureTime() != null ? "FUTURE" : "UNRESOLVED");
					return d;
				});
	}

	/** 手動設定（あれば更新・削除済みなら戻す） */
	public int upsert(String matchKey, String matchId, String country, String league, Integer roundNo, String home,
			String away, LocalDateTime matchTime, String note, String operator) {
		String sql = """
				INSERT INTO match_date_override (match_key, match_id, country, league, round_no, home_team, away_team,
				    match_time, note, del_flg, register_id, register_time, update_id, update_time)
				VALUES (:matchKey, :matchId, :country, :league, :roundNo, :home, :away,
				    :matchTime, :note, '0', :op, CURRENT_TIMESTAMP, :op, CURRENT_TIMESTAMP)
				ON CONFLICT (match_key) DO UPDATE SET
				    match_id = EXCLUDED.match_id, country = EXCLUDED.country, league = EXCLUDED.league,
				    round_no = EXCLUDED.round_no, home_team = EXCLUDED.home_team, away_team = EXCLUDED.away_team,
				    match_time = EXCLUDED.match_time, note = EXCLUDED.note, del_flg = '0',
				    update_id = EXCLUDED.update_id, update_time = CURRENT_TIMESTAMP
				""";
		return bmJdbcTemplate.update(sql, new MapSqlParameterSource()
				.addValue("matchKey", matchKey).addValue("matchId", matchId).addValue("country", country)
				.addValue("league", league).addValue("roundNo", roundNo).addValue("home", home).addValue("away", away)
				.addValue("matchTime", Timestamp.valueOf(matchTime)).addValue("note", note).addValue("op", operator));
	}

	/** 手動設定の解除（del_flg = '1'） */
	public int delete(String matchKey, String operator) {
		String sql = """
				UPDATE match_date_override SET del_flg = '1', update_id = :op, update_time = CURRENT_TIMESTAMP
				WHERE match_key = :matchKey AND del_flg = '0'
				""";
		return bmJdbcTemplate.update(sql, new MapSqlParameterSource().addValue("matchKey", matchKey).addValue("op", operator));
	}

	private static String text(Timestamp t) {
		return t == null ? null : t.toLocalDateTime().format(java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss"));
	}
}
