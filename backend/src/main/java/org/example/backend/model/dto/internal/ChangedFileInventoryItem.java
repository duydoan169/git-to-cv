package org.example.backend.model.dto.internal;

import org.example.backend.model.enums.FileCategory;
import org.example.backend.model.enums.FileDiffStatus;

public record ChangedFileInventoryItem(
		String filename,
		String status,
		FileCategory category,
		FileDiffStatus diffStatus,
		int additions,
		int deletions,
		int changes,
		int originalPatchChars,
		int retainedPatchChars,
		int estimatedTokens,
		boolean cappedByFileLimit,
		boolean truncatedByBudget
) {
}
