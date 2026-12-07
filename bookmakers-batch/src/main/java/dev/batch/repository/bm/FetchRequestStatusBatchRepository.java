package dev.batch.repository.bm;

import java.util.List;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 取得依頼の状況（fetch_request_status。soccer_bm）をバッチから「依頼中」にする（2026-12-08 追加）。
 * <p>B012 が自動で作る取得の JSON（fin/b008_fin_getting_data_N.json・b016_game_detail_path_N.json）に入れた試合も、
 * 試合予定・リアルタイムデータ突合確認参照画面の「取得状況」に出すため。画面の「終了済データ取得」「統計詳細データ取得」
 * （web の FetchRequestStatusRepository#upsertQueued）と同じ形で入れる。取得中・取得済・取れずへの更新は画面を開いたときに web が行う。</p>
 * <ul>
 *   <li>fetch_kind: FINISHED（終了済データ）/ DETAIL（統計詳細データ）</li>
 *   <li>update_id: B012（自動）。画面からの依頼は A012</li>
 * </ul>
 * @author shiraishitoshio
 */
@Mapper
public interface FetchRequestStatusBatchRepository {

	/** 種類: 終了済データ */
	String KIND_FINISHED = "FINISHED";
	/** 種類: 統計詳細データ */
	String KIND_DETAIL = "DETAIL";

	/**
	 * 取得の JSON に入れた試合を「依頼中」にする（同じ試合・種類があれば依頼し直しとして上書きする）。
	 * matchIds に同じ試合が 2 回あると ON CONFLICT でエラーになるので、呼び出し側で重複を除くこと。
	 *
	 * @return 登録・更新した行数
	 */
	@Insert("""
			<script>
			INSERT INTO fetch_request_status
			  (match_id, fetch_kind, status, json_key, request_time, pickup_time, done_time,
			   register_id, register_time, update_id, update_time)
			VALUES
			<foreach collection="matchIds" item="mid" separator=",">
			  (#{mid}, #{kind}, 'QUEUED', #{jsonKey}, CURRENT_TIMESTAMP, NULL, NULL,
			   #{user}, CURRENT_TIMESTAMP, #{user}, CURRENT_TIMESTAMP)
			</foreach>
			ON CONFLICT (match_id, fetch_kind) DO UPDATE SET
			  status = 'QUEUED', json_key = EXCLUDED.json_key, request_time = CURRENT_TIMESTAMP,
			  pickup_time = NULL, done_time = NULL, update_id = EXCLUDED.update_id, update_time = CURRENT_TIMESTAMP
			</script>
			""")
	int upsertQueued(@Param("kind") String kind, @Param("matchIds") List<String> matchIds,
			@Param("jsonKey") String jsonKey, @Param("user") String user);
}
