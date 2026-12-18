package dev.db.common.batchjob;

// 2026-12-18 bookmakers-db（db-common）に移動。以前は bookmakers-batch と bookmakers-app に同じものがあった

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class StatusPair {

	/** ステータス(batch_job_exec用) */
	private String status;

}
