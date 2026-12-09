package dev.web.api.bm_a099;

import lombok.Data;

/**
 * 未反映データ 1件（または集計 1行）の「次の対応」（2026-12-09 追加）
 *
 * <p>何を直せば 4:00 の統計処理（B011 → B006 → B018）で反映されるかを画面のアイコンで出すための情報。</p>
 */
@Data
public class AnalyzeErrorAction {

	/** 対応済み（直っているので 4:00 の実行で反映される見込み） */
	public static final String READY = "READY";

	/** 要対応（直すものがある） */
	public static final String TODO = "TODO";

	/** 画面からは判定できない（内容を見て判断） */
	public static final String CHECK = "CHECK";

	/** 開発で調査（ログ・スタックトレースの確認） */
	public static final String DEV = "DEV";

	/** 対応の種類（SEASON / CATEGORY / CONDITION / DATA / DEV） */
	private String code;

	/** 対応の内容（例: シーズンデータを登録） */
	private String label;

	/** 状態（READY / TODO / CHECK / DEV） */
	private String state;

	/** 判定の理由（例: シーズンデータ 2026 が登録済み） */
	private String note;

	/** 対応する管理画面（例: /admin/season。無ければ null） */
	private String path;

	/** 対応する管理画面の名前 */
	private String pathLabel;

	static AnalyzeErrorAction of(String code, String label, String state, String note, String path, String pathLabel) {
		AnalyzeErrorAction a = new AnalyzeErrorAction();
		a.code = code;
		a.label = label;
		a.state = state;
		a.note = note;
		a.path = path;
		a.pathLabel = pathLabel;
		return a;
	}
}
