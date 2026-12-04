package dev.web.api.bm_a044;

import lombok.Data;

/**
 * ダービーの組み合わせ 1 件（2026-12-04 追加）
 * @author shiraishitoshio
 */
@Data
public class DerbyDTO {
	private Long id;
	private String country;
	/** 名前の順で小さいほう */
	private String team1;
	private String team2;
	/** 例: 多摩川クラシコ（空なら「ダービーマッチ」） */
	private String derbyName;
	/** 日本時間 "yyyy-MM-dd HH:mm:ss" */
	private String updateTime;
	private String updateId;
}
