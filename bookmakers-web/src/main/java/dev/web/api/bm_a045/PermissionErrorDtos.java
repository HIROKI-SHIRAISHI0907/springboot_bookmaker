package dev.web.api.bm_a045;

import java.util.ArrayList;
import java.util.List;

import lombok.Data;

/**
 * 権限エラー確認（BM_A045。2026-12-13 追加）の画面用 DTO
 */
public final class PermissionErrorDtos {

	private PermissionErrorDtos() {
	}

	/** 同じ ロググループ × ロール × 操作 × リソース の権限エラーをまとめた 1 行 */
	@Data
	public static class PermissionErrorItem {
		/** ロググループ（例: /aws/lambda/ecs-precheck-runner-fin） */
		private String logGroup;
		/** 種類（Lambda / ECS） */
		private String kind;
		/** ロール名（assumed-role の場合。読めなければ空） */
		private String role;
		/** 実行していたもの（ARN の最後。Lambda の関数名・ECS のタスク ID など） */
		private String principal;
		/** 権限が無かった操作（例: s3:PutObject。読めなければ API 名や「不明」） */
		private String action;
		/** 対象のリソース（例: arn:aws:s3:::bucket/key。読めなければ空） */
		private String resource;
		/** 理由（例: no identity-based policy allows the s3:PutObject action） */
		private String reason;
		/** 件数 */
		private int count;
		/** 最初・最後に出た日時（ISO・日本時間） */
		private String firstAt;
		private String lastAt;
		/** 例のメッセージ（最後の 1 件。長いものは切る・パスワードなどは伏せる） */
		private String sampleMessage;
		/** 直し方の例（IAM のポリシー JSON。ロールと操作が分かるときだけ） */
		private String suggestedPolicy;
		/** 直し方の例（aws CLI。ロールと操作が分かるときだけ） */
		private String suggestedCommand;
	}

	/** 読めなかったロググループ */
	@Data
	public static class FailedGroup {
		private String logGroup;
		private String error;
	}

	/** 検索結果 */
	@Data
	public static class PermissionErrorResponse {
		/** 調べた時間（何時間前から） */
		private int hours;
		private String from;
		private String to;
		/** 調べたロググループの数 */
		private int scannedGroups;
		/** 見つかった権限エラーの行数（まとめる前） */
		private int totalEvents;
		/** 件数の上限に達して途中で打ち切ったロググループがある */
		private boolean truncated;
		private List<PermissionErrorItem> items = new ArrayList<>();
		private List<FailedGroup> failedGroups = new ArrayList<>();
	}
}
