package dev.web.controller;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import dev.web.api.league.bm_w001.LeagueGroupedDTO;
import dev.web.api.league.bm_w001.LeagueMenuService;
import lombok.RequiredArgsConstructor;

/**
 * ヘッダーの「リーグ」メニュー（2026-12-04 追加）
 * <p>GET /v1/api/leagues/grouped … 国ごとのリーグ一覧。ログイン不要（誰でも同じ内容）。</p>
 * @author shiraishitoshio
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/leagues")
public class LeagueMenuController {

	private final LeagueMenuService service;

	@GetMapping("/grouped")
	public ResponseEntity<List<LeagueGroupedDTO>> grouped() {
		return ResponseEntity.ok(service.grouped());
	}
}
