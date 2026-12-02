package dev.web.repository.bm;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 試合開始時刻の推定（static_data。2026-12-02 追加）
 * <p>試合予定が無い試合の CSV（試合予定データ）に入れる「試合予定時間」の目安。
 * リアルタイムで取った行（手動取得 add_manual_flg = '1' を除く）の最初の記録時刻を、15 分単位に切り下げたもの
 * （リアルタイムのスクレイピングは試合が始まってから数分以内に最初の行を書くため）。
 * 手動取得の行しか無い試合は記録時刻が取得した日なので出さない。</p>
 * @author shiraishitoshio
 */
@Repository
public class KickoffEstimateRepository {

	private final NamedParameterJdbcTemplate bmJdbcTemplate;

	public KickoffEstimateRepository(@Qualifier("bmJdbcTemplate") NamedParameterJdbcTemplate bmJdbcTemplate) {
		this.bmJdbcTemplate = bmJdbcTemplate;
	}

	/**
	 * @param matchIds 試合ID（mid）
	 * @return mid → 推定の開始時刻（日本時間 "yyyy-MM-dd HH:mm"）。推定できない mid は入らない
	 */
	public Map<String, String> findEstimatedKickoffs(List<String> matchIds) {
		Map<String, String> out = new HashMap<>();
		if (matchIds == null || matchIds.isEmpty()) {
			return out;
		}
		String sql = "SELECT BTRIM(match_id) AS mid,"
				+ " to_char(date_trunc('hour', MIN(record_time))"
				+ "   + floor(date_part('minute', MIN(record_time)) / 15) * INTERVAL '15 minutes', 'YYYY-MM-DD HH24:MI') AS kickoff"
				+ " FROM static_data"
				+ " WHERE BTRIM(match_id) IN (:mids)"
				+ "   AND BTRIM(COALESCE(CAST(add_manual_flg AS text), '')) <> '1'"
				+ " GROUP BY 1";
		bmJdbcTemplate.query(sql, new MapSqlParameterSource("mids", matchIds), rs -> {
			out.put(rs.getString("mid"), rs.getString("kickoff"));
		});
		return out;
	}
}
