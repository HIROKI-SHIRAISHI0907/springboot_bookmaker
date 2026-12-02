package dev.web.api.bm_a031;

import java.util.ArrayList;
import java.util.List;

import lombok.Data;

/**
 * 試合予定データ: 試合予定が無い試合を入れたフォーマットのダウンロード（2026-12-02 追加）
 * （POST /v1/api/admin/csv/upload/future/format の本文。試合予定・リアルタイムデータ突合確認参照から呼ぶ）
 *
 * @author shiraishitoshio
 */
@Data
public class FutureFormatRequest {

	/** 試合予定が無い試合（画面の並び順のまま CSV にする） */
	private List<Row> rows = new ArrayList<>();

	/** 1 試合 */
	@Data
	public static class Row {
		/** 試合ID（mid） */
		private String matchId;
		/** 今の static_data のデータカテゴリ（ラウンドが無ければ CSV で足す） */
		private String dataCategory;
		private String homeTeamName;
		private String awayTeamName;
		/** 試合 URL（無ければ mid から作る） */
		private String gameLink;
	}
}
