package dev.web.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import dev.web.api.bm_a044.DerbyDTO;
import dev.web.api.bm_a044.DerbySaveRequest;
import dev.web.api.bm_a044.DerbyService;
import lombok.RequiredArgsConstructor;

/**
 * ダービーの設定（DerbyPage.tsx  /admin/derby。2026-12-04 追加）
 * <ul>
 *   <li>GET    /v1/api/admin/derby             有効なダービーの一覧</li>
 *   <li>GET    /v1/api/admin/derby/countries   国の一覧（チームマスタ）</li>
 *   <li>GET    /v1/api/admin/derby/teams?country=  国のチーム</li>
 *   <li>POST   /v1/api/admin/derby             登録（id があれば更新）。入力エラーは 400 { message }</li>
 *   <li>DELETE /v1/api/admin/derby/{id}        削除（論理削除）</li>
 * </ul>
 * @author shiraishitoshio
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminDerbyWebController {

	private final DerbyService service;

	@GetMapping("/derby")
	public List<DerbyDTO> findAll() {
		return service.findAll();
	}

	@GetMapping("/derby/countries")
	public List<String> countries() {
		return service.countries();
	}

	@GetMapping("/derby/teams")
	public List<String> teams(@RequestParam(required = false) String country) {
		return service.teams(country);
	}

	@PostMapping(value = "/derby", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
	public ResponseEntity<?> save(@RequestBody DerbySaveRequest request) {
		try {
			return ResponseEntity.ok(service.save(request));
		} catch (IllegalArgumentException e) {
			return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
		}
	}

	@DeleteMapping("/derby/{id}")
	public ResponseEntity<?> delete(@PathVariable long id) {
		try {
			return ResponseEntity.ok(service.delete(id));
		} catch (IllegalArgumentException e) {
			return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
		}
	}
}
