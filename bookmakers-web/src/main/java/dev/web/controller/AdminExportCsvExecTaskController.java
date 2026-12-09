package dev.web.controller;

import java.util.HashMap;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import dev.web.api.bm_w013.StatRequestResource;
import dev.web.api.bm_w013.StatResponseResource;
import dev.web.batch.EcsBatchTaskRunner;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/admin/exec/task")
@RequiredArgsConstructor
public class AdminExportCsvExecTaskController {

	private final EcsBatchTaskRunner runner;

	/**
     * /stat-csv を叩いたら B011 のFargateタスクを起動する
     */
    @PostMapping("/stat-csv")
    public ResponseEntity<StatResponseResource> execute(@RequestBody StatRequestResource req) {

        // 必要ならリクエスト内容を env で渡す（nullは入れない）
        Map<String, String> env = new HashMap<>();
        // 例: env.put("COUNTRY", req.getCountry());
        // 例: env.put("LEAGUE", req.getLeague());

        // 2026-12-09: 管理画面からの手動の起動は、前回から変わっていなくても動かす（bookmakers-app StatRunGate）
        env.put("BM_FORCE", "true");
        String taskArn = runner.runBatch("B011", env);

        StatResponseResource res = new StatResponseResource();
        // あなたのDTO設計に合わせて詰めてOK
        res.setReturnCd("ACCEPTED");
        // resに taskArn を入れられるなら入れるのがおすすめ（進捗追跡できる）
        res.setTaskArn(taskArn);

        return ResponseEntity.ok(res);
    }
}
