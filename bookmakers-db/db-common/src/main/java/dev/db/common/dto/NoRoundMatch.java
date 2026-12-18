package dev.db.common.dto;

// 2026-12-18 bookmakers-db（db-common）に移動。以前は複数のプロジェクトに同じものがあった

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
