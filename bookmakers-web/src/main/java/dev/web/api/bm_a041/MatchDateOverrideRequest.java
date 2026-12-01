package dev.web.api.bm_a041;

import lombok.Data;

/** 試合日時補正の登録（2026-12-01 追加） */
@Data
public class MatchDateOverrideRequest {
	private String matchKey;
	private String matchId;
	private String country;
	private String league;
	private Integer roundNo;
	private String home;
	private String away;
	/** 試合日時（日本時間 "yyyy-MM-dd HH:mm"） */
	private String matchTime;
	private String note;
}
