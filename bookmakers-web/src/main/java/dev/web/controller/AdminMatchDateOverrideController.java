package dev.web.controller;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import dev.web.api.bm_a041.MatchDateOverrideRequest;
import dev.web.api.bm_a041.MatchDateOverrideService;
import lombok.RequiredArgsConstructor;

/**
 * 試合日時補正（MatchDateOverridePage.tsx。2026-12-01 追加）
 * <ul>
 *   <li>GET    /v1/api/admin/match-date-override/leagues</li>
 *   <li>GET    /v1/api/admin/match-date-override?country=&amp;league=  手動取得の行しか無い試合と状態</li>
 *   <li>GET    /v1/api/admin/match-date-override/candidates?home=&amp;away=  同じカードの試合予定（試合予定マスタ）</li>
 *   <li>PUT    /v1/api/admin/match-date-override  { matchKey, matchTime, … } 登録（あれば更新）</li>
 *   <li>DELETE /v1/api/admin/match-date-override?matchKey=  解除</li>
 * </ul>
 * 入力が足りないときは 400 { message }。
 * @author shiraishitoshio
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/match-date-override")
public class AdminMatchDateOverrideController {

	private final MatchDateOverrideService service;

	@GetMapping("/leagues")
	public ResponseEntity<?> leagues() {
		return ResponseEntity.ok(service.leagues());
	}

	@GetMapping
	public ResponseEntity<?> list(@RequestParam(name = "country", required = false) String country,
			@RequestParam(name = "league", required = false) String league) {
		try {
			return ResponseEntity.ok(service.list(country, league));
		} catch (IllegalArgumentException e) {
			return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
		}
	}

	@GetMapping("/candidates")
	public ResponseEntity<?> candidates(@RequestParam(name = "home", required = false) String home,
			@RequestParam(name = "away", required = false) String away) {
		return ResponseEntity.ok(service.candidates(home, away));
	}

	@PutMapping
	public ResponseEntity<?> save(@RequestBody MatchDateOverrideRequest req) {
		try {
			service.save(req);
			return ResponseEntity.ok(Map.of("message", "試合日時を設定しました"));
		} catch (IllegalArgumentException e) {
			return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
		}
	}

	@DeleteMapping
	public ResponseEntity<?> delete(@RequestParam(name = "matchKey", required = false) String matchKey) {
		try {
			int n = service.delete(matchKey);
			return ResponseEntity.ok(Map.of("message", n > 0 ? "設定を解除しました" : "解除する設定がありません"));
		} catch (IllegalArgumentException e) {
			return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
		}
	}
}
