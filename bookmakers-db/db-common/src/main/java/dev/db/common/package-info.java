/**
 * 2 つ以上の用途（バッチ・統計・バックエンド）で使う DB のクラス（2026-12-18 追加）。
 * <ul>
 *   <li>dev.db.common.bm … soccer_bm（bmSqlSessionTemplate で読み込む）</li>
 *   <li>dev.db.common.master … soccer_bm_master（masterSqlSessionTemplate で読み込む）</li>
 * </ul>
 * 2 つ以上の用途で使うようになったものだけをここに置く（コピーせずここへ移す）。
 */
package dev.db.common;
