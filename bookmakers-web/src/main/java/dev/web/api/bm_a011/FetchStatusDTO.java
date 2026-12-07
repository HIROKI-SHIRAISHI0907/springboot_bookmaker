package dev.web.api.bm_a011;

import lombok.Data;

/**
 * 取得依頼の状況（終了済データ・統計詳細データそれぞれ。2026-12-03 追加）
 * <p>画面の「取得状況」。依頼していない試合（2026-12-03 より前に取ったものを含む）は null。</p>
 * @author shiraishitoshio
 */
@Data
public class FetchStatusDTO {

	/** QUEUED（依頼中）/ RUNNING（取得中）/ DONE（取得済）/ NG（取れず） */
	private String status;

	/** 依頼した日時（日本時間 yyyy-MM-dd HH:mm） */
	private String requestTime;

	/** JSON が読まれた（取得が始まった）のを確かめた日時 */
	private String pickupTime;

	/** 取得済・取れずになった日時 */
	private String doneTime;

	/** 入れた JSON の S3 キー（既に処理待ちの JSON にあって新しく入れなかったものは null） */
	private String jsonKey;

	/** 依頼したもの（A012 = 画面から、B012 = 毎日 0:10 の B012 が自動で。2026-12-08 追加） */
	private String requestedBy;
}
