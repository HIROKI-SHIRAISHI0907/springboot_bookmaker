package dev.web.api.bm_a017;

import lombok.Data;

@Data
public class TodayCreatedCsvItemResource {

	/** csv_id */
	private String csvId;

	/** 作成元（01 自動作成 / 02 手動作成〈終了済データだけ・CSV なし〉 / 03 欠け値 / 04 中断再開。2026-12-09 追加） */
	private String sourceType;

	/** データカテゴリ */
	private String dataCategory;

	/** シーズン */
	private String season;

	/** ホーム */
	private String homeTeamName;

	/** アウェー */
	private String awayTeamName;

	/** 統計反映済みフラグ */
	private String checkFinFlg;

	/** 登録日時 */
	private String registerTime;

}
