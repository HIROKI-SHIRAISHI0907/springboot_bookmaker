package dev.web.repository.master;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import lombok.AllArgsConstructor;
import lombok.Data;

/**
 * 試合予定マスタ（future_master）の試合予定日時を試合 ID（game_link の mid=）で引く（soccer_bm_master。2026-12-01 追加）。
 * <p>終了済の試合から作るデータ（StaticOverviewSource）で、試合の日付に使う。
 * static_data.record_time は、あとから終了済データ取得で取り直した行だと「取り直した日」になり、
 * 前のシーズンの試合が今シーズンに混ざるため。</p>
 * <p>game_team_category は「国: リーグ - ラウンド N」か、国の無い「リーグ - ラウンド N」。</p>
 * @author shiraishitoshio
 */
@Repository
public class FutureMatchTimeRepository {

	private static final ZoneId JST = ZoneId.of("Asia/Tokyo");

	/** 1 試合（mid・試合予定日時（日本時間）・ラウンド番号） */
	@Data
	@AllArgsConstructor
	public static class FutureMatchTime {
		private String mid;
		private LocalDateTime time;
		private Integer round;
	}

	private final NamedParameterJdbcTemplate masterJdbcTemplate;

	public FutureMatchTimeRepository(@Qualifier("webMasterJdbcTemplate") NamedParameterJdbcTemplate masterJdbcTemplate) {
		this.masterJdbcTemplate = masterJdbcTemplate;
	}

	/** 国・リーグの直近 days 日の試合（試合 ID が取れるものだけ。同じ試合は一番新しい行） */
	public List<FutureMatchTime> findByCountryLeague(String country, String league, int days) {
		String sql = """
				SELECT DISTINCT ON (mid) mid, future_time, round_no
				FROM (
				  SELECT SUBSTRING(f.game_link FROM '[?&]mid=([A-Za-z0-9]+)') AS mid,
				         f.future_time,
				         NULLIF(SUBSTRING(normalize(f.game_team_category, NFKC) FROM 'ラウンド\\s*([0-9]+)'), '')::INTEGER AS round_no,
				         CASE WHEN POSITION(':' IN f.game_team_category) > 0
				              THEN BTRIM(split_part(f.game_team_category, ':', 1)) ELSE '' END AS c,
				         CASE WHEN POSITION(':' IN f.game_team_category) > 0
				              THEN BTRIM(split_part(split_part(f.game_team_category, ':', 2), ' - ', 1))
				              ELSE BTRIM(split_part(f.game_team_category, ' - ', 1)) END AS l,
				         f.seq
				  FROM future_master f
				  WHERE f.future_time >= CURRENT_TIMESTAMP - make_interval(days => :days)
				) x
				WHERE mid IS NOT NULL
				  AND normalize(l, NFKC) = normalize(BTRIM(CAST(:league AS text)), NFKC)
				  AND (c = '' OR normalize(c, NFKC) = normalize(BTRIM(CAST(:country AS text)), NFKC))
				ORDER BY mid, seq DESC
				""";
		return masterJdbcTemplate.query(sql, new MapSqlParameterSource()
				.addValue("country", country == null ? "" : country)
				.addValue("league", league == null ? "" : league)
				.addValue("days", days), (rs, n) -> {
					Timestamp t = rs.getTimestamp("future_time");
					LocalDateTime lt = t == null ? null : t.toInstant().atZone(JST).toLocalDateTime();
					int r = rs.getInt("round_no");
					return new FutureMatchTime(rs.getString("mid"), lt, rs.wasNull() ? null : r);
				});
	}

	/**
	 * 今のシーズンの開始日時（シーズン情報の有効な行で、開始が今より前のうち一番新しいもの。日本時間。無ければ null）。
	 * 終了済の試合から作るデータ（StaticOverviewSource）の「どの試合から今シーズンか」に使う（2026-12-04 追加）
	 */
	public LocalDateTime findSeasonStart(String country, String league) {
		String sql = """
				SELECT MAX(start_season_date) AS s
				FROM country_league_season_master
				WHERE del_flg = '0' AND start_season_date IS NOT NULL AND start_season_date <= CURRENT_TIMESTAMP
				  AND normalize(BTRIM(country), NFKC) = normalize(BTRIM(CAST(:country AS text)), NFKC)
				  AND normalize(BTRIM(league), NFKC) = normalize(BTRIM(CAST(:league AS text)), NFKC)
				""";
		List<Timestamp> l = masterJdbcTemplate.query(sql, new MapSqlParameterSource()
				.addValue("country", country == null ? "" : country)
				.addValue("league", league == null ? "" : league), (rs, n) -> rs.getTimestamp("s"));
		Timestamp t = l.isEmpty() ? null : l.get(0);
		return t == null ? null : t.toInstant().atZone(JST).toLocalDateTime();
	}

	/** 候補（同じカードの試合予定。新しい順に limit 件。試合日時補正の画面で選ぶ） */
	@Data
	@AllArgsConstructor
	public static class Candidate {
		private String mid;
		private LocalDateTime time;
		private String category;
		private String home;
		private String away;
	}

	public List<Candidate> findCandidates(String home, String away, int limit) {
		String sql = """
				SELECT DISTINCT ON (f.future_time, f.home_team_name, f.away_team_name)
				       SUBSTRING(f.game_link FROM '[?&]mid=([A-Za-z0-9]+)') AS mid,
				       f.future_time, f.game_team_category, f.home_team_name, f.away_team_name
				FROM future_master f
				WHERE normalize(BTRIM(f.home_team_name), NFKC) = normalize(BTRIM(CAST(:home AS text)), NFKC)
				  AND normalize(BTRIM(f.away_team_name), NFKC) = normalize(BTRIM(CAST(:away AS text)), NFKC)
				ORDER BY f.future_time DESC, f.home_team_name, f.away_team_name, f.seq DESC
				LIMIT :limit
				""";
		return masterJdbcTemplate.query(sql, new MapSqlParameterSource()
				.addValue("home", home == null ? "" : home)
				.addValue("away", away == null ? "" : away)
				.addValue("limit", limit), (rs, n) -> {
					Timestamp t = rs.getTimestamp("future_time");
					return new Candidate(rs.getString("mid"), t == null ? null : t.toInstant().atZone(JST).toLocalDateTime(),
							rs.getString("game_team_category"), rs.getString("home_team_name"), rs.getString("away_team_name"));
				});
	}
}
