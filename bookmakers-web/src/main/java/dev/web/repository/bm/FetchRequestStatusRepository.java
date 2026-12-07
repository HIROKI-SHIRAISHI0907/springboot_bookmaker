package dev.web.repository.bm;

import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 取得依頼の状況（fetch_request_status。soccer_bm。2026-12-03 追加）
 * <p>試合予定・リアルタイムデータ突合確認参照画面の「終了済データ取得」「統計詳細データ取得」で、
 * 試合が取得の JSON（fin/b008_fin_getting_data_N.json / b016_game_detail_path_N.json）に入ったか、取り終わったかを試合・種類ごとに持つ。</p>
 * <ul>
 *   <li>fetch_kind: FINISHED（終了済データ）/ DETAIL（統計詳細データ）</li>
 *   <li>status: QUEUED（依頼中: JSON が S3 に残っている）/ RUNNING（取得中: JSON が読まれた）/ DONE（取得済）/ NG（取れず: 読まれてから時間が経ってもデータが無い）</li>
 *   <li>update_id: 依頼したもの。A012 = 画面から、B012 = 毎日 0:10 の B012 が自動で（2026-12-08 追加）。状況の更新では変えない</li>
 * </ul>
 * @author shiraishitoshio
 */
@Repository
public class FetchRequestStatusRepository {

	/** 種類: 終了済データ */
	public static final String KIND_FINISHED = "FINISHED";
	/** 種類: 統計詳細データ */
	public static final String KIND_DETAIL = "DETAIL";

	/** 状況 */
	public static final String QUEUED = "QUEUED";
	public static final String RUNNING = "RUNNING";
	public static final String DONE = "DONE";
	public static final String NG = "NG";

	private static final String USER = "A012";

	private final NamedParameterJdbcTemplate bmJdbcTemplate;

	public FetchRequestStatusRepository(@Qualifier("bmJdbcTemplate") NamedParameterJdbcTemplate bmJdbcTemplate) {
		this.bmJdbcTemplate = bmJdbcTemplate;
	}

	/** 1 行（日時は日本時間の文字列。経過秒は DB の今からの差） */
	public static class StatusRow {
		public long id;
		public String matchId;
		public String fetchKind;
		public String status;
		public String jsonKey;
		public String requestTime;
		public String pickupTime;
		public String doneTime;
		/** request_time からの経過秒 */
		public long requestAgeSec;
		/** pickup_time からの経過秒（pickup_time が無ければ -1） */
		public long pickupAgeSec;
		/** 依頼したもの（update_id。A012 = 画面、B012 = 自動。2026-12-08 追加） */
		public String requestedBy;
	}

	/**
	 * 取得の JSON に入れた試合を「依頼中」にする（同じ試合・種類があれば依頼し直しとして上書きする）。
	 *
	 * @param kind     種類
	 * @param matchIds 試合ID（mid）
	 * @param jsonKey  入れた JSON の S3 キー
	 */
	public void upsertQueued(String kind, List<String> matchIds, String jsonKey) {
		if (matchIds == null || matchIds.isEmpty()) {
			return;
		}
		String sql = "INSERT INTO fetch_request_status"
				+ " (match_id, fetch_kind, status, json_key, request_time, pickup_time, done_time,"
				+ "  register_id, register_time, update_id, update_time)"
				+ " VALUES (:mid, :kind, 'QUEUED', :key, CURRENT_TIMESTAMP, NULL, NULL,"
				+ "  :user, CURRENT_TIMESTAMP, :user, CURRENT_TIMESTAMP)"
				+ " ON CONFLICT (match_id, fetch_kind) DO UPDATE SET"
				+ "  status = 'QUEUED', json_key = EXCLUDED.json_key, request_time = CURRENT_TIMESTAMP,"
				+ "  pickup_time = NULL, done_time = NULL, update_id = :user, update_time = CURRENT_TIMESTAMP";
		bmJdbcTemplate.batchUpdate(sql, params(kind, matchIds, jsonKey));
	}

	/**
	 * 既に処理待ちの JSON にあったため、新しい JSON に入れなかった試合。状況が無いときだけ「依頼中」（JSON 不明）で入れる。
	 */
	public void insertQueuedIfAbsent(String kind, List<String> matchIds) {
		if (matchIds == null || matchIds.isEmpty()) {
			return;
		}
		String sql = "INSERT INTO fetch_request_status"
				+ " (match_id, fetch_kind, status, json_key, request_time, pickup_time, done_time,"
				+ "  register_id, register_time, update_id, update_time)"
				+ " VALUES (:mid, :kind, 'QUEUED', :key, CURRENT_TIMESTAMP, NULL, NULL,"
				+ "  :user, CURRENT_TIMESTAMP, :user, CURRENT_TIMESTAMP)"
				+ " ON CONFLICT (match_id, fetch_kind) DO NOTHING";
		bmJdbcTemplate.batchUpdate(sql, params(kind, matchIds, null));
	}

	private static MapSqlParameterSource[] params(String kind, List<String> matchIds, String jsonKey) {
		List<MapSqlParameterSource> list = new ArrayList<>();
		for (String mid : matchIds) {
			if (mid == null || mid.isBlank()) {
				continue;
			}
			list.add(new MapSqlParameterSource()
					.addValue("mid", mid.trim())
					.addValue("kind", kind)
					.addValue("key", jsonKey)
					.addValue("user", USER));
		}
		return list.toArray(new MapSqlParameterSource[0]);
	}

	/**
	 * @param matchIds 試合ID（mid）
	 * @return その試合の状況（種類ごと）
	 */
	public List<StatusRow> findByMatchIds(List<String> matchIds) {
		List<StatusRow> out = new ArrayList<>();
		if (matchIds == null || matchIds.isEmpty()) {
			return out;
		}
		String sql = "SELECT id, match_id, fetch_kind, status, json_key,"
				+ " to_char(request_time::timestamptz AT TIME ZONE 'Asia/Tokyo', 'YYYY-MM-DD HH24:MI') AS request_jst,"
				+ " to_char(pickup_time::timestamptz AT TIME ZONE 'Asia/Tokyo', 'YYYY-MM-DD HH24:MI') AS pickup_jst,"
				+ " to_char(done_time::timestamptz AT TIME ZONE 'Asia/Tokyo', 'YYYY-MM-DD HH24:MI') AS done_jst,"
				+ " CAST(EXTRACT(EPOCH FROM (CURRENT_TIMESTAMP::timestamp - request_time)) AS bigint) AS request_age,"
				+ " COALESCE(CAST(EXTRACT(EPOCH FROM (CURRENT_TIMESTAMP::timestamp - pickup_time)) AS bigint), -1) AS pickup_age,"
				+ " update_id"
				+ " FROM fetch_request_status"
				+ " WHERE match_id IN (:mids)";
		bmJdbcTemplate.query(sql, new MapSqlParameterSource("mids", matchIds), rs -> {
			StatusRow r = new StatusRow();
			r.id = rs.getLong("id");
			r.matchId = rs.getString("match_id");
			r.fetchKind = rs.getString("fetch_kind");
			r.status = rs.getString("status");
			r.jsonKey = rs.getString("json_key");
			r.requestTime = rs.getString("request_jst");
			r.pickupTime = rs.getString("pickup_jst");
			r.doneTime = rs.getString("done_jst");
			r.requestAgeSec = rs.getLong("request_age");
			r.pickupAgeSec = rs.getLong("pickup_age");
			r.requestedBy = rs.getString("update_id");
			out.add(r);
		});
		return out;
	}

	/** JSON が読まれた（S3 から消えた）→ 取得中（update_id は依頼したもののまま。2026-12-08 変更） */
	public void markRunning(long id) {
		bmJdbcTemplate.update("UPDATE fetch_request_status SET status = 'RUNNING', pickup_time = CURRENT_TIMESTAMP,"
				+ " update_time = CURRENT_TIMESTAMP WHERE id = :id AND status = 'QUEUED'",
				new MapSqlParameterSource("id", id).addValue("user", USER));
	}

	/** データがそろった → 取得済 */
	public void markDone(long id) {
		bmJdbcTemplate.update("UPDATE fetch_request_status SET status = 'DONE', done_time = CURRENT_TIMESTAMP,"
				+ " pickup_time = COALESCE(pickup_time, CURRENT_TIMESTAMP),"
				+ " update_time = CURRENT_TIMESTAMP WHERE id = :id AND status <> 'DONE'",
				new MapSqlParameterSource("id", id).addValue("user", USER));
	}

	/** 読まれてから時間が経ってもデータが無い → 取れず */
	public void markNg(long id) {
		bmJdbcTemplate.update("UPDATE fetch_request_status SET status = 'NG', done_time = CURRENT_TIMESTAMP,"
				+ " update_time = CURRENT_TIMESTAMP WHERE id = :id AND status IN ('QUEUED', 'RUNNING')",
				new MapSqlParameterSource("id", id).addValue("user", USER));
	}
}
