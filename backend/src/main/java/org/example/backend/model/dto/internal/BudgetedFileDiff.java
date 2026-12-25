package org.example.backend.model.dto.internal;

import org.example.backend.model.enums.FileCategory;
import org.example.backend.model.enums.FileDiffStatus;

public record BudgetedFileDiff(
		String filename,
		String status,
		FileCategory category,
		FileDiffStatus diffStatus,
		int additions,
		int deletions,
		int changes,
		String retainedPatch,
		int originalPatchChars,
		int retainedPatchChars,
		int estimatedTokens,
		boolean cappedByFileLimit,
		boolean truncatedByBudget
) {
}
