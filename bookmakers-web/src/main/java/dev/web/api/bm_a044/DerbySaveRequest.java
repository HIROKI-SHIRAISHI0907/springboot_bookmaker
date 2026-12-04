package dev.web.api.bm_a044;

import lombok.Data;

/**
 * ダービーの登録・更新（id があれば更新。2026-12-04 追加）
 * @author shiraishitoshio
 */
@Data
public class DerbySaveRequest {
	private Long id;
	private String country;
	private String team1;
	private String team2;
	private String derbyName;
}
