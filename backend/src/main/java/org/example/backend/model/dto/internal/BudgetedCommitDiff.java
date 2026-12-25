package org.example.backend.model.dto.internal;

import java.util.List;

public record BudgetedCommitDiff(
		String sha,
		int totalAdditions,
		int totalDeletions,
		int totalChanges,
		List<BudgetedFileDiff> retainedFiles,
		List<ChangedFileInventoryItem> fileInventory,
		DiffCoverage coverage
) {
}
