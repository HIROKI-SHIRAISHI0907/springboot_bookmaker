package dev.db.common.dto;

// 2026-12-18 bookmakers-db（db-common）に移動。以前は複数のプロジェクトに同じものがあった

import lombok.AllArgsConstructor;
import lombok.Data;

@Data
@AllArgsConstructor
public class TeamPair {
	private String homeTeamName;
	private String awayTeamName;
}
