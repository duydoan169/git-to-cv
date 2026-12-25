package org.example.backend.model.dto.internal;

public record DiffCoverage(
		int totalChangedFiles,
		int retainedFileCount,
		int fullFileCount,
		int cappedFileCount,
		int truncatedByBudgetFileCount,
		int omittedByBudgetFileCount,
		int excludedFileCount,
		int missingPatchFileCount,
		int maxCharsPerFile,
		int maxInputTokens,
		int estimatedInputTokensUsed,
		boolean fileListPossiblyTruncated,
		boolean statsMismatchDetected,
		String summaryLabel
) {
}
