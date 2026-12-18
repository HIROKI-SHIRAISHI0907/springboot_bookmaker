package dev.db.common.batchjob;

// 2026-12-18 bookmakers-db（db-common）に移動。以前は bookmakers-batch と bookmakers-app に同じものがあった

import dev.common.entity.MetaEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * ジョブ実行管理テーブル用Entity
 * @author shiraishitoshio
 *
 */
@Data
@EqualsAndHashCode(callSuper = false)
public class BatchJobExecEntity extends MetaEntity {

	/** ジョブID */
	private String jobId;

	/** バッチコード */
	private String batchCd;

	/** ステータス */
	private int status;

}
