package dev.web.api.upcomingDetail.extraStats;

import java.util.ArrayList;
import java.util.List;

import dev.web.api.upcomingDetail.upcomingDetailDTO.TeamBadgeDTO;
import lombok.Data;

/**
 * 試合予定の詳細の追加の統計（GET /v1/api/upcoming-detail/extra-stats。2026-12-13 追加）
 *
 * <p>順位（〜Rank）は、同じリーグ・シーズンのチームの中での順位（1 試合平均で比べる。同じ値は同じ順位）。
 * 比べられない（試合が無いなど）ときは null。rankOf はその項目で比べたチーム数。</p>
 */
public final class UpcomingExtraStatsDtos {

	private UpcomingExtraStatsDtos() {
	}

	/** 応答 */
	@Data
	public static class ExtraStatsResponse {
		private TeamExtraStats home;
		private TeamExtraStats away;
		/** 今回の試合の移動距離（アウェーチームの本拠地 → ホームチームの本拠地。km。分からなければ null） */
		private Integer travelKm;
		/** 今回の移動距離の区分（RecordRow.band。分からなければ null） */
		private String travelBand;
	}

	/** チーム 1 つ分 */
	@Data
	public static class TeamExtraStats {
		private String team;
		/** 集計したシーズン・国・リーグ（team_match_final_stats） */
		private String season;
		private String country;
		private String league;
		/** 試合のリーグと別のリーグで集計した */
		private boolean otherLeague;
		/** 元データ（STATS = 統計 CSV から作った統計 / FINISHED = 終了済の試合から作った） */
		private String source;
		/** リーグのチーム数（順位の母数） */
		private int leagueTeams;
		/** 試合数（team_match_final_stats） */
		private int games;
		/** 勝ち点（1 試合平均）とリーグ順位 */
		private Double ppg;
		private Integer ppgRank;

		/** 時間帯別（team_time_segment_stats。11 区分） */
		private int segmentGames;
		private List<SegmentStats> segments = new ArrayList<>();
		/** 前半・後半の得点・失点の合計と、1 試合平均のリーグ順位 */
		private int firstHalfFor;
		private int firstHalfAgainst;
		private int secondHalfFor;
		private int secondHalfAgainst;
		private Integer firstHalfForRank;
		private Integer firstHalfAgainstRank;
		private Integer secondHalfForRank;
		private Integer secondHalfAgainstRank;

		/** イエローカード（試合の最終。自チーム・相手）と、1 試合平均のリーグ順位（多い順） */
		private int yellow;
		private int oppYellow;
		private Integer yellowRank;
		private Integer oppYellowRank;

		/** 退場者（レッドカード）が出た試合 */
		private RedCardStats ownRed;
		private RedCardStats oppRed;

		/** アウェー時の移動距離別の成績 */
		private List<RecordRow> distance = new ArrayList<>();
		/** 本拠地の位置が登録されていない（距離が出せない） */
		private boolean noLocation;

		/** 天気別の成績 */
		private List<RecordRow> weather = new ArrayList<>();

		/** スタッツ（1 試合平均。支配率・期待値・シュートなど） */
		private List<StatLine> statLines = new ArrayList<>();

		/** 試合の流れ（先制した・された・前半リード・前半ビハインドの試合の成績） */
		private List<RecordRow> flow = new ArrayList<>();
		/** 流れが分かった試合（時間帯別のデータがある試合） */
		private int flowGames;
		/** 逆転勝ち（一度リードされて勝った）・リードを守れなかった（一度リードして勝てなかった） */
		private int comebackWins;
		private int leadsLost;
		private Integer comebackWinsRank;
		private Integer leadsLostRank;

		/** この統計から作ったアイコン（上り調子・終盤に強い など） */
		private List<TeamBadgeDTO> badges = new ArrayList<>();
	}

	/** スタッツ 1 行（自チーム / 相手の 1 試合平均と、リーグ順位） */
	@Data
	public static class StatLine {
		private String key;
		private String label;
		/** 単位（%・本 など。画面の表示用） */
		private String unit;
		/** 値が分かった試合 */
		private int games;
		private Double forValue;
		private Double againstValue;
		/** 自チーム: 多い順 / 相手: 少ない順 */
		private Integer forRank;
		private Integer againstRank;
	}

	/** 時間帯 1 つ分 */
	@Data
	public static class SegmentStats {
		private int order;
		private String segment;
		private int goalsFor;
		private int goalsAgainst;
		private int yellow;
		/** 1 試合平均の順位（得点: 多い順 / 失点: 少ない順 / イエロー: 多い順） */
		private Integer goalsForRank;
		private Integer goalsAgainstRank;
		private Integer yellowRank;
	}

	/** 退場者が出た試合の成績 */
	@Data
	public static class RedCardStats {
		private int games;
		private int win;
		private int draw;
		private int lose;
		private int goalsFor;
		private int goalsAgainst;
		/** 退場が出た時間帯が分かった試合（時間帯別のデータがある試合） */
		private int timedGames;
		/** 退場が出た時間帯より後の得点・失点 */
		private int afterFor;
		private int afterAgainst;
		/** 勝ち点（1 試合平均）のリーグ順位（同じ状況の試合があるチームの中） */
		private Integer rank;
		private int rankOf;
	}

	/** 区分ごとの成績（距離・天気） */
	@Data
	public static class RecordRow {
		/** 区分のキー（距離: NEAR / MID / FAR / VERY_FAR、天気: 天気の文字） */
		private String band;
		private String label;
		private int games;
		private int win;
		private int draw;
		private int lose;
		private int goalsFor;
		private int goalsAgainst;
		/** 勝ち点（1 試合平均）のリーグ順位（同じ区分の試合があるチームの中） */
		private Integer rank;
		private int rankOf;
	}
}
