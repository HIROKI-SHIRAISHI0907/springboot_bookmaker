package dev.db.common.dto;

// 2026-12-18 bookmakers-db（db-common）に移動。以前は複数のプロジェクトに同じものがあった

import lombok.Data;

@Data
public class DataCategoryDTO {

	private String dataCategory;

	private String times;

}
