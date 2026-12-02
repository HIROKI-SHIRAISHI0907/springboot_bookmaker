package dev.web.api.bm_a042;

import lombok.Data;

/**
 * リーグ名の置き換えの確認・実行結果（2026-12-02 追加）
 * <p>確認（preview）では件数だけ、実行では更新した件数を返す。</p>
 */
@Data
public class LeagueRenameResponse {
	/** "200" / "400" / "500" */
	private String responseCode;
	private String message;
	/** 置き換え前の「国: リーグ」と置き換え後 */
	private String fromCategory;
	private String toCategory;
	/** 旧リーグ名の static_data（行数・試合数・期間・ラウンド） */
	private LeagueNameStatDTO from;
	/** 新リーグ名の static_data（置き換え前の今の状態。無ければ null） */
	private LeagueNameStatDTO to;
	/** 旧と新の両方に行がある試合の数（同じ試合が両方の名前で取れている） */
	private long overlapMatches;
	/** 旧リーグ名の試合予定（future_master） */
	private long futureRows;
	/** 実行: 更新した行数 */
	private int updatedStaticRows;
	private int updatedFutureRows;
}
