package dev.web.repository.bm;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import lombok.Data;
import lombok.extern.slf4j.Slf4j;

/**
 * 試合直前のラインアップ（2026-12-04 追加）: チームの最近の試合のメンバー・監督（B016 の match_detail_lineup・match_detail_formation）
 * <p>主力欠場（よくスタメンで出ている選手が欠場）・エース復帰（チームの得点王が前の試合に出ていなかった）・
 * 新監督初陣・監督交代の判定に使う。チーム名は前後空白を除いて NFKC 正規化して比べる（どれか 1 つの名前に合えばよい）。</p>
 * @author shiraishitoshio
 */
@Slf4j
@Repository
public class PreMatchHistoryRepository {

	/** 1 試合 × 1 選手 */
	@Data
	public static class LineupRow {
		private String matchId;
		private LocalDate matchDate;
		private String playerName;
		private boolean starter;
		private boolean played;
		private int goals;
	}

	/** 1 試合の監督 */
	@Data
	public static class CoachRow {
		private String matchId;
		private LocalDate matchDate;
		private String coach;
	}

	private static final String TEAM = "normalize(BTRIM(team_name), NFKC) IN (:teams)";

	private final NamedParameterJdbcTemplate bmJdbcTemplate;

	public PreMatchHistoryRepository(@Qualifier("bmJdbcTemplate") NamedParameterJdbcTemplate bmJdbcTemplate) {
		this.bmJdbcTemplate = bmJdbcTemplate;
	}

	/** before より前の、チームの新しい試合 limit 件のメンバー（新しい試合が先） */
	public List<LineupRow> findRecentLineups(Collection<String> teams, LocalDate before, int limit) {
		if (teams.isEmpty()) {
			return List.of();
		}
		String sql = "WITH m AS ("
				+ "  SELECT match_id, MAX(match_date) AS d FROM match_detail_lineup"
				+ "  WHERE " + TEAM + " AND match_date < :before GROUP BY match_id ORDER BY d DESC LIMIT :limit)"
				+ " SELECT l.match_id, m.d AS match_date, BTRIM(l.player_name) AS player_name,"
				+ "  (BTRIM(CAST(l.lineup_type AS text)) = 'スタメン') AS starter,"
				+ "  (BTRIM(CAST(l.played_flg AS text)) = '1') AS played,"
				+ "  COALESCE(CASE WHEN CAST(l.goal_count AS text) ~ '^[0-9]+$' THEN CAST(CAST(l.goal_count AS text) AS integer) END, 0) AS goals"
				+ " FROM match_detail_lineup l JOIN m ON m.match_id = l.match_id"
				+ " WHERE normalize(BTRIM(l.team_name), NFKC) IN (:teams)"
				+ " ORDER BY m.d DESC, l.match_id, l.row_no";
		try {
			return bmJdbcTemplate.query(sql, new MapSqlParameterSource("teams", new ArrayList<>(teams))
					.addValue("before", before).addValue("limit", limit), (rs, n) -> {
						LineupRow r = new LineupRow();
						r.setMatchId(rs.getString("match_id"));
						java.sql.Date d = rs.getDate("match_date");
						r.setMatchDate(d == null ? null : d.toLocalDate());
						r.setPlayerName(rs.getString("player_name"));
						r.setStarter(rs.getBoolean("starter"));
						r.setPlayed(rs.getBoolean("played"));
						r.setGoals(rs.getInt("goals"));
						return r;
					});
		} catch (Exception e) {
			log.warn("[PreMatch] 最近のメンバーを取れませんでした e={}", e.toString());
			return List.of();
		}
	}

	/** before より前の、チームの新しい試合 limit 件の監督（新しい試合が先） */
	public List<CoachRow> findRecentCoaches(Collection<String> teams, LocalDate before, int limit) {
		if (teams.isEmpty()) {
			return List.of();
		}
		String sql = "SELECT match_id, match_date, BTRIM(coach_name) AS coach FROM match_detail_formation"
				+ " WHERE " + TEAM + " AND match_date < :before AND COALESCE(BTRIM(coach_name), '') <> ''"
				+ " ORDER BY match_date DESC LIMIT :limit";
		try {
			return bmJdbcTemplate.query(sql, new MapSqlParameterSource("teams", new ArrayList<>(teams))
					.addValue("before", before).addValue("limit", limit), (rs, n) -> {
						CoachRow r = new CoachRow();
						r.setMatchId(rs.getString("match_id"));
						java.sql.Date d = rs.getDate("match_date");
						r.setMatchDate(d == null ? null : d.toLocalDate());
						r.setCoach(rs.getString("coach"));
						return r;
					});
		} catch (Exception e) {
			log.warn("[PreMatch] 最近の監督を取れませんでした e={}", e.toString());
			return List.of();
		}
	}
}
