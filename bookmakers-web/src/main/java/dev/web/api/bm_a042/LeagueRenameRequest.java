package dev.web.api.bm_a042;

import lombok.Data;

/**
 * リーグ名の置き換え（data_category のリーグ名部分だけを置き換える。2026-12-02 追加）
 * <p>例: 国「ブラジル」・旧「セリエ A ベターノ」・新「セリエ A」
 * → 「ブラジル: セリエ A ベターノ - ラウンド 7」を「ブラジル: セリエ A - ラウンド 7」にする（ラウンドはそのまま）</p>
 */
@Data
public class LeagueRenameRequest {
	/** 国（例: ブラジル） */
	private String country;
	/** 旧リーグ名（例: セリエ A ベターノ） */
	private String fromLeague;
	/** 新リーグ名（例: セリエ A） */
	private String toLeague;
}
