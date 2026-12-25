package org.example.backend.service.impl;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.example.backend.config.DiffProperties;
import org.example.backend.exception.GitHubApiException;
import org.example.backend.model.dto.internal.BudgetedCommitDiff;
import org.example.backend.model.dto.internal.BudgetedFileDiff;
import org.example.backend.model.dto.internal.ChangedFileInventoryItem;
import org.example.backend.model.dto.internal.DiffCoverage;
import org.example.backend.model.enums.FileCategory;
import org.example.backend.model.enums.FileDiffStatus;
import org.example.backend.service.GitHubClient.GitHubCommitDetailResponse;
import org.example.backend.service.GitHubClient.GitHubCommitFile;
import org.example.backend.service.GitHubClient.GitHubCommitStats;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DiffBudgetingServiceImplTest {

	private static final String SHA = "7fd1a60b01f91b314f59955a4e4d4e80d8edf11d";
	private static final String OTHER_SHA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

	private final DiffBudgetingServiceImpl service =
			new DiffBudgetingServiceImpl(new DiffProperties(4000, 12000));

	@Test
	void rejectsNullCommitDetailWith502UpstreamError() {
		assertUpstreamError(() -> service.budgetCommitDiff(SHA, null));
	}

	@ParameterizedTest
	@MethodSource("invalidPayloads")
	void rejectsInvalidShaAndMalformedPayloadsWith502UpstreamError(
			String requestedSha,
			GitHubCommitDetailResponse detail
	) {
		assertUpstreamError(() -> service.budgetCommitDiff(requestedSha, detail));
	}

	private static Stream<Arguments> invalidPayloads() {
		GitHubCommitStats validStats = new GitHubCommitStats(1, 1, 0);
		GitHubCommitFile validFile = new GitHubCommitFile("src/App.java", "modified", 1, 0, 1, "+x");
		List<GitHubCommitFile> oneFile = List.of(validFile);

		List<GitHubCommitFile> listWithNull = new ArrayList<>();
		listWithNull.add(null);

		return Stream.of(
				Arguments.of(null, new GitHubCommitDetailResponse(SHA, validStats, oneFile)),
				Arguments.of("short", new GitHubCommitDetailResponse(SHA, validStats, oneFile)),
				Arguments.of("z".repeat(40), new GitHubCommitDetailResponse(SHA, validStats, oneFile)),
				Arguments.of(SHA, new GitHubCommitDetailResponse(null, validStats, oneFile)),
				Arguments.of(SHA, new GitHubCommitDetailResponse("g".repeat(40), validStats, oneFile)),
				Arguments.of(SHA, new GitHubCommitDetailResponse("a".repeat(39), validStats, oneFile)),
				Arguments.of(SHA, new GitHubCommitDetailResponse("a".repeat(41), validStats, oneFile)),
				Arguments.of(SHA, new GitHubCommitDetailResponse(OTHER_SHA, validStats, oneFile)),
				Arguments.of(SHA, new GitHubCommitDetailResponse(SHA, null, oneFile)),
				Arguments.of(SHA, new GitHubCommitDetailResponse(SHA, new GitHubCommitStats(-1, 0, 0), oneFile)),
				Arguments.of(SHA, new GitHubCommitDetailResponse(SHA, new GitHubCommitStats(1, -1, 0), oneFile)),
				Arguments.of(SHA, new GitHubCommitDetailResponse(SHA, new GitHubCommitStats(1, 0, -1), oneFile)),
				Arguments.of(SHA, new GitHubCommitDetailResponse(SHA, new GitHubCommitStats(null, 0, 0), oneFile)),
				Arguments.of(SHA, new GitHubCommitDetailResponse(SHA, validStats, null)),
				Arguments.of(SHA, new GitHubCommitDetailResponse(SHA, validStats, listWithNull)),
				Arguments.of(SHA, new GitHubCommitDetailResponse(SHA, validStats,
						List.of(new GitHubCommitFile("   ", "modified", 1, 0, 1, "+x")))),
				Arguments.of(SHA, new GitHubCommitDetailResponse(SHA, validStats,
						List.of(new GitHubCommitFile("src/App.java", "modified", -1, 0, 1, "+x")))),
				Arguments.of(SHA, new GitHubCommitDetailResponse(SHA, validStats,
						List.of(new GitHubCommitFile("src/App.java", "modified", 1, null, 1, "+x")))),
				Arguments.of(SHA, new GitHubCommitDetailResponse(SHA, validStats,
						List.of(new GitHubCommitFile("src/App.java", "modified", 1, 0, -1, "+x"))))
		);
	}

	@Test
	void acceptsCaseInsensitiveShaMatchAndEmptyFilesList() {
		GitHubCommitDetailResponse detail = new GitHubCommitDetailResponse(
				SHA.toUpperCase(),
				new GitHubCommitStats(0, 0, 0),
				List.of()
		);

		BudgetedCommitDiff result = service.budgetCommitDiff(SHA, detail);

		assertThat(result.sha()).isEqualTo(SHA.toUpperCase());
		assertThat(result.retainedFiles()).isEmpty();
		assertThat(result.fileInventory()).isEmpty();
		assertThat(result.coverage().summaryLabel()).isEqualTo("0 of 0 files analyzed");
		assertThat(result.coverage().fileListPossiblyTruncated()).isFalse();
		assertThat(result.coverage().statsMismatchDetected()).isFalse();
	}

	@ParameterizedTest
	@CsvSource({
			"0, 0",
			"1, 1",
			"4, 1",
			"5, 2",
			"4000, 1000"
	})
	void estimateTokensUsesCeilDivisionByFour(int chars, int expectedTokens) {
		assertThat(DiffBudgetingServiceImpl.estimateTokens(chars)).isEqualTo(expectedTokens);
	}

	@Test
	void ordersFullInventoryAndRetainedFilesDeterministicallyAndPreservesOriginalFilenames() {
		GitHubCommitDetailResponse detail = new GitHubCommitDetailResponse(
				SHA,
				new GitHubCommitStats(35, 30, 5),
				List.of(
						new GitHubCommitFile("docs/notes.md", "modified", 2, 0, 2, "+note"),
						new GitHubCommitFile("src/test/java/BTest.java", "added", 5, 0, 5, "+testB"),
						new GitHubCommitFile("frontend\\node_modules\\pkg\\index.js", "added", 5, 0, 5, "excluded-patch"),
						new GitHubCommitFile("src/main/java/Z.java", "modified", 5, 0, 5, "+z"),
						new GitHubCommitFile("assets/logo.png", "added", 3, 0, 3, null),
						new GitHubCommitFile("src/main/java/A.java", "", 5, 5, 10, ""),
						new GitHubCommitFile("backend/build.gradle", "modified", 5, 0, 5, "+dep")
				)
		);

		BudgetedCommitDiff result = service.budgetCommitDiff(SHA, detail);

		assertThat(result.fileInventory())
				.extracting(ChangedFileInventoryItem::filename)
				.containsExactly(
						"backend/build.gradle",
						"frontend\\node_modules\\pkg\\index.js",
						"src/main/java/A.java",
						"src/main/java/Z.java",
						"src/test/java/BTest.java",
						"assets/logo.png",
						"docs/notes.md"
				);
		assertThat(result.retainedFiles())
				.extracting(BudgetedFileDiff::filename)
				.containsExactly(
						"backend/build.gradle",
						"src/main/java/Z.java",
						"src/test/java/BTest.java",
						"docs/notes.md"
				);

		ChangedFileInventoryItem excludedItem = result.fileInventory().get(1);
		assertThat(excludedItem.category()).isEqualTo(FileCategory.SOURCE);
		assertThat(excludedItem.diffStatus()).isEqualTo(FileDiffStatus.EXCLUDED);
		assertThat(excludedItem.originalPatchChars()).isEqualTo("excluded-patch".length());
		assertThat(excludedItem.retainedPatchChars()).isZero();
		assertThat(excludedItem.estimatedTokens()).isZero();

		ChangedFileInventoryItem emptyPatchItem = result.fileInventory().get(2);
		assertThat(emptyPatchItem.diffStatus()).isEqualTo(FileDiffStatus.MISSING_PATCH);
		assertThat(emptyPatchItem.status()).isEqualTo("unknown");
		assertThat(emptyPatchItem.originalPatchChars()).isZero();
		assertThat(emptyPatchItem.retainedPatchChars()).isZero();

		ChangedFileInventoryItem nullPatchExcluded = result.fileInventory().get(5);
		assertThat(nullPatchExcluded.diffStatus()).isEqualTo(FileDiffStatus.EXCLUDED);
		assertThat(nullPatchExcluded.originalPatchChars()).isZero();
		assertThat(nullPatchExcluded.retainedPatchChars()).isZero();

		DiffCoverage coverage = result.coverage();
		assertThat(coverage.totalChangedFiles()).isEqualTo(7);
		assertThat(coverage.retainedFileCount()).isEqualTo(4);
		assertThat(coverage.fullFileCount()).isEqualTo(4);
		assertThat(coverage.excludedFileCount()).isEqualTo(2);
		assertThat(coverage.missingPatchFileCount()).isEqualTo(1);
		assertThat(coverage.summaryLabel()).isEqualTo("4 of 7 files analyzed");
		assertInvariants(result);
	}

	@Test
	void capsIndividualFileAt4000CharsAndRecordsMetadata() {
		String largePatch = "a".repeat(4500);
		GitHubCommitDetailResponse detail = new GitHubCommitDetailResponse(
				SHA,
				new GitHubCommitStats(10, 10, 0),
				List.of(new GitHubCommitFile("src/Large.java", "modified", 10, 0, 10, largePatch))
		);

		BudgetedCommitDiff result = service.budgetCommitDiff(SHA, detail);

		assertThat(result.retainedFiles()).hasSize(1);
		BudgetedFileDiff retained = result.retainedFiles().get(0);
		assertThat(retained.diffStatus()).isEqualTo(FileDiffStatus.CAPPED);
		assertThat(retained.cappedByFileLimit()).isTrue();
		assertThat(retained.truncatedByBudget()).isFalse();
		assertThat(retained.originalPatchChars()).isEqualTo(4500);
		assertThat(retained.retainedPatchChars()).isEqualTo(4000);
		assertThat(retained.retainedPatch()).isEqualTo(largePatch.substring(0, 4000));
		assertThat(retained.estimatedTokens()).isEqualTo(1000);
		assertThat(result.coverage().cappedFileCount()).isEqualTo(1);
		assertThat(result.coverage().truncatedByBudgetFileCount()).isZero();
		assertInvariants(result);
	}

	@Test
	void truncatesFileToRemainingBudgetPreservesDualFlagsAndOmitsSubsequentFiles() {
		// Use a smaller custom budget to keep the fixture compact while exercising both caps cleanly.
		DiffBudgetingServiceImpl smallBudgetService =
				new DiffBudgetingServiceImpl(new DiffProperties(4000, 1500));

		GitHubCommitDetailResponse detail = new GitHubCommitDetailResponse(
				SHA,
				new GitHubCommitStats(3, 3, 0),
				List.of(
						new GitHubCommitFile("src/A.java", "modified", 1, 0, 1, "a".repeat(4000)), // 1000 tokens -> 500 left
						new GitHubCommitFile("src/B.java", "modified", 1, 0, 1, "b".repeat(4500)), // >4000 and >2000 -> both flags
						new GitHubCommitFile("src/C.java", "modified", 1, 0, 1, "c".repeat(100))   // omitted
				)
		);

		BudgetedCommitDiff result = smallBudgetService.budgetCommitDiff(SHA, detail);

		assertThat(result.retainedFiles()).hasSize(2);
		BudgetedFileDiff truncated = result.retainedFiles().get(1);
		assertThat(truncated.filename()).isEqualTo("src/B.java");
		assertThat(truncated.diffStatus()).isEqualTo(FileDiffStatus.TRUNCATED_BY_BUDGET);
		assertThat(truncated.cappedByFileLimit()).isTrue();
		assertThat(truncated.truncatedByBudget()).isTrue();
		assertThat(truncated.originalPatchChars()).isEqualTo(4500);
		assertThat(truncated.retainedPatchChars()).isEqualTo(2000);
		assertThat(truncated.retainedPatch()).isEqualTo("b".repeat(2000));
		assertThat(truncated.estimatedTokens()).isEqualTo(500);

		ChangedFileInventoryItem omitted = result.fileInventory().get(2);
		assertThat(omitted.filename()).isEqualTo("src/C.java");
		assertThat(omitted.diffStatus()).isEqualTo(FileDiffStatus.OMITTED_BY_BUDGET);
		assertThat(omitted.retainedPatchChars()).isZero();
		assertThat(omitted.estimatedTokens()).isZero();

		DiffCoverage coverage = result.coverage();
		assertThat(coverage.estimatedInputTokensUsed()).isEqualTo(1500);
		assertThat(coverage.fullFileCount()).isEqualTo(1);
		assertThat(coverage.cappedFileCount()).isZero();
		assertThat(coverage.truncatedByBudgetFileCount()).isEqualTo(1);
		assertThat(coverage.omittedByBudgetFileCount()).isEqualTo(1);
		assertThat(coverage.summaryLabel()).isEqualTo("2 of 3 files analyzed");
		assertInvariants(result);
	}

	@Test
	void enforcesDefault12000TokenBudgetAcrossManyFiles() {
		List<GitHubCommitFile> files = new ArrayList<>();
		for (int i = 0; i < 13; i++) {
			files.add(new GitHubCommitFile(String.format("src/F%02d.java", i), "modified", 1, 0, 1, "x".repeat(4000)));
		}
		GitHubCommitDetailResponse detail = new GitHubCommitDetailResponse(
				SHA,
				new GitHubCommitStats(13, 13, 0),
				files
		);

		BudgetedCommitDiff result = service.budgetCommitDiff(SHA, detail);

		assertThat(result.coverage().maxCharsPerFile()).isEqualTo(4000);
		assertThat(result.coverage().maxInputTokens()).isEqualTo(12000);
		assertThat(result.coverage().estimatedInputTokensUsed()).isEqualTo(12000);
		assertThat(result.coverage().retainedFileCount()).isEqualTo(12);
		assertThat(result.coverage().omittedByBudgetFileCount()).isEqualTo(1);
		assertThat(result.coverage().summaryLabel()).isEqualTo("12 of 13 files analyzed");
		assertInvariants(result);
	}

	@Test
	void detects300FileApiLimitAndStatsMismatchWithoutThrowing() {
		List<GitHubCommitFile> threeHundredFiles = new ArrayList<>(300);
		for (int i = 0; i < 300; i++) {
			threeHundredFiles.add(new GitHubCommitFile(
					String.format("src/File%03d.java", i), "modified", 1, 0, 1, "+x"));
		}

		BudgetedCommitDiff threeHundredResult = service.budgetCommitDiff(
				SHA,
				new GitHubCommitDetailResponse(SHA, new GitHubCommitStats(300, 300, 0), threeHundredFiles)
		);
		assertThat(threeHundredResult.coverage().fileListPossiblyTruncated()).isTrue();
		assertThat(threeHundredResult.coverage().statsMismatchDetected()).isFalse();

		BudgetedCommitDiff mismatchResult = service.budgetCommitDiff(
				SHA,
				new GitHubCommitDetailResponse(
						SHA,
						new GitHubCommitStats(10, 8, 2),
						List.of(new GitHubCommitFile("src/Only.java", "modified", 1, 0, 1, "+x"))
				)
		);
		assertThat(mismatchResult.coverage().fileListPossiblyTruncated()).isFalse();
		assertThat(mismatchResult.coverage().statsMismatchDetected()).isTrue();
	}

	private static void assertInvariants(BudgetedCommitDiff result) {
		DiffCoverage c = result.coverage();
		assertThat(result.fileInventory()).hasSize(c.totalChangedFiles());
		assertThat(c.retainedFileCount() + c.omittedByBudgetFileCount()
				+ c.excludedFileCount() + c.missingPatchFileCount()).isEqualTo(c.totalChangedFiles());
		assertThat(c.fullFileCount() + c.cappedFileCount() + c.truncatedByBudgetFileCount())
				.isEqualTo(c.retainedFileCount());
		assertThat(c.estimatedInputTokensUsed()).isLessThanOrEqualTo(c.maxInputTokens());
		assertThat(c.summaryLabel()).isEqualTo(c.retainedFileCount() + " of " + c.totalChangedFiles() + " files analyzed");
		for (BudgetedFileDiff f : result.retainedFiles()) {
			assertThat(f.retainedPatch()).isNotEmpty();
			assertThat(f.retainedPatchChars()).isLessThanOrEqualTo(c.maxCharsPerFile());
			assertThat(f.retainedPatchChars()).isLessThanOrEqualTo(f.originalPatchChars());
		}
	}

	private static void assertUpstreamError(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
		assertThatThrownBy(action)
				.isInstanceOf(GitHubApiException.class)
				.satisfies(ex -> {
					GitHubApiException apiEx = (GitHubApiException) ex;
					assertThat(apiEx.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
					assertThat(apiEx.getCode()).isEqualTo(GitHubApiException.GITHUB_UPSTREAM_ERROR);
					assertThat(apiEx.getMessage()).isEqualTo("GitHub API returned an invalid response");
				});
	}
}
