package dev.web.api.bm_a043;

import java.util.List;

import lombok.Data;

/**
 * 順位の圏の設定の保存（変更したリーグだけ。全部空ならそのリーグの設定を消す。2026-12-04 追加）
 * @author shiraishitoshio
 */
@Data
public class LeagueZoneSaveRequest {

	private List<Item> items;

	@Data
	public static class Item {
		private String country;
		private String league;
		/** 圏ごとの順位の範囲（何位〜何位。両方空ならその圏なし。2026-12-06 変更: チーム数 → 範囲） */
		private Integer topFrom;
		private Integer topTo;
		private Integer topPoFrom;
		private Integer topPoTo;
		private Integer bottomPoFrom;
		private Integer bottomPoTo;
		private Integer bottomFrom;
		private Integer bottomTo;
	}
}
