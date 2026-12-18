package dev.db.common.dto;

// 2026-12-18 bookmakers-db（db-common）に移動。以前は複数のプロジェクトに同じものがあった

import lombok.Data;

@Data
public class SeqKeyDTO {

	private String seqKey;

	private String matchId;

	private String times;

	private String homeTeamName;

	private String awayTeamName;

	private String recordTime;

}
