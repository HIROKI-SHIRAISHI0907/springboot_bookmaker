package dev.web.api.bm_a025;

import lombok.Data;

/**
 * RealTimeDataSubDTOリクエスト
 * @author shiraishitoshio
 *
 */
@Data
public class RealTimeDataSubDTO {

	/** ID */
	private String id;

	/** 国カテゴリ */
	private String dataCategory;

	/** ホーム */
	private String homeTeamName;

	/** アウェー */
	private String awayTeamName;

	/**
	 * 今の dataCategory（2026-12-06 追加）。
	 * 指定したときは、同じ対戦でこのカテゴリの行だけを書き換える（空文字はカテゴリなしの行）。
	 * null のときは今までどおり同じ対戦の行をすべて書き換える。
	 * 同じホーム・アウェーでリーグ戦（ラウンドあり）とプレーオフ（ラウンドなし）がある場合に、別の試合まで書き換えないため。
	 */
	private String currentDataCategory;

}
