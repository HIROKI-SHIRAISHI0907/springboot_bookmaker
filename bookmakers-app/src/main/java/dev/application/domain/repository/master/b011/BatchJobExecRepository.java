package dev.application.domain.repository.master.b011;

// 2026-11-20 bookmakers-batch（dev.batch.repository.master.BatchJobExecRepository）から移動（B011 を統計用の bookmakers-app で動かすため）

import java.util.List;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import dev.application.batchjob.dto.StatusPair;
import dev.application.batchjob.execcontrol.BatchJobExecEntity;

@Mapper
public interface BatchJobExecRepository {

	@Insert({
		"	    INSERT INTO batch_job_exec (",
		"	        job_id,",
		"	        batch_cd,",
		"	        status,",
		"	        register_id,",
		"	        register_time,",
		"	        update_id,",
		"	        update_time",
		"	    ) VALUES (",
		"	        #{jobId},",
		"	        #{batchCd},",
		"	        #{status},",
		"	        #{registerId}, CAST(#{registerTime} AS timestamptz), #{updateId}, CAST(#{updateTime}  AS timestamptz)",
		"	    );"
	})
	int jobStartExec(BatchJobExecEntity entity);

	@Select("""
			    SELECT COUNT(1)
			 FROM batch_job_exec
			 WHERE
			     batch_cd = #{batchCd}
			     AND status IN ('0','1')
			     AND update_time >= (CURRENT_TIMESTAMP - INTERVAL '2 hours');
			""")
	int jobCountExec(@Param("batchCd") String batchCd);

	/**
	 * 同じ batch_cd の jobStart を順番にするロック（2026-12-15 追加）。
	 * トランザクションのアドバイザリーロックなので、jobStart のトランザクションが終わる（COMMIT / ROLLBACK）と自動で外れる。
	 * これが無いと、2 つのタスクがほぼ同時に jobStart したとき、どちらも「実行中 0 件」と数えて両方 INSERT していた（KK-03-1-11）。
	 */
	@Select("SELECT pg_advisory_xact_lock(hashtext('batch_job_exec:' || #{batchCd})::bigint) IS NULL")
	Boolean lockBatchCd(@Param("batchCd") String batchCd);

	@Update("""
			    UPDATE
			    	batch_job_exec
			    SET
			    	status = #{status},
			    	update_id = 'BATCH',
			    	update_time = CURRENT_TIMESTAMP
			    WHERE
			        job_id = #{jobId}
			""")
	int jobUpdateExc(@Param("jobId") String jobId, @Param("status") int status);

	@Update("""
			    UPDATE batch_job_exec
			    SET
			        status = 99,
			        update_id = 'BATCH',
			        update_time = CURRENT_TIMESTAMP
			    WHERE
			        batch_cd = #{batchCd}
			        AND status IN ('0','1')
			        AND update_time < (CURRENT_TIMESTAMP - INTERVAL '2 hours')
			""")
	int failStaleJobs(@Param("batchCd") String batchCd);

	@Update("""
			    UPDATE batch_job_exec
			    SET
			        update_id = 'BATCH',
			        update_time = CURRENT_TIMESTAMP
			    WHERE
			        job_id = #{jobId}
			        AND status IN ('0','1');
			""")
	int heartbeat(@Param("jobId") String jobId);

	@Delete("""
			<script>
			DELETE FROM batch_job_exec
			WHERE CAST(status AS TEXT) IN
			<foreach collection="statusPairs" item="pair" open="(" separator="," close=")">
				#{pair.status}
			</foreach>
			</script>
			""")
	// 2026-11-24 修正: <script> が無く動的 SQL にならず「Parameter 'pair' not found」になっていた。
	// あわせて条件の名前違い（teamPairs）・VALUES を直し、リストが空でも全件削除にならないよう WHERE を必須にした
	int deleteData(@Param("statusPairs") List<StatusPair> statusPairs);

}