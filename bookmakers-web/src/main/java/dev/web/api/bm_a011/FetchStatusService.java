package dev.web.api.bm_a011;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import dev.common.config.PathConfig;
import dev.common.s3.S3Operator;
import dev.web.repository.bm.FetchRequestStatusRepository;
import dev.web.repository.bm.FetchRequestStatusRepository.StatusRow;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 取得依頼の状況を、画面に出すページの行に付ける（2026-12-03 追加）
 *
 * <p>状況はページを出すたびに見直す（バッチ・スクレイパーには手を入れない）。</p>
 * <ol>
 *   <li>データがある（終了済データあり / 統計詳細データあり・取り直し期間切れ）→ 取得済（DONE）</li>
 *   <li>依頼中（QUEUED）で、入れた JSON が S3 に無い（スクレイパーが読んで消した）→ 取得中（RUNNING）</li>
 *   <li>取得中のまま {@link #NG_AFTER_SEC} 経ってもデータが無い → 取れず（NG）。
 *       入れた JSON が分からない依頼中（既に処理待ちの JSON にあった試合）は、依頼から同じ時間で取れず</li>
 * </ol>
 * <p>S3 の一覧はページに「依頼中」があるときだけ、種類ごとに 1 回取る。S3 が読めないときは状況を変えない。</p>
 *
 * @author shiraishitoshio
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FetchStatusService {

	/** 取得中のままこの秒数を過ぎたら取れず（24 時間。終了済データは CSV → B008 の取り込みまで時間がかかるため長め） */
	static final long NG_AFTER_SEC = 24L * 60 * 60;

	/** 終了済データ取得の JSON（fin/b008_fin_getting_data_N.json） */
	private static final String FIN_PREFIX = "fin/b008_fin_getting_data_";

	/** 統計詳細データ取得の JSON（b016_game_detail_path_N.json） */
	private static final String DETAIL_PREFIX = "b016_game_detail_path_";

	private static final Pattern MID_PATTERN = Pattern.compile("[?&]mid=([A-Za-z0-9]+)");

	private final FetchRequestStatusRepository repository;
	private final PathConfig pathConfig;
	private final S3Operator s3Operator;

	/**
	 * ページの行に取得状況を付ける（状況が変わったものは DB も直す）。失敗しても画面は出す（状況が付かないだけ）。
	 */
	public void apply(List<IngestedRowDTO> rows) {
		if (rows == null || rows.isEmpty()) {
			return;
		}
		try {
			applyInternal(rows);
		} catch (Exception e) {
			log.warn("[A011] 取得状況を付けられませんでした: {}", e.toString());
		}
	}

	private void applyInternal(List<IngestedRowDTO> rows) {
		Map<String, List<IngestedRowDTO>> rowsByMid = new HashMap<>();
		Set<String> mids = new LinkedHashSet<>();
		for (IngestedRowDTO r : rows) {
			String mid = midOf(r);
			if (mid != null) {
				mids.add(mid);
				rowsByMid.computeIfAbsent(mid, k -> new ArrayList<>()).add(r);
			}
		}
		if (mids.isEmpty()) {
			return;
		}
		List<StatusRow> statuses = repository.findByMatchIds(new ArrayList<>(mids));
		if (statuses.isEmpty()) {
			return;
		}

		// 依頼中があるときだけ S3 の一覧を取る（null = 読めなかった）
		Set<String> finKeys = null;
		Set<String> detailKeys = null;
		boolean needFin = false;
		boolean needDetail = false;
		for (StatusRow s : statuses) {
			if (FetchRequestStatusRepository.QUEUED.equals(s.status) && s.jsonKey != null) {
				if (FetchRequestStatusRepository.KIND_FINISHED.equals(s.fetchKind)) {
					needFin = true;
				} else {
					needDetail = true;
				}
			}
		}
		if (needFin) {
			finKeys = listKeys(pathConfig.getS3BucketsOutputsFin(), FIN_PREFIX);
		}
		if (needDetail) {
			detailKeys = listKeys(pathConfig.getS3BucketsDetailData(), DETAIL_PREFIX);
		}

		for (StatusRow s : statuses) {
			List<IngestedRowDTO> targets = rowsByMid.get(s.matchId);
			if (targets == null || targets.isEmpty()) {
				continue;
			}
			boolean finished = FetchRequestStatusRepository.KIND_FINISHED.equals(s.fetchKind);
			boolean hasData = false;
			for (IngestedRowDTO r : targets) {
				if (finished ? Boolean.TRUE.equals(r.getHasFinishedData()) : Boolean.TRUE.equals(r.getHasDetailData())) {
					hasData = true;
				}
			}

			String next = nextStatus(s, hasData, finished ? finKeys : detailKeys);
			if (!next.equals(s.status)) {
				if (FetchRequestStatusRepository.DONE.equals(next)) {
					repository.markDone(s.id);
				} else if (FetchRequestStatusRepository.RUNNING.equals(next)) {
					repository.markRunning(s.id);
				} else if (FetchRequestStatusRepository.NG.equals(next)) {
					repository.markNg(s.id);
				}
			}

			FetchStatusDTO dto = new FetchStatusDTO();
			dto.setStatus(next);
			dto.setRequestTime(s.requestTime);
			dto.setPickupTime(s.pickupTime);
			dto.setDoneTime(s.doneTime);
			dto.setJsonKey(s.jsonKey);
			dto.setRequestedBy(s.requestedBy);
			for (IngestedRowDTO r : targets) {
				if (finished) {
					r.setFinishedFetch(dto);
				} else {
					r.setDetailFetch(dto);
				}
			}
		}
	}

	/**
	 * 次の状況。
	 *
	 * @param keys その種類の JSON の S3 キー一覧（読めなかったら null）
	 */
	static String nextStatus(StatusRow s, boolean hasData, Set<String> keys) {
		if (hasData) {
			return FetchRequestStatusRepository.DONE;
		}
		String st = s.status;
		if (FetchRequestStatusRepository.QUEUED.equals(st)) {
			if (s.jsonKey == null) {
				// 入れた JSON が分からない（既に処理待ちの JSON にあった）: 依頼から時間で見る
				return s.requestAgeSec > NG_AFTER_SEC ? FetchRequestStatusRepository.NG : st;
			}
			if (keys == null || keys.contains(s.jsonKey)) {
				return st;
			}
			return FetchRequestStatusRepository.RUNNING;
		}
		if (FetchRequestStatusRepository.RUNNING.equals(st)) {
			return (s.pickupAgeSec > NG_AFTER_SEC) ? FetchRequestStatusRepository.NG : st;
		}
		return st;
	}

	private Set<String> listKeys(String bucket, String prefix) {
		try {
			return new HashSet<>(s3Operator.listKeys(bucket, prefix));
		} catch (Exception e) {
			log.warn("[A011] S3 の一覧を取れませんでした（取得状況は変えません）: s3://{}/{} {}", bucket, prefix, e.toString());
			return null;
		}
	}

	private static String midOf(IngestedRowDTO r) {
		String mk = r.getMatchKey() == null ? "" : r.getMatchKey().trim();
		if (!mk.isEmpty()) {
			return mk;
		}
		String link = r.getData() != null ? r.getData().getGameLink() : null;
		if ((link == null || link.isBlank()) && r.getFuture() != null) {
			link = r.getFuture().getGameLink();
		}
		if (link == null) {
			return null;
		}
		Matcher m = MID_PATTERN.matcher(link);
		return m.find() ? m.group(1) : null;
	}
}
