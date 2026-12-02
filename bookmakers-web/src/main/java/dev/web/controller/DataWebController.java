package dev.web.controller;

import java.util.List;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import dev.common.entity.DataEntity;
import dev.web.api.bm_a001.DataRequest;
import dev.web.api.bm_a001.DataResponse;
import dev.web.api.bm_a001.DataService;
import dev.web.api.bm_a025.RealTimeDataDTO;
import dev.web.api.bm_a025.RealTimeDataRequest;
import dev.web.api.bm_a025.RealTimeDataResponse;
import dev.web.api.bm_a025.RealTimeDataSearchCondition;
import dev.web.api.bm_a025.RealTimeDataService;
import dev.web.api.bm_a042.LeagueNameStatDTO;
import dev.web.api.bm_a042.LeagueRenameRequest;
import dev.web.api.bm_a042.LeagueRenameResponse;
import dev.web.api.bm_a042.LeagueRenameService;
import lombok.RequiredArgsConstructor;

/**
 * Data取得用
 * @author shiraishitoshio
 *
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api")
public class DataWebController {

    private final DataService service;

    private final RealTimeDataService realTimeDataService;

    private final LeagueRenameService leagueRenameService;

    /**
     * dataを更新する。
     *
     * PATCH /api/data
     */
    @PatchMapping("/data")
    public ResponseEntity<DataResponse> patchData(
            @RequestBody DataRequest req) {

        DataResponse res = service.update(req);

        HttpStatus status = switch (res.getResponseCode()) {
            case "200" -> HttpStatus.OK;                    // SUCCESS
            case "400" -> HttpStatus.BAD_REQUEST;           // 必須不足
            case "404" -> HttpStatus.NOT_FOUND;             // NOT_FOUND
            case "409" -> HttpStatus.CONFLICT;              // LINK_ALREADY_USED
            default -> HttpStatus.INTERNAL_SERVER_ERROR;    // ERROR
        };

        return ResponseEntity.status(status).body(res);
    }

    /**
     * data を1件取得する。
     *
     * GET /api/data
     */
    @GetMapping("/data")
    public ResponseEntity<Optional<DataEntity>> find(@RequestBody DataRequest req) {
        return ResponseEntity.ok(service.find(req));
    }

    /**
	 * real-time-data を全件取得する。
	 *
	 * GET /api/real-time-data
	 */
	@GetMapping("/real-time-data")
	public ResponseEntity<List<RealTimeDataDTO>> findAll() {
		return ResponseEntity.ok(realTimeDataService.findGroupingAll());
	}

	/**
	 * real-time-data を条件検索する（指定された条件のみ WHERE に効く）。
	 *
	 * GET /api/real-time-data/search
	 */
	@GetMapping("/real-time-data/search")
	public ResponseEntity<List<RealTimeDataDTO>> search(
			@ModelAttribute RealTimeDataSearchCondition cond) {
		return ResponseEntity.ok(realTimeDataService.search(cond));
	}

	@PostMapping("/real-time-data/update")
	public ResponseEntity<RealTimeDataResponse> update(@RequestBody RealTimeDataRequest dto) {
		return ResponseEntity.ok(realTimeDataService.update(dto));
	}

	/** リーグ名の置き換え: 「国: リーグ」ごとの件数（2026-12-02 追加） */
	@GetMapping("/real-time-data/league-names")
	public ResponseEntity<List<LeagueNameStatDTO>> leagueNames(@RequestParam(value = "country", required = false) String country) {
		return ResponseEntity.ok(leagueRenameService.leagues(country));
	}

	/** リーグ名の置き換え: 確認（何も変えない） */
	@PostMapping("/real-time-data/league-rename/preview")
	public ResponseEntity<LeagueRenameResponse> leagueRenamePreview(@RequestBody LeagueRenameRequest req) {
		return toResponse(leagueRenameService.preview(req));
	}

	/** リーグ名の置き換え: 実行 */
	@PostMapping("/real-time-data/league-rename")
	public ResponseEntity<LeagueRenameResponse> leagueRename(@RequestBody LeagueRenameRequest req) {
		return toResponse(leagueRenameService.rename(req));
	}

	private static ResponseEntity<LeagueRenameResponse> toResponse(LeagueRenameResponse res) {
		int code;
		try {
			code = Integer.parseInt(res.getResponseCode());
		} catch (RuntimeException e) {
			code = 500;
		}
		return ResponseEntity.status(code).body(res);
	}

}
