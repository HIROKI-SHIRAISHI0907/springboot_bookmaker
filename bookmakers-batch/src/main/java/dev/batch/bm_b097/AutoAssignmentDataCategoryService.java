package dev.batch.bm_b097;


import dev.db.common.dto.NoRoundMatch;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import dev.batch.b008repository.master.OriginFutureMasterRepository;
import dev.db.common.bm.BookDataRepository;
import dev.batch.repository.master.FutureMasterRepository;
import dev.common.constant.MessageCdConst;
import dev.common.entity.FutureEntity;
import dev.common.logger.ManageLoggerComponent;
import dev.common.util.DateOffsetDecisionUtil;

/**
 * AutoAssignmentDataCategoryServiceロジック
 * @author shiraishitoshio
 *
 */
@Component
public class AutoAssignmentDataCategoryService {

	/** プロジェクト名 */
	private static final String PROJECT_NAME = AutoAssignmentDataCategoryService.class.getProtectionDomain()
			.getCodeSource().getLocation().getPath();
	/** クラス名 */
	private static final String CLASS_NAME = AutoAssignmentDataCategoryService.class.getName();

	/** 実行モード */
	private static final String EXEC_MODE = "AUTO_ASSIGNMENT_DATA_CATEGORY";

	private static final String ROUND = "ラウンド";

	@Autowired
	private BookDataRepository bookDataRepository;

	@Autowired
	private FutureMasterRepository futureMasterRepository;

	/** 試合予定を match_id（mid）で引く（B008 と同じ。2026-12-02 追加） */
	@Autowired
	private OriginFutureMasterRepository originFutureMasterRepository;

	@Autowired
	private ManageLoggerComponent manageLoggerComponent;

	/**
	 * 形式的なデータカテゴリを割り当てる
	 */
	public void execute() throws Exception {
		final String METHOD_NAME = "execute";
		this.manageLoggerComponent.init(EXEC_MODE, null);
		this.manageLoggerComponent.debugStartInfoLog(
				PROJECT_NAME, CLASS_NAME, METHOD_NAME);

		// 1週間のうちに登録されたリアルタイムデータ、未来データのうち、ラウンドが入っていないデータを取得
		String[] previousDayRange = DateOffsetDecisionUtil.previousWeekDaysRangeAsUtcIsoStrings();
		String todayStart = previousDayRange[0];
		String todayEnd = previousDayRange[1];

		this.manageLoggerComponent.debugInfoLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME
			    ,MessageCdConst.MCD00099I_LOG, "システム時間検索期間: " + todayStart + "~" + todayEnd +
			    "(日本時間換算: " + DateOffsetDecisionUtil.toIsoJstRangeString(previousDayRange) + ")");

		List<FutureEntity> weekFutureList = futureMasterRepository.findWeeksData(todayStart, todayEnd);

		this.manageLoggerComponent.debugInfoLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME
			    ,MessageCdConst.MCD00099I_LOG, "weekFutureList: " + weekFutureList.size() + "件");

		// データカテゴリのセットを取得（同一カードの重複は除去）
		List<TeamPairWithDataCategory> pairs = weekFutureList.stream()
		        .map(f -> new TeamPairWithDataCategory(f.getGameTeamCategory(),
		        f.getHomeTeamName(), f.getAwayTeamName()))
		        .collect(Collectors.toList());

		this.manageLoggerComponent.debugInfoLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME
			    ,MessageCdConst.MCD00099I_LOG, "pairs: " + pairs + "");

		Set<String> processedPairs = new HashSet<>();

		// update
		for (TeamPairWithDataCategory pairWithDataCategory : pairs) {
		    String home = pairWithDataCategory.getHomeTeamName();
		    String away = pairWithDataCategory.getAwayTeamName();
		    String dataCategory = pairWithDataCategory.getDataCategory();

		    this.manageLoggerComponent.debugInfoLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME
				    ,MessageCdConst.MCD00099I_LOG, "home: " + home + ", away: " + away + ", dataCategory: "
				    + dataCategory);

		    // 同一カードはこのバッチ内で1回だけ処理する
		    if (!processedPairs.add(home + "|" + away)) {
		        continue;
		    }

		    // 「ラウンド」が存在する場合は、何もしない
		    if (roundChk(dataCategory)) {
		        continue;
		    }

		    // ラウンドがない場合、同じチームから別のデータカテゴリを取得する
		    String newDataCategory = getDataCategoryWithNull(home);
		    if (newDataCategory == null) {
		        newDataCategory = getDataCategoryWithNull(away);
		    }

		    // どこにも代替カテゴリが見つからない場合は更新しない
		    // （nullで更新すると、既にラウンド無しの正しい値が入っている行までNULLで上書きしてしまうため）
		    if (newDataCategory == null) {
		        continue;
		    }

		    // XX: YYY リーグ - ラウンド Z 形式であれば、リーグ名部分だけを取り出す
		    newDataCategory = extractLeagueOnly(newDataCategory);
		    if (newDataCategory.isEmpty()) {
		        continue;
		    }

		    // 更新
		    this.bookDataRepository.updateByDataCategoryWithNotRound(newDataCategory, home, away);
		    this.futureMasterRepository.updateByGameTeamCategoryWithNotRound(newDataCategory, home, away);
		}

		// 2026-12-02 追加: ラウンドが付いていない試合に、試合予定（同じ mid）のラウンドを後から付ける
		backfillRoundsByMatchId(METHOD_NAME);

		// endLog
		this.manageLoggerComponent.debugEndInfoLog(
				PROJECT_NAME, CLASS_NAME, METHOD_NAME);
		this.manageLoggerComponent.clear();
	}

	/**
	 * 「ラウンド」が存在するか
	 * @param dataCategory
	 * @return
	 */
	private boolean roundChk(String dataCategory) {
		return (dataCategory == null || dataCategory.isEmpty()
				|| !dataCategory.contains(ROUND)) ? false : true;
	}

	/**
	 * 引数から渡ってきたチームと別の対戦データがある場合、dataCategoryを取得する
	 * ただしdataCategoryがnullの場合のみ
	 * @param dataCategory
	 * @return
	 */
	private String getDataCategoryWithNull(String team) {
		String futureGameTeamCategory = futureMasterRepository.findGameTeamCategoryByTeams(team);
		if (futureGameTeamCategory != null) return futureGameTeamCategory;

		String dataDataCategory = bookDataRepository.findDataCategoryByTeams(team);
		if (dataDataCategory != null) return dataDataCategory;

		return null;
	}

	/**
	 * 「ラウンド」があれば除去
	 * @param dataCategory
	 * @return
	 */
	private String extractLeagueOnly(String dataCategory) {
	    if (dataCategory == null) {
	        return null;
	    }
	    return dataCategory.replaceAll("\\s*-\\s*ラウンド.*$", "").trim();
	}

	/**
	 * ラウンドが付いていない試合（static_data が「国: リーグ」のまま）に、試合予定のラウンドを後から付ける（2026-12-02 追加）
	 * <p>試合予定（future_master）の登録が試合より後だと、B008 の取り込み時にラウンドが決まらない
	 * （例: ジェノア vs ACミラン 2026-11-08。予定の登録は 11-10）。全期間の「ラウンドなし」の試合を match_id 単位で見て、
	 * 同じ mid の予定にラウンドがあり、国・リーグ（最初の「 - 」より前）が今の値と同じときだけ、その試合の行を
	 * 「国: リーグ - ラウンド N」に更新する（B008 の DataCategoryService と同じ形。段階名「クラウスラ」などは入れない）。
	 * 別の大会（カップ戦など）・国リーグが違う予定は使わない。同じカードの別シーズンの行は match_id が違うので変わらない。</p>
	 */
	private void backfillRoundsByMatchId(String methodName) {
		List<NoRoundMatch> targets = bookDataRepository.findNoRoundMatches();
		int matched = 0;
		int rows = 0;
		for (NoRoundMatch t : targets) {
			String future = originFutureMasterRepository.findGameTeamCategoryByMid(t.getMatchId());
			if (future == null || !roundChk(future)) {
				continue;
			}
			// 国・リーグは最初の「 - 」より前で比べる（B008 の DataCategoryService と同じ）。
			// 2026-12-02: 試合予定に段階名が入る（例: 「コロンビア: プリメーラ A - クラウスラ - ラウンド 9」）リーグも一致とみなす
			String futureBase = future.trim();
			int dash = futureBase.indexOf(" - ");
			if (dash >= 0) {
				futureBase = futureBase.substring(0, dash).trim();
			}
			if (!normalize(futureBase).equals(normalize(t.getDataCategory()))) {
				continue;
			}
			java.util.regex.Matcher rm = java.util.regex.Pattern.compile(ROUND + "\\s*([0-9]+)").matcher(future);
			String round = null;
			while (rm.find()) {
				round = rm.group(1);
			}
			if (round == null || "0".equals(round)) {
				continue;
			}
			// B008 と同じ形「国: リーグ - ラウンド N」にする（段階名は入れない）
			String newCategory = t.getDataCategory().trim() + " - " + ROUND + " " + round;
			int n = bookDataRepository.updateRoundByMatchId(t.getMatchId(), t.getDataCategory(), newCategory);
			if (n > 0) {
				matched++;
				rows += n;
				this.manageLoggerComponent.debugInfoLog(PROJECT_NAME, CLASS_NAME, methodName,
						MessageCdConst.MCD00099I_LOG, "ラウンド付与: mid=" + t.getMatchId() + " " + t.getDataCategory()
								+ " -> " + newCategory + "（試合予定: " + future.trim() + "）(" + n + "行)");
			}
		}
		this.manageLoggerComponent.debugInfoLog(PROJECT_NAME, CLASS_NAME, methodName,
				MessageCdConst.MCD00099I_LOG, "ラウンド付与: 対象 " + targets.size() + " 試合 / 付与 " + matched + " 試合・"
						+ rows + " 行");
	}

	/** 比較用（NFKC・空白を詰める） */
	private static String normalize(String s) {
		return s == null ? "" : java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC).replaceAll("\\s+", "");
	}

}
