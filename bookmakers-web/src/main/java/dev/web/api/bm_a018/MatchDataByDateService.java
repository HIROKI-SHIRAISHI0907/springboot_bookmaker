package dev.web.api.bm_a018;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import dev.common.util.DateOffsetDecisionUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import dev.web.repository.bm.MatchDataRepository;

@Service
public class MatchDataByDateService {
    private static final int DEFAULT_SIZE = 10;
    private static final int MAX_SIZE = 100;

    public static final String CSV_STATUS_CREATED = "CREATED";
    public static final String CSV_STATUS_TARGET = "TARGET";
    public static final String CSV_STATUS_NOT_TARGET = "NOT_TARGET";

    @Autowired
    private MatchDataRepository matchDataRepository;

    public MatchDataByDateListResponse getMatchDataByDate(String targetDate, Integer page, Integer size) {
        String normalizedDate = normalizeTargetDate(targetDate);
        int normalizedPage = normalizePage(page);
        int normalizedSize = normalizeSize(size);
        int offset = (normalizedPage - 1) * normalizedSize;

        int totalCount = matchDataRepository.countMatchDataByDate(normalizedDate);
        int totalPages = (totalCount == 0) ? 0 : (int) Math.ceil((double) totalCount / normalizedSize);
        if (totalPages > 0 && normalizedPage > totalPages) {
            normalizedPage = totalPages;
            offset = (normalizedPage - 1) * normalizedSize;
        }

        List<MatchDataByDateItemResource> items =
                matchDataRepository.findMatchDataByDate(normalizedDate, normalizedSize, offset);

        applyCsvStatus(items);

        MatchDataByDateListResponse response = new MatchDataByDateListResponse();
        response.setTargetDate(normalizedDate);
        response.setPage(normalizedPage);
        response.setSize(normalizedSize);
        response.setCount(totalCount);
        response.setTotalPages(totalPages);
        response.setItems(items);
        return response;
    }

    /**
     * 一覧の各行に csvStatus を付与する。
     * 判定順序:
     * 1. csv_detail_manage に一致するレコードがあれば CREATED（統計CSV作成済）
     * 2. 同一matchIdの times に「前半の時間」「ハーフタイム」「後半の時間」「終了済」が
     *    すべて存在すれば TARGET（統計CSV作成可）
     * 3. それ以外は NOT_TARGET（統計CSV作成非対象）
     */
    private void applyCsvStatus(List<MatchDataByDateItemResource> items) {
        if (items == null || items.isEmpty()) {
            return;
        }

        List<String> matchIds = items.stream()
                .map(MatchDataByDateItemResource::getMatchId)
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .collect(Collectors.toList());
        Set<String> targetMatchIds = matchDataRepository.findMatchIdsWithAllPhases(matchIds);
        // 2026-12-04: 作成非対象の理由（足りない段階）
        java.util.Map<String, boolean[]> phases = matchDataRepository.findPhaseFlags(matchIds);

        for (MatchDataByDateItemResource item : items) {
            if (isAlreadyCreated(item)) {
                item.setCsvStatus(CSV_STATUS_CREATED);
                item.setCsvReason("統計用CSVを作成済みです（毎日 5:00 の統計の取り込みで統計に反映されます）");
                continue;
            }
            String matchId = item.getMatchId();
            String roundNote = hasRound(item.getDataCategory()) ? ""
                    : "\nカテゴリにラウンドが無いため（「国: リーグ - ラウンド N」でない）、このままでは統計用CSVを作れません。データカテゴリ統一管理でラウンドを付けてください";
            if (matchId != null && !matchId.isBlank() && targetMatchIds.contains(matchId)) {
                item.setCsvStatus(CSV_STATUS_TARGET);
                item.setCsvReason("前半・ハーフタイム・後半・終了済のデータがそろっています。毎日 4:00 の統計用CSV作成で作られます" + roundNote);
            } else {
                item.setCsvStatus(CSV_STATUS_NOT_TARGET);
                item.setCsvReason(notTargetReason(matchId == null ? null : phases.get(matchId)) + roundNote);
            }
        }
    }

    /**
     * 作成非対象の理由（2026-12-04 追加）。統計用CSVは「前半の時間・ハーフタイム・後半の時間・終了済」がそろった試合だけ作る。
     */
    static String notTargetReason(boolean[] p) {
        if (p == null) {
            return "試合ID が無い、または試合の時間のデータが無いため、統計用CSVの対象外です";
        }
        java.util.List<String> missing = new java.util.ArrayList<>();
        if (!p[0]) {
            missing.add("前半の時間");
        }
        if (!p[1]) {
            missing.add("ハーフタイム");
        }
        if (!p[2]) {
            missing.add("後半の時間");
        }
        if (!p[3]) {
            missing.add("終了済");
        }
        String head = "統計用CSVは「前半・ハーフタイム・後半・終了済」がそろった試合だけ作ります。足りないデータ: " + String.join("・", missing);
        if (!p[3] && missing.size() == 1) {
            return head + "\n（試合中、または終了済データがまだ取れていません。試合予定・リアルタイムデータ突合確認参照の「終了済データ取得」で取り直せます）";
        }
        if (!p[3]) {
            return head + "\n（試合中か、途中からしか取れていない試合です）";
        }
        return head + "\n（途中のデータが取れていない試合です。リアルタイムデータCSVアップロードで足りない時間を補えます）";
    }

    /** カテゴリに「 - ラウンド N」があるか */
    private static boolean hasRound(String category) {
        return category != null && category.matches(".* - ラウンド \\d+.*");
    }

    private boolean isAlreadyCreated(MatchDataByDateItemResource item) {
        String dataCategory = item.getDataCategory();
        String home = item.getHomeTeamName();
        String away = item.getAwayTeamName();
        if (isBlank(dataCategory) || isBlank(home) || isBlank(away)) {
            return false;
        }
        return matchDataRepository.existsCsvDetailManage(dataCategory.trim(), home, away);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private String normalizeTargetDate(String targetDate) {
        if (targetDate == null || targetDate.isBlank()) {
            return LocalDate.now(DateOffsetDecisionUtil.getZoneId()).toString(); // 日本時間の今日（2026-11-04）
        }
        try {
            return LocalDate.parse(targetDate.trim()).toString();
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("targetDate は yyyy-MM-dd 形式で指定してください。");
        }
    }

    private int normalizePage(Integer page) {
        if (page == null || page < 1) {
            return 1;
        }
        return page;
    }

    private int normalizeSize(Integer size) {
        if (size == null || size < 1) {
            return DEFAULT_SIZE;
        }
        return Math.min(size, MAX_SIZE);
    }
}