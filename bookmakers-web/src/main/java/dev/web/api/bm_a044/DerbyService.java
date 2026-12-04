package dev.web.api.bm_a044;

import java.util.List;

import org.springframework.stereotype.Service;

import dev.web.api.dashboard.auth.DashboardAuthResolver;
import dev.web.repository.master.DerbyWebRepository;
import lombok.RequiredArgsConstructor;

/**
 * ダービーの設定（管理画面 /admin/derby。2026-12-04 追加）
 * <p>同じ国の 2 チームの組み合わせを登録する。並びは名前の順にそろえて 1 組 1 行（ホーム・アウェーを問わない）。
 * 試合予定のアイコン「ダービーマッチ」の判定に使う。削除は論理削除。</p>
 * @author shiraishitoshio
 */
@Service
@RequiredArgsConstructor
public class DerbyService {

	private final DerbyWebRepository repository;
	private final DashboardAuthResolver authResolver;

	public List<DerbyDTO> findAll() {
		return repository.findAll();
	}

	public List<String> countries() {
		return repository.findCountries();
	}

	public List<String> teams(String country) {
		return country == null || country.isBlank() ? List.of() : repository.findTeams(country.trim());
	}

	public List<DerbyDTO> save(DerbySaveRequest req) {
		String country = trim(req == null ? null : req.getCountry());
		String a = trim(req == null ? null : req.getTeam1());
		String b = trim(req == null ? null : req.getTeam2());
		if (country.isEmpty() || a.isEmpty() || b.isEmpty()) {
			throw new IllegalArgumentException("国・チーム 2 つを入れてください");
		}
		if (a.equals(b)) {
			throw new IllegalArgumentException("同じチームどうしは登録できません");
		}
		// 並びをそろえる（ホーム・アウェーを問わず 1 組 1 行）
		String t1 = a.compareTo(b) <= 0 ? a : b;
		String t2 = a.compareTo(b) <= 0 ? b : a;
		String name = trim(req.getDerbyName());
		if (name.length() > 100) {
			throw new IllegalArgumentException("ダービー名は 100 文字までです");
		}
		if (repository.existsActive(country, t1, t2, req.getId())) {
			throw new IllegalArgumentException(country + " の " + t1 + " と " + t2 + " はもう登録されています");
		}
		String user = updateId();
		int n = req.getId() == null
				? repository.insert(country, t1, t2, name.isEmpty() ? null : name, user)
				: repository.update(req.getId(), country, t1, t2, name.isEmpty() ? null : name, user);
		if (n == 0) {
			throw new IllegalArgumentException("保存できませんでした（もう削除されたか、同じ組み合わせがあります）");
		}
		return repository.findAll();
	}

	public List<DerbyDTO> delete(long id) {
		if (repository.delete(id, updateId()) == 0) {
			throw new IllegalArgumentException("削除できませんでした（もう削除されています）");
		}
		return repository.findAll();
	}

	private String updateId() {
		String name = authResolver.currentUserId();
		if (name == null || name.isBlank()) {
			return "ADMIN";
		}
		String s = name.trim();
		return s.length() > 100 ? s.substring(0, 100) : s;
	}

	private static String trim(String s) {
		return s == null ? "" : s.trim();
	}
}
