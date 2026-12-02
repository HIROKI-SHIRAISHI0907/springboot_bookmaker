package dev.batch.bm_b097;

import lombok.Data;

/**
 * ラウンドが付いていない試合（static_data の match_id と data_category。2026-12-02 追加）
 * @author shiraishitoshio
 */
@Data
public class NoRoundMatch {
	/** 試合ID（mid） */
	private String matchId;
	/** 今の data_category（「国: リーグ」。ラウンドなし） */
	private String dataCategory;
	/** 行数 */
	private int cnt;
}
