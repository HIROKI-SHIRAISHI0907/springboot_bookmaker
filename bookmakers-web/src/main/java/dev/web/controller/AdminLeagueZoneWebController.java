package dev.web.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import dev.web.api.bm_a043.LeagueZoneDTO;
import dev.web.api.bm_a043.LeagueZoneSaveRequest;
import dev.web.api.bm_a043.LeagueZoneService;
import lombok.RequiredArgsConstructor;

/**
 * 順位の圏の設定（LeagueZonePage.tsx  /admin/league-zone。2026-12-04 追加）
 * <ul>
 *   <li>GET  /v1/api/admin/league-zone  シーズン情報の有効なリーグと、その圏の設定</li>
 *   <li>POST /v1/api/admin/league-zone  { items: [{ country, league, topFrom, topTo, topPoFrom, topPoTo, bottomPoFrom, bottomPoTo, bottomFrom, bottomTo }] }（2026-12-06: 順位の範囲）
 *       変更したリーグだけ。4 つとも空なら設定を消す。入力エラーは 400 { message }（1 件でもエラーなら何も保存しない）</li>
 * </ul>
 * @author shiraishitoshio
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminLeagueZoneWebController {

	private final LeagueZoneService service;

	@GetMapping("/league-zone")
	public List<LeagueZoneDTO> findAll() {
		return service.findAll();
	}

	@PostMapping(value = "/league-zone", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
	public ResponseEntity<?> save(@RequestBody LeagueZoneSaveRequest request) {
		try {
			return ResponseEntity.ok(service.save(request));
		} catch (IllegalArgumentException e) {
			return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
		}
	}
}
