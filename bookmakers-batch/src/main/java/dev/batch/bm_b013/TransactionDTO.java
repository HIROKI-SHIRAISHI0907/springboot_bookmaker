package dev.batch.bm_b013;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import lombok.Data;

/**
 * 経由DTO
 * @author shiraishitoshio
 *
 */
@Data
public class TransactionDTO {

	/** countryLeagueMap */
	private Map<String, String> countryLeagueMap;

	/** フォーマッター */
	private DateTimeFormatter formatter;

	/** now */
	private LocalDateTime now;

	/** now */
	private List<String> countryLeague;

	/**
	 * 残す期間の境目（2026-12-03 追加）: "国-リーグ" → 日本時間 "yyyy-MM-dd HH:mm:ss"。
	 * 終わったシーズンの開始日から (残すシーズン数 - 1) 年前。これより前の試合だけ消す（直近の数シーズンは残す）。
	 * 開始日が分からないリーグは入らない（入っていなければ試合データは消さない）。
	 */
	private Map<String, String> retentionCutoff;

	/** 残すシーズン数（統計用 CSV の削除で使う。2026-12-03 追加） */
	private int keepSeasons;

}
