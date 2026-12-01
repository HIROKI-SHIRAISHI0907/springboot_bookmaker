package dev.web.api.bm_a041;

import lombok.Data;

/** 試合日時補正の 1 試合（手動取得の行しか無い試合。2026-12-01 追加） */
@Data
public class MatchDateOverrideDTO {
	/** 試合キー（match_id、無ければ「ホーム|アウェー|ラウンド」） */
	private String matchKey;
	private String matchId;
	private Integer roundNo;
	private String dataCategory;
	private String home;
	private String away;
	/** 手動取得の行の record_time（取り直した日。日本時間 "yyyy-MM-dd HH:mm:ss"） */
	private String firstRecordTime;
	private String lastRecordTime;
	private int rowCount;
	/** 終了済の行があるか */
	private boolean fin;
	/** 試合予定マスタの試合予定日時（試合 ID で紐づいたとき） */
	private String futureTime;
	/** 手動で入れた試合日時 */
	private String overrideTime;
	private String note;
	/** OVERRIDE（手動設定）/ FUTURE（試合予定マスタで決まる）/ UNRESOLVED（決められない＝集計に入らない） */
	private String status;
}
