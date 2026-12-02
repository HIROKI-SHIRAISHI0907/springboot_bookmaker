package dev.web.api.bm_a042;

import lombok.Data;

/** static_data の「国: リーグ」ごとの件数・期間・ラウンドの範囲（2026-12-02 追加） */
@Data
public class LeagueNameStatDTO {
	private String country;
	private String league;
	/** 行数 */
	private long rows;
	/** 試合数（match_id の数） */
	private long matches;
	/** 最初・最後の記録日（日本時間 yyyy-MM-dd） */
	private String firstDay;
	private String lastDay;
	/** ラウンドの範囲（ラウンドが無ければ null） */
	private Integer minRound;
	private Integer maxRound;
}
