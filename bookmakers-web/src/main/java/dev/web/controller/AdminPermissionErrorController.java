package dev.web.controller;

import java.util.function.Supplier;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import dev.web.api.bm_a013.ApiResult;
import dev.web.api.bm_a045.PermissionErrorDtos.PermissionErrorResponse;
import dev.web.api.bm_a045.PermissionErrorService;

/**
 * 権限エラー確認 API（BM_A045。2026-12-13 追加）
 *
 * GET /api/aws/permission-errors?hours=24&refresh=false
 * <p>Lambda・ECS のロググループから権限エラー（AccessDenied など）を探して、ロール × 操作 × リソースごとに返す。
 * AWS ダッシュボードと同じく、失敗しても HTTP 500 にせず ok=false + error で返す。</p>
 */
@RestController
@RequestMapping("/api/aws")
public class AdminPermissionErrorController {

	private final PermissionErrorService service;

	public AdminPermissionErrorController(PermissionErrorService service) {
		this.service = service;
	}

	@GetMapping("/permission-errors")
	public ApiResult<PermissionErrorResponse> search(
			@RequestParam(defaultValue = "24") final int hours,
			@RequestParam(defaultValue = "false") final boolean refresh) {
		return ApiResult.of("permission-errors", new Supplier<PermissionErrorResponse>() {
			@Override
			public PermissionErrorResponse get() {
				return service.search(hours, refresh);
			}
		});
	}
}
