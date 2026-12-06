package dev.web.api.upcomingDetail.preMatch;

import java.util.ArrayList;
import java.util.List;

import dev.web.api.upcomingDetail.upcomingDetailDTO.TeamBadgeDTO;
import lombok.Data;

/**
 * GET /v1/api/upcoming-detail/lineup の応答（試合直前のスタメン・控え・欠場者。2026-12-04 追加）
 * @author shiraishitoshio
 */
@Data
public class PreMatchLineupResponse {

	/** 取得済みか（false なら下は空） */
	private boolean found;

	/** 試合ID */
	private String mid;

	/** CONFIRMED（確定スタメン）/ PREDICTED（予想スタメン）/ NONE（まだ無い） */
	private String status;

	/** 取得日時（日本時間 ISO） */
	private String fetchedAt;

	private TeamLineup home = new TeamLineup();

	private TeamLineup away = new TeamLineup();

	/** キックオフ後に取ったか（試合中の出場選手。2026-12-06 追加） */
	private boolean live;

	/** ページの試合の状態（"第二ハーフ" "終了" など。試合中のみ） */
	private String matchStatus;

	/** 試合が終わっているか（終わったら取り直さない） */
	private boolean finished;

	/** 交代の履歴（分の順。試合中のみ） */
	private List<Substitution> substitutions = new ArrayList<>();

	/** 補足（主力の判定に使った試合数など） */
	private List<String> notes = new ArrayList<>();

	/** チームごと */
	@Data
	public static class TeamLineup {
		private String team;
		private String formation;
		private String coach;
		private List<Player> starters = new ArrayList<>();
		private List<Player> bench = new ArrayList<>();
		private List<Missing> missing = new ArrayList<>();
		/** メンバーから出すアイコン（怪我人続出・主力欠場・出場停止選手あり・エース復帰・新監督初陣・監督交代） */
		private List<TeamBadgeDTO> badges = new ArrayList<>();
		/** 主力の判定に使った最近の試合数（B016 で取れた試合） */
		private int historyMatches;
	}

	/** 選手 */
	@Data
	public static class Player {
		private String number;
		private String name;
		private String nationality;
		private boolean gk;
		private boolean captain;
		/** ピッチの行・列（フォーメーション図用。分からなければ null） */
		private Integer row;
		private Integer col;
		/** 最近の試合のスタメン回数 / 試合数・得点（B016 から） */
		private int recentStarts;
		private int recentGoals;
		/** 前の試合に出ていなかった、チームの最近の得点王（エース復帰） */
		private boolean aceReturn;

		/* ---- 試合中（2026-12-06 追加。試合前のデータでは played = スタメン、onPitch = スタメン） ---- */
		/** 出場した（スタメン・途中出場） */
		private boolean played;
		/** 今ピッチにいる（途中交代・退場していない） */
		private boolean onPitch;
		/** 途中出場の分（"63'"）・代わった選手 */
		private String subInMinute;
		private String subInFor;
		/** 途中交代の分・入った選手 */
		private String subOutMinute;
		private String subOutBy;
		/** 得点・オウンゴール・警告・退場 */
		private int goals;
		private int ownGoals;
		private int yellow;
		private int red;
	}

	/** 交代 1 回 */
	@Data
	public static class Substitution {
		/** HOME / AWAY */
		private String side;
		private String minute;
		/** 入った選手・下がった選手 */
		private String playerIn;
		private String playerOut;
	}

	/** 欠場者 */
	@Data
	public static class Missing {
		private String name;
		private String nationality;
		private String reason;
		/** INJURY（負傷）/ SUSPENSION（出場停止）/ DOUBTFUL（出場が微妙）/ OTHER */
		private String type;
		/** 最近よくスタメンで出ていた（主力） */
		private boolean keyPlayer;
		private int recentStarts;
		private int recentGoals;
	}
}
