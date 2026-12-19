package dev.db.common.bm;

// 2026-12-18 bookmakers-db（db-common）に移動。以前は複数のプロジェクトに同じものがあった

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Options.FlushCachePolicy;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 採番カウンタ（seq_counter）Mapper（batch 用）。
 *
 * <p>application 側の SeqCounterRepository#nextNumber と同じ SQL。
 * 「テーブル名 × シーズン（ここでは発生年）」の番号を1つ進めて返す（無ければ 1 で作成）。</p>
 *
 * <h2>懸念点</h2>
 * <ul>
 *   <li><b>MyBatis のローカルキャッシュ</b>: 同じトランザクションで同じ引数を2回呼ぶと同じ番号が返るため、
 *       {@code flushCache = TRUE} / {@code useCache = false} を付けている。</li>
 *   <li><b>行ロック</b>: 呼び出し元のトランザクションが終わるまで、その行はロックされる
 *       （AnalyzeErrorWriter は REQUIRES_NEW なのですぐに終わる）。</li>
 * </ul>
 */
@Mapper
public interface SeqCounterRepository {

	/**
	 * 指定テーブル×シーズンの番号を1つ進めて、進めた後の番号を返す。
	 *
	 * @param tableName テーブル名
	 * @param season シーズン（analyze_error_match は発生年）
	 * @return 採番した番号（1 始まり）
	 */
	@Select({
			"INSERT INTO seq_counter (table_name, season, last_no,",
			"  register_id, register_time, update_id, update_time)",
			"VALUES (#{tableName}, #{season}, 1, 'SYSTEM', NOW(), 'SYSTEM', NOW())",
			"ON CONFLICT (table_name, season)",
			"DO UPDATE SET last_no = seq_counter.last_no + 1,",
			"  update_id = 'SYSTEM', update_time = NOW()",
			"RETURNING last_no"
	})
	@Options(flushCache = FlushCachePolicy.TRUE, useCache = false)
	long nextNumber(@Param("tableName") String tableName, @Param("season") String season);

	// ===== 2026-12-19 bookmakers-app の同じテーブルのマッパーから統合 =====


	/**
	 * 【追加】まとめて count 個採番し、採番後の最終番号を返す（今回の番号は 最終番号-count+1 〜 最終番号）。
	 * 1試合で数百行を登録する BM（BM_M023 など）で、1行ずつ採番すると seq_counter の更新が数百回になるため。
	 *
	 * @param count 採番する個数（1 以上）
	 * @return 採番後の last_no
	 */
	@Select({
			"INSERT INTO seq_counter (table_name, season, last_no,",
			"  register_id, register_time, update_id, update_time)",
			"VALUES (#{tableName}, #{season}, #{count}, 'SYSTEM', NOW(), 'SYSTEM', NOW())",
			"ON CONFLICT (table_name, season)",
			"DO UPDATE SET last_no = seq_counter.last_no + #{count},",
			"  update_id = 'SYSTEM', update_time = NOW()",
			"RETURNING last_no"
	})
	@Options(flushCache = FlushCachePolicy.TRUE, useCache = false)
	long nextNumberBlock(@Param("tableName") String tableName, @Param("season") String season,
			@Param("count") int count);
}
