package dev.web.api.bm_a043;

import java.util.List;

import lombok.Data;

/**
 * 順位の圏の設定の保存（変更したリーグだけ。4 つとも空ならそのリーグの設定を消す。2026-12-04 追加）
 * @author shiraishitoshio
 */
@Data
public class LeagueZoneSaveRequest {

	private List<Item> items;

	@Data
	public static class Item {
		private String country;
		private String league;
		private Integer topCount;
		private Integer topPoCount;
		private Integer bottomPoCount;
		private Integer bottomCount;
	}
}
