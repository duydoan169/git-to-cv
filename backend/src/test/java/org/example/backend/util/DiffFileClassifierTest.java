package org.example.backend.util;

import org.example.backend.model.enums.FileCategory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class DiffFileClassifierTest {

	@ParameterizedTest
	@ValueSource(strings = {
			"package-lock.json",
			"frontend/yarn.lock",
			"pnpm-lock.yaml",
			"gradle.lockfile",
			"frontend/node_modules/react/index.js",
			"vendor/lib/helper.php",
			"backend/target/classes/App.class",
			"frontend/dist/bundle.js",
			"generated/ApiClient.java",
			"static/app.min.js",
			"static/app.css.map",
			"proto/user.pb.go",
			"assets/logo.png",
			"docs/report.pdf",
			"fonts/inter.woff2",
			"libs/app.jar",
			"data/export.xlsx",
			"data/local.sqlite3"
	})
	void excludesLockfilesVendorGeneratedAndBinaryFiles(String path) {
		String normalized = DiffFileClassifier.normalizePath(path);
		assertThat(DiffFileClassifier.isExcluded(normalized)).isTrue();
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"src/main/java/LockService.java",
			"src/main/java/com/app/VendorClient.java",
			"src/main/resources/application.yaml",
			"src/main/java/com/app/GeneratedReportService.java",
			"src/test/java/UserServiceTest.java",
			"docs/architecture.md",
			"backend/build.gradle"
	})
	void doesNotFalselyExcludeOrdinaryFiles(String path) {
		String normalized = DiffFileClassifier.normalizePath(path);
		assertThat(DiffFileClassifier.isExcluded(normalized)).isFalse();
	}

	@ParameterizedTest
	@CsvSource({
			"backend/src/main/resources/db/migration/V1__init.sql, MIGRATION_OR_CONFIG",
			"sql/R__seed_data.sql, MIGRATION_OR_CONFIG",
			"backend/pom.xml, MIGRATION_OR_CONFIG",
			"backend/build.gradle, MIGRATION_OR_CONFIG",
			"frontend/package.json, MIGRATION_OR_CONFIG",
			"Dockerfile, MIGRATION_OR_CONFIG",
			"docker-compose.yml, MIGRATION_OR_CONFIG",
			".github/workflows/ci.yml, MIGRATION_OR_CONFIG",
			"backend/src/main/resources/application.yaml, MIGRATION_OR_CONFIG",
			"backend/src/main/resources/application-prod.properties, MIGRATION_OR_CONFIG",
			"src/test/java/UserServiceTest.java, TEST",
			"src/test/resources/application-test.yaml, TEST",
			"frontend/src/__tests__/App.tsx, TEST",
			"frontend/tests/helpers.ts, TEST",
			"backend/src/main/java/CommitPersistenceIT.java, TEST",
			"frontend/src/components/Button.test.tsx, TEST",
			"frontend/src/components/Button.spec.js, TEST",
			"src/main/java/com/app/test/Helper.java, SOURCE",
			"db/queries/report.sql, SOURCE",
			"src/main/java/App.java, SOURCE",
			"frontend/src/App.tsx, SOURCE",
			"README.md, OTHER",
			"docs/sample.json, OTHER",
			"docs/config.xml, OTHER"
	})
	void classifiesFilesIntoExpectedCategories(String path, FileCategory expected) {
		String normalized = DiffFileClassifier.normalizePath(path);
		assertThat(DiffFileClassifier.classify(normalized)).isEqualTo(expected);
	}

	@Test
	void normalizesWindowsSeparatorsForExclusionAndClassification() {
		String normalized = DiffFileClassifier.normalizePath("backend\\src\\test\\java\\OrderServiceTest.java");
		assertThat(normalized).isEqualTo("backend/src/test/java/OrderServiceTest.java");
		assertThat(DiffFileClassifier.isExcluded(normalized)).isFalse();
		assertThat(DiffFileClassifier.classify(normalized)).isEqualTo(FileCategory.TEST);

		String excludedNormalized = DiffFileClassifier.normalizePath("frontend\\node_modules\\pkg\\index.js");
		assertThat(DiffFileClassifier.isExcluded(excludedNormalized)).isTrue();
		assertThat(DiffFileClassifier.classify(excludedNormalized)).isEqualTo(FileCategory.SOURCE);
	}
}
