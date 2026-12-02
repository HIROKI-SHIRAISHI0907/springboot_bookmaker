package dev.batch.bm_b013;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import dev.batch.repository.bm.BookDataRepository;
import dev.batch.repository.bm.MatchDetailBatchRepository;
import dev.batch.repository.master.CountryLeagueMasterBatchRepository;
import dev.batch.repository.master.FutureMasterRepository;
import dev.batch.repository.master.InitialMasterCsvRepository;
import dev.batch.repository.master.PointSettingMasterBatchRepository;
import dev.common.constant.MasterNameConstant;
import dev.common.constant.MessageCdConst;
import dev.common.logger.ManageLoggerComponent;
import dev.common.upload.RecordFileOperationOutputDTO;
import dev.common.upload.RecordFileOperationService;

/**
 * テーブル関係の削除
 * @author shiraishitoshio
 *
 */
@Component
@Transactional(rollbackFor = Exception.class)
public class EachTableTransaction {

	/** プロジェクト名 */
	private static final String PROJECT_NAME = EachTableTransaction.class.getProtectionDomain()
			.getCodeSource().getLocation().getPath();

	/** クラス名 */
	private static final String CLASS_NAME = EachTableTransaction.class.getName();

	/** InitialMasterCsvRepository */
	@Autowired
	private InitialMasterCsvRepository initialMasterCsvRepository;

	/** CountryLeagueMasterBatchRepository */
	@Autowired
	private CountryLeagueMasterBatchRepository countryLeagueMasterBatchRepository;

	/** FutureMasterRepository */
	@Autowired
	private FutureMasterRepository futureMasterRepository;

	/** PointSettingMasterBatchRepository */
	@Autowired
	private PointSettingMasterBatchRepository pointSettingMasterBatchRepository;

	/** BookDataRepository */
	@Autowired
	private BookDataRepository bookDataRepository;

	/** 統計詳細データ（match_detail_*）レポジトリ（2026-11 追加） */
	@Autowired
	private MatchDetailBatchRepository matchDetailBatchRepository;

	/** 統計詳細データのバックアップ（aws-s3-outputs-csv-bk の &lt;mid&gt;.zip の detailData/。2026-11-18 追加） */
	@Autowired
	private MatchDetailBackupService matchDetailBackupService;

	/** 消す前の static_data のバックアップ（record バケットの EachTableTransaction/。2026-12-03 追加） */
	@Autowired
	private RecordFileOperationService recordFileOperationService;

	/** ログ管理クラス */
	@Autowired
	private ManageLoggerComponent manageLoggerComponent;

	/** static_data のバックアップ zip を置く record バケットのフォルダ（2026-12-03 追加） */
	private static final String STATIC_BACKUP_FOLDER = "EachTableTransaction";

	private static final DateTimeFormatter BACKUP_TS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

	/**
	 * 実行
	 */
	public void execute(TransactionDTO dto) throws Exception {
		final String METHOD_NAME = "execute";
		// ログ出力
		this.manageLoggerComponent.debugStartInfoLog(
				PROJECT_NAME, CLASS_NAME, METHOD_NAME);

		// 統計詳細データ（match_detail_* の 9 テーブル）削除（2026-11 追加）
		// static_data の match_id で対象の試合を決めるので、static_data を消す（このメソッドの最後のループ）より前に行う。
		// サブリーグありの国リーグは dto.getCountryLeague() に入っていない（SeasonDataWrapper で外す）ので消さない。
		// 2026-12-03: 直近のシーズン（既定 4）は残し、境目（retentionCutoff）より前の試合だけ消す
		Map<String, String> cutoffMap = dto.getRetentionCutoff() == null ? Collections.emptyMap() : dto.getRetentionCutoff();
		int delMDResultSum = 0;
		for (String countryLeague : dto.getCountryLeague()) {
			String cutoff = cutoffMap.get(countryLeague);
			if (cutoff == null) {
				this.manageLoggerComponent.debugInfoLog(
						PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
						"残す期間の境目が無いため試合データ（試合詳細・試合予定・static_data）は消しません: " + countryLeague);
				continue;
			}
			String[] pair = splitCountryLeague(countryLeague);
			String country = pair[0];
			String league = pair[1];
			if (country.isEmpty() || league.isEmpty()) {
				continue;
			}
			String colon = country + ": " + league;
			String slash = country + " / " + league;
			try {
				// 消す前に aws-s3-outputs-csv-bk の <mid>.zip（detailData/）に入れる（置けなければ例外 → ロールバックして消さない。2026-11-18 追加）
				matchDetailBackupService.backup(colon, escapeLike(colon), slash, escapeLike(slash), cutoff);
				int delMDResult = matchDetailBatchRepository.deleteByLeague(
						colon, escapeLike(colon), slash, escapeLike(slash), cutoff);
				delMDResultSum += delMDResult;
				this.manageLoggerComponent.debugInfoLog(
						PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
						"match_detail_delete: " + colon + " 試合日 < " + cutoff + " 試合数=" + delMDResult);
			} catch (Exception e) {
				this.manageLoggerComponent.debugErrorLog(
						PROJECT_NAME, CLASS_NAME, METHOD_NAME,
						MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e);
				throw e;
			}
		}
		this.manageLoggerComponent.debugInfoLog(
				PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
				"match_detail_delete_sum=" + delMDResultSum);

		// initial_reading_csv_masterの対象レコード削除
		for (String countryLeague : dto.getCountryLeague()) {
			String[] pair = splitCountryLeague(countryLeague);
			String country = pair[0];
			String league = pair[1];

			int delINResultSum = 0;
			List<String> masterList = new ArrayList<String>();
			masterList.add(MasterNameConstant.COUNTRY_LEAGUE_SEASON_MASTER);
			masterList.add(MasterNameConstant.COUNTRY_LEAGUE_MASTER);
			for (String master : masterList) {
				try {
					int delINResult = initialMasterCsvRepository.delete(country, league, master);
					delINResultSum += delINResult;
				} catch (Exception e) {
					this.manageLoggerComponent.debugErrorLog(
							PROJECT_NAME, CLASS_NAME, METHOD_NAME,
							MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e);
					throw e;
				}
			}

			this.manageLoggerComponent.debugInfoLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
					"initial_master_csv_delete_sum=" + delINResultSum);
		}

		for (String countryLeague : dto.getCountryLeague()) {
			String[] pair = splitCountryLeague(countryLeague);
			String country = pair[0];
			String league = pair[1];

			// country_league_masterのdel_flg=1に変更
			int delCLResultSum = 0;
			try {
				int delCLResult = countryLeagueMasterBatchRepository.logicalDeleteByCountryLeague(country, league);
				delCLResultSum += delCLResult;
			} catch (Exception e) {
				this.manageLoggerComponent.debugErrorLog(
						PROJECT_NAME, CLASS_NAME, METHOD_NAME,
						MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e);
				throw e;
			}

			this.manageLoggerComponent.debugInfoLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
					"country_league_master_delete_sum=" + delCLResultSum);
		}

		for (String countryLeague : dto.getCountryLeague()) {
			String[] pair = splitCountryLeague(countryLeague);
			String country = pair[0];
			String league = pair[1];

			// point_setting_master
			int delPTResultSum = 0;
			try {
				int delPTResult = pointSettingMasterBatchRepository.delete(country, league);
				delPTResultSum += delPTResult;
			} catch (Exception e) {
				this.manageLoggerComponent.debugErrorLog(
						PROJECT_NAME, CLASS_NAME, METHOD_NAME,
						MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e);
				throw e;
			}

			this.manageLoggerComponent.debugInfoLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
					"point_setting_master_delete_sum=" + delPTResultSum);
		}


		for (String countryLeague : dto.getCountryLeague()) {
			String[] pair = splitCountryLeague(countryLeague);
			String country = pair[0];
			String league = pair[1];
			// data_category は「国: リーグ - ラウンドxx」形式を想定
			String dataCategoryPrefix = country + ": " + league;

			// Futureテーブル該当データ削除（2026-12-03: 完全一致か「国: リーグ - …」で、境目より前の試合予定だけ）
			int delFResultSum = 0;
			String fCutoff = cutoffMap.get(countryLeague);
			if (fCutoff == null) {
				continue;
			}
			try {
				int delFResult = futureMasterRepository.deleteOldByLeague(
						dataCategoryPrefix, escapeLike(dataCategoryPrefix), fCutoff);
				delFResultSum += delFResult;
			} catch (Exception e) {
				this.manageLoggerComponent.debugErrorLog(
						PROJECT_NAME, CLASS_NAME, METHOD_NAME,
						MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e);
				throw e;
			}

			this.manageLoggerComponent.debugInfoLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
					"future_master_delete_sum=" + delFResultSum);
		}

		for (String countryLeague : dto.getCountryLeague()) {
			String[] pair = splitCountryLeague(countryLeague);
			String country = pair[0];
			String league = pair[1];
			// data_category は「国: リーグ - ラウンドxx」形式を想定
			String dataCategoryPrefix = country + ": " + league;

			// Dataテーブル該当データ削除（2026-12-03: 完全一致か「国: リーグ - …」で、境目より前の行だけ。消す前に CSV で record バケットへバックアップ）
			int delDResultSum = 0;
			String dCutoff = cutoffMap.get(countryLeague);
			if (dCutoff == null) {
				continue;
			}
			try {
				backupStaticData(countryLeague, dataCategoryPrefix, dCutoff);
				int delDResult = bookDataRepository.deleteOldByLeague(
						dataCategoryPrefix, escapeLike(dataCategoryPrefix), dCutoff);
				delDResultSum += delDResult;
			} catch (Exception e) {
				this.manageLoggerComponent.debugErrorLog(
						PROJECT_NAME, CLASS_NAME, METHOD_NAME,
						MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e);
				throw e;
			}

			this.manageLoggerComponent.debugInfoLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
					"data_delete_sum=" + delDResultSum + " (" + dataCategoryPrefix + " record_time < " + dCutoff + ")");
		}

		// endLog
		this.manageLoggerComponent.debugEndInfoLog(
				PROJECT_NAME, CLASS_NAME, METHOD_NAME);
	}

	/**
	 * 消す前の static_data を CSV にして zip で record バケットに置く（2026-12-03 追加）
	 * <p>record バケットの EachTableTransaction/static_data_&lt;国-リーグ&gt;_&lt;日時&gt;.zip。
	 * 置けなければ例外（ロールバックして消さない）。対象が 0 行なら何もしない。</p>
	 */
	private void backupStaticData(String countryLeague, String category, String cutoff) throws IOException {
		final String METHOD_NAME = "backupStaticData";
		int count = bookDataRepository.countOldByLeague(category, escapeLike(category), cutoff);
		if (count == 0) {
			this.manageLoggerComponent.debugInfoLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
					"static_data_backup: " + category + " 対象 0 行（record_time < " + cutoff + "）");
			return;
		}
		List<String> columns = matchDetailBatchRepository.findColumns("static_data");
		String safeName = countryLeague.replaceAll("[\\\\/:*?\"<>|\\s]", "_");
		String baseName = "static_data_" + safeName + "_" + LocalDateTime.now().format(BACKUP_TS);
		Path work = Files.createTempDirectory("static-backup-");
		Path csv = work.resolve(baseName + ".csv");
		long[] n = { 0 };
		IOException[] err = { null };
		try (OutputStream out = Files.newOutputStream(csv)) {
			out.write(new byte[] { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF });
			writeCsvLine(out, columns);
			bookDataRepository.selectOldByLeague(category, escapeLike(category), cutoff, ctx -> {
				if (err[0] != null) {
					return;
				}
				LinkedHashMap<String, Object> row = ctx.getResultObject();
				List<String> values = new ArrayList<>(columns.size());
				for (String c : columns) {
					Object v = row.get(c);
					values.add(v == null ? "" : String.valueOf(v));
				}
				try {
					writeCsvLine(out, values);
					n[0]++;
				} catch (IOException e) {
					err[0] = e;
				}
			});
		}
		if (err[0] != null) {
			throw err[0];
		}
		if (n[0] != count) {
			throw new IOException("static_data のバックアップ行数が合いません: " + category + " count=" + count + " written=" + n[0]);
		}
		RecordFileOperationOutputDTO res = recordFileOperationService.uploadCsvFilesAsZip(
				STATIC_BACKUP_FOLDER, baseName + ".zip", List.of(csv), work);
		if (res == null || res.getInfoCd() != 0) {
			throw new IOException("static_data のバックアップ zip を record バケットに置けませんでした: " + baseName);
		}
		this.manageLoggerComponent.debugInfoLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
				"static_data_backup: " + STATIC_BACKUP_FOLDER + "/" + baseName + ".zip 行数=" + n[0]);
		try {
			Files.deleteIfExists(csv);
		} catch (IOException ignore) {
			// 一時ファイルなので無視
		}
	}

	/** CSV 1 行（"" で囲み、中の " は "" にする。改行は CRLF） */
	private static void writeCsvLine(OutputStream out, List<String> values) throws IOException {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < values.size(); i++) {
			if (i > 0) {
				sb.append(',');
			}
			String v = values.get(i) == null ? "" : values.get(i);
			sb.append('"').append(v.replace("\"", "\"\"")).append('"');
		}
		sb.append("\r\n");
		out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
	}

	/** LIKE のワイルドカード（\\ % _）をエスケープする（PostgreSQL の既定のエスケープ文字は \\） */
	private static String escapeLike(String s) {
		return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
	}

	/**
	 * "country-league" を country / league に分解
	 *
	 * league 側に "-" が含まれる可能性があるので、最初の "-" だけで分割する
	 */
	private String[] splitCountryLeague(String countryLeague) {
		if (countryLeague == null || countryLeague.isBlank()) {
			return new String[] { "", "" };
		}

		int idx = countryLeague.indexOf('-');
		if (idx < 0) {
			return new String[] { "", "" };
		}

		String country = countryLeague.substring(0, idx).trim();
		String league = countryLeague.substring(idx + 1).trim();

		return new String[] { country, league };
	}

}
