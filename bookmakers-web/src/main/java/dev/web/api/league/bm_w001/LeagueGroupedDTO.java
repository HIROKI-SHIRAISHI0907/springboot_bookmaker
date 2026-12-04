package dev.web.api.league.bm_w001;

import java.util.ArrayList;
import java.util.List;

import lombok.Data;

/**
 * ヘッダーの「リーグ」メニュー: 国ごとのリーグ一覧（2026-12-04 追加。誰でも見られる）
 * @author shiraishitoshio
 */
@Data
public class LeagueGroupedDTO {

	/** 国 */
	private String country;

	/** その国のリーグ（あいうえお順） */
	private List<League> leagues = new ArrayList<>();

	/** リーグ 1 つ */
	@Data
	public static class League {

		/** リーグ名 */
		private String name;

		/** チーム数（有効なチーム） */
		private Integer teamCount;

		/** 開く画面（ランキング: /rankings?country=&amp;league=） */
		private String path;

		/** 開く画面（path と同じ） */
		private String routingPath;

		/** リンクを押せるか（いつも true） */
		private Boolean linkEnabled;

		/** シーズン終了か（いつも false。終わったリーグも出す） */
		private Boolean seasonEnded;
	}
}
