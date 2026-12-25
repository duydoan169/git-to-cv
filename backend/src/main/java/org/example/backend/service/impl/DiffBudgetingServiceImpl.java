package org.example.backend.service.impl;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import org.example.backend.config.DiffProperties;
import org.example.backend.exception.GitHubApiException;
import org.example.backend.model.dto.internal.BudgetedCommitDiff;
import org.example.backend.model.dto.internal.BudgetedFileDiff;
import org.example.backend.model.dto.internal.ChangedFileInventoryItem;
import org.example.backend.model.dto.internal.DiffCoverage;
import org.example.backend.model.enums.FileCategory;
import org.example.backend.model.enums.FileDiffStatus;
import org.example.backend.service.DiffBudgetingService;
import org.example.backend.service.GitHubClient.GitHubCommitDetailResponse;
import org.example.backend.service.GitHubClient.GitHubCommitFile;
import org.example.backend.service.GitHubClient.GitHubCommitStats;
import org.example.backend.util.DiffFileClassifier;
import org.springframework.stereotype.Service;

@Service
public class DiffBudgetingServiceImpl implements DiffBudgetingService {

	private static final String INVALID_RESPONSE_MESSAGE = "GitHub API returned an invalid response";
	private static final String UNKNOWN_STATUS = "unknown";
	private static final int GITHUB_FILES_LIMIT = 300;
	private static final Pattern SHA_PATTERN = Pattern.compile("^[0-9a-fA-F]{40}$");

	private static final Comparator<FileEntry> ENTRY_COMPARATOR = Comparator
			.comparing(FileEntry::category)
			.thenComparing(FileEntry::normalizedPath);

	private final DiffProperties diffProperties;

	public DiffBudgetingServiceImpl(DiffProperties diffProperties) {
		this.diffProperties = diffProperties;
	}

	@Override
	public BudgetedCommitDiff budgetCommitDiff(String requestedSha, GitHubCommitDetailResponse commitDetail) {
		validateCommitDetail(requestedSha, commitDetail);

		GitHubCommitStats stats = commitDetail.stats();
		List<GitHubCommitFile> rawFiles = commitDetail.files();

		List<FileEntry> entries = new ArrayList<>(rawFiles.size());
		long sumAdditions = 0L;
		long sumDeletions = 0L;
		long sumChanges = 0L;

		for (GitHubCommitFile file : rawFiles) {
			sumAdditions += file.additions();
			sumDeletions += file.deletions();
			sumChanges += file.changes();

			String normalizedPath = DiffFileClassifier.normalizePath(file.filename());
			boolean excluded = DiffFileClassifier.isExcluded(normalizedPath);
			FileCategory category = DiffFileClassifier.classify(normalizedPath);
			String status = normalizeStatus(file.status());
			String patch = file.patch();
			int originalPatchChars = (patch == null || patch.isEmpty()) ? 0 : patch.length();

			entries.add(new FileEntry(file, normalizedPath, status, category, excluded, patch, originalPatchChars));
		}

		entries.sort(ENTRY_COMPARATOR);

		int perFileLimit = diffProperties.maxCharsPerFile();
		int maxInputTokens = diffProperties.maxInputTokens();
		int remainingTokens = maxInputTokens;
		int usedTokens = 0;

		int fullFileCount = 0;
		int cappedFileCount = 0;
		int truncatedByBudgetFileCount = 0;
		int omittedByBudgetFileCount = 0;
		int excludedFileCount = 0;
		int missingPatchFileCount = 0;

		List<BudgetedFileDiff> retainedFiles = new ArrayList<>();
		List<ChangedFileInventoryItem> fileInventory = new ArrayList<>(entries.size());

		for (FileEntry entry : entries) {
			GitHubCommitFile file = entry.file();

			if (entry.excluded()) {
				excludedFileCount++;
				fileInventory.add(new ChangedFileInventoryItem(
						file.filename(),
						entry.status(),
						entry.category(),
						FileDiffStatus.EXCLUDED,
						file.additions(),
						file.deletions(),
						file.changes(),
						entry.originalPatchChars(),
						0,
						0,
						false,
						false
				));
				continue;
			}

			if (entry.originalPatchChars() == 0) {
				missingPatchFileCount++;
				fileInventory.add(new ChangedFileInventoryItem(
						file.filename(),
						entry.status(),
						entry.category(),
						FileDiffStatus.MISSING_PATCH,
						file.additions(),
						file.deletions(),
						file.changes(),
						0,
						0,
						0,
						false,
						false
				));
				continue;
			}

			if (remainingTokens <= 0) {
				omittedByBudgetFileCount++;
				fileInventory.add(new ChangedFileInventoryItem(
						file.filename(),
						entry.status(),
						entry.category(),
						FileDiffStatus.OMITTED_BY_BUDGET,
						file.additions(),
						file.deletions(),
						file.changes(),
						entry.originalPatchChars(),
						0,
						0,
						false,
						false
				));
				continue;
			}

			int originalChars = entry.originalPatchChars();
			boolean cappedByFileLimit = originalChars > perFileLimit;
			int cappedLength = Math.min(originalChars, perFileLimit);
			long budgetCharLimit = remainingTokens * 4L;
			boolean truncatedByBudget = cappedLength > budgetCharLimit;
			int retainedLength = (int) Math.min(cappedLength, budgetCharLimit);

			String retainedPatch = entry.patch().substring(0, retainedLength);
			int fileTokens = estimateTokens(retainedLength);

			FileDiffStatus diffStatus;
			if (truncatedByBudget) {
				diffStatus = FileDiffStatus.TRUNCATED_BY_BUDGET;
				truncatedByBudgetFileCount++;
			} else if (cappedByFileLimit) {
				diffStatus = FileDiffStatus.CAPPED;
				cappedFileCount++;
			} else {
				diffStatus = FileDiffStatus.FULL;
				fullFileCount++;
			}

			remainingTokens -= fileTokens;
			usedTokens += fileTokens;

			retainedFiles.add(new BudgetedFileDiff(
					file.filename(),
					entry.status(),
					entry.category(),
					diffStatus,
					file.additions(),
					file.deletions(),
					file.changes(),
					retainedPatch,
					originalChars,
					retainedLength,
					fileTokens,
					cappedByFileLimit,
					truncatedByBudget
			));
			fileInventory.add(new ChangedFileInventoryItem(
					file.filename(),
					entry.status(),
					entry.category(),
					diffStatus,
					file.additions(),
					file.deletions(),
					file.changes(),
					originalChars,
					retainedLength,
					fileTokens,
					cappedByFileLimit,
					truncatedByBudget
			));
		}

		int totalChangedFiles = rawFiles.size();
		int retainedFileCount = retainedFiles.size();
		boolean fileListPossiblyTruncated = totalChangedFiles >= GITHUB_FILES_LIMIT;
		boolean statsMismatchDetected = sumAdditions != stats.additions()
				|| sumDeletions != stats.deletions()
				|| sumChanges != stats.total();
		String summaryLabel = retainedFileCount + " of " + totalChangedFiles + " files analyzed";

		DiffCoverage coverage = new DiffCoverage(
				totalChangedFiles,
				retainedFileCount,
				fullFileCount,
				cappedFileCount,
				truncatedByBudgetFileCount,
				omittedByBudgetFileCount,
				excludedFileCount,
				missingPatchFileCount,
				perFileLimit,
				maxInputTokens,
				usedTokens,
				fileListPossiblyTruncated,
				statsMismatchDetected,
				summaryLabel
		);

		return new BudgetedCommitDiff(
				commitDetail.sha(),
				stats.additions(),
				stats.deletions(),
				stats.total(),
				List.copyOf(retainedFiles),
				List.copyOf(fileInventory),
				coverage
		);
	}

	static int estimateTokens(int characterCount) {
		if (characterCount <= 0) {
			return 0;
		}
		return (int) Math.ceil(characterCount / 4.0);
	}

	private static void validateCommitDetail(String requestedSha, GitHubCommitDetailResponse commitDetail) {
		if (commitDetail == null
				|| !isValidSha(requestedSha)
				|| !isValidSha(commitDetail.sha())
				|| !requestedSha.equalsIgnoreCase(commitDetail.sha())) {
			throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE);
		}

		GitHubCommitStats stats = commitDetail.stats();
		if (stats == null
				|| isNullOrNegative(stats.total())
				|| isNullOrNegative(stats.additions())
				|| isNullOrNegative(stats.deletions())) {
			throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE);
		}

		List<GitHubCommitFile> files = commitDetail.files();
		if (files == null) {
			throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE);
		}

		for (GitHubCommitFile file : files) {
			if (file == null
					|| file.filename() == null || file.filename().isBlank()
					|| isNullOrNegative(file.additions())
					|| isNullOrNegative(file.deletions())
					|| isNullOrNegative(file.changes())) {
				throw GitHubApiException.upstreamError(INVALID_RESPONSE_MESSAGE);
			}
		}
	}

	private static boolean isValidSha(String sha) {
		return sha != null && SHA_PATTERN.matcher(sha).matches();
	}

	private static boolean isNullOrNegative(Integer value) {
		return value == null || value < 0;
	}

	private static String normalizeStatus(String status) {
		return (status == null || status.isBlank()) ? UNKNOWN_STATUS : status;
	}

	private record FileEntry(
			GitHubCommitFile file,
			String normalizedPath,
			String status,
			FileCategory category,
			boolean excluded,
			String patch,
			int originalPatchChars
	) {
	}
}
