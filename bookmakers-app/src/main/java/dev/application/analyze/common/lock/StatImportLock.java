package dev.application.analyze.common.lock;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

/**
 * 統計の取り込み（B006・B018）を、別の ECS タスクと同時に動いても二重にしないためのロック（2026-12-15 追加）。
 * <p>
 * PostgreSQL のアドバイザリーロック（2 つの int の形。{@code pg_try_advisory_lock(用途の番号, hashtext(キー))}）を使う。
 * 待たずにすぐ結果を返すので、取れなかったら「別の実行が処理中」として飛ばす。
 * 統計は加算型のもの（BM_M003 など）があり、同じ CSV・同じ試合を 2 回取り込むと二重に足されるため。
 * </p>
 * <ul>
 *   <li>ロックは専用の接続で取り、同じ接続で外す（{@link Handle#close()}）。接続はそのあとプールに返す。</li>
 *   <li>タスクが落ちて接続が切れれば、ロックは PostgreSQL が自動で外す（ロックが残り続けることはない）。</li>
 *   <li>番号は 1 つの bigint の形のロック（PgAdvisoryLock・BookDataRepository.lockByTeams）とは別の空間なので重ならない。</li>
 * </ul>
 */
@Slf4j
@Component
public class StatImportLock {

	/** B006: 統計 CSV 1 本ごと（キー = S3 の key） */
	public static final int NS_B006_CSV = 6006;

	/** B018: 実行全体（キー = "B018"） */
	public static final int NS_B018 = 6018;

	private final DataSource dataSource;

	public StatImportLock(@Qualifier("bmDataSource") DataSource dataSource) {
		this.dataSource = dataSource;
	}

	/**
	 * ロックを取る。取れなければ null（別の実行が持っている）。
	 * 取れたら必ず try-with-resources で閉じること。
	 */
	public Handle tryLock(int namespace, String key) throws SQLException {
		Connection conn = dataSource.getConnection();
		boolean ok = false;
		try {
			try (PreparedStatement ps = conn.prepareStatement("SELECT pg_try_advisory_lock(?, hashtext(?))")) {
				ps.setInt(1, namespace);
				ps.setString(2, key);
				try (ResultSet rs = ps.executeQuery()) {
					ok = rs.next() && rs.getBoolean(1);
				}
			}
			if (!ok) {
				return null;
			}
			return new Handle(conn, namespace, key);
		} finally {
			if (!ok) {
				conn.close();
			}
		}
	}

	/** 取ったロック。close で外して接続を返す */
	public static final class Handle implements AutoCloseable {
		private final Connection conn;
		private final int namespace;
		private final String key;

		private Handle(Connection conn, int namespace, String key) {
			this.conn = conn;
			this.namespace = namespace;
			this.key = key;
		}

		@Override
		public void close() {
			try (Connection c = conn;
					PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_unlock(?, hashtext(?))")) {
				ps.setInt(1, namespace);
				ps.setString(2, key);
				ps.execute();
			} catch (SQLException e) {
				// 外せなくても接続を閉じれば（プールが捨てれば）外れる。処理は止めない
				log.warn("[StatImportLock] ロックを外せませんでした namespace={}, key={}, e={}", namespace, key, e.toString());
			}
		}
	}
}
