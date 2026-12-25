package org.example.backend.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.example.backend.TestcontainersConfig;
import org.example.backend.model.entities.CommitEntity;
import org.example.backend.model.entities.RepositoryEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfig.class)
class CommitPersistenceIntegrationTest {

	@Autowired
	private RepositoryJpaRepository repositoryJpaRepository;

	@Autowired
	private CommitJpaRepository commitJpaRepository;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private TransactionTemplate transactionTemplate;

	@BeforeEach
	void cleanTables() {
		jdbcTemplate.execute("DELETE FROM commits");
		jdbcTemplate.execute("DELETE FROM repositories");
	}

	@Test
	void flywayCreatesOnlyRepositoriesAndCommitsTables() {
		List<String> tables = jdbcTemplate.queryForList(
				"SELECT table_name FROM information_schema.tables "
						+ "WHERE table_schema = DATABASE() AND table_name <> 'flyway_schema_history' "
						+ "ORDER BY table_name",
				String.class
		);

		assertThat(tables).containsExactly("commits", "repositories");
	}

	@Test
	void repositoryUpsertPreservesInternalIdAcrossRenameAndEnforcesUniqueness() {
		Instant t1 = Instant.parse("2026-12-20T08:00:00.123456Z");
		Instant t2 = Instant.parse("2026-12-21T09:00:00.654321Z");

		transactionTemplate.executeWithoutResult(status -> repositoryJpaRepository.upsertRepository(
				1296269L, "octocat", "old-name", "octocat/old-name", "main",
				"https://github.com/octocat/old-name", "desc v1", "Java",
				false, false, t1, t1, t1
		));
		RepositoryEntity first = repositoryJpaRepository.findByGithubRepoId(1296269L).orElseThrow();

		transactionTemplate.executeWithoutResult(status -> repositoryJpaRepository.upsertRepository(
				1296269L, "octocat", "new-name", "octocat/new-name", "develop",
				"https://github.com/octocat/new-name", "desc v2", "Kotlin",
				true, true, t2, t2, t2
		));
		RepositoryEntity renamed = repositoryJpaRepository.findByGithubRepoId(1296269L).orElseThrow();

		assertThat(repositoryJpaRepository.count()).isEqualTo(1);
		assertThat(renamed.getId()).isEqualTo(first.getId());
		assertThat(renamed.getName()).isEqualTo("new-name");
		assertThat(renamed.getDefaultBranch()).isEqualTo("develop");
		assertThat(renamed.isFork()).isTrue();
		assertThat(renamed.isArchived()).isTrue();
		assertThat(renamed.getLastScannedAt()).isEqualTo(t2);

		RepositoryEntity duplicate = new RepositoryEntity();
		duplicate.setGithubRepoId(1296269L);
		duplicate.setOwner("octocat");
		duplicate.setName("dup");
		duplicate.setCreatedAt(t2);
		duplicate.setUpdatedAt(t2);
		assertThatThrownBy(() -> repositoryJpaRepository.saveAndFlush(duplicate))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void commitsPreserveMediumTextMicrosecondPrecisionUniquenessAndForeignKey() {
		Instant now = Instant.parse("2026-12-20T08:15:30.123456Z");
		RepositoryEntity repo = upsertRepo(42L, "octocat", "Hello-World", now);

		String longName = "N".repeat(70_000);
		String longEmail = "e".repeat(70_000) + "@example.com";
		String longMessage = "Line 1\n  Line 2\n" + "M".repeat(70_000);
		String sha = "a".repeat(40);

		transactionTemplate.executeWithoutResult(status -> commitJpaRepository.upsertCommit(
				repo.getId(), sha, "octocat", longName, longEmail,
				now, longMessage, 2, true, now
		));
		// Re-upsert same (repository_id, sha) must be idempotent and keep original row.
		transactionTemplate.executeWithoutResult(status -> commitJpaRepository.upsertCommit(
				repo.getId(), sha, "other", "Other", "other@example.com",
				now.plusSeconds(60), "Overwritten", 1, false, now.plusSeconds(60)
		));

		assertThat(commitJpaRepository.count()).isEqualTo(1);
		CommitEntity saved = commitJpaRepository.findByRepositoryIdAndSha(repo.getId(), sha).orElseThrow();
		assertThat(saved.getAuthorName()).isEqualTo(longName);
		assertThat(saved.getAuthorEmail()).isEqualTo(longEmail);
		assertThat(saved.getMessage()).isEqualTo(longMessage);
		assertThat(saved.getCommittedAt()).isEqualTo(now);
		assertThat(saved.getParentCount()).isEqualTo(2);
		assertThat(saved.isSkipped()).isTrue();

		// Force-push preservation: inserting new SHA keeps previous row intact.
		String sha2 = "b".repeat(40);
		transactionTemplate.executeWithoutResult(status -> commitJpaRepository.upsertCommit(
				repo.getId(), sha2, null, "Jane", "jane@example.com",
				now.plusSeconds(10), "New head", 1, false, now.plusSeconds(10)
		));
		assertThat(commitJpaRepository.findByRepositoryIdOrderByCommittedAtDesc(repo.getId()))
				.extracting(CommitEntity::getSha)
				.containsExactly(sha2, sha);

		// Unique constraint on (repository_id, sha) for direct JPA inserts.
		CommitEntity dupCommit = new CommitEntity();
		dupCommit.setRepository(repo);
		dupCommit.setSha(sha);
		dupCommit.setParentCount(1);
		dupCommit.setSkipped(false);
		dupCommit.setCreatedAt(now);
		assertThatThrownBy(() -> commitJpaRepository.saveAndFlush(dupCommit))
				.isInstanceOf(DataIntegrityViolationException.class);

		// Foreign key enforcement on commits.repository_id.
		assertThatThrownBy(() -> jdbcTemplate.update(
				"INSERT INTO commits (repository_id, sha, parent_count, is_skipped, created_at) "
						+ "VALUES (?, ?, 1, FALSE, CURRENT_TIMESTAMP(6))",
				999_999L, "c".repeat(40)
		)).isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void concurrentUpsertsSucceedWithoutDuplicateKeyErrors() throws Exception {
		Instant now = Instant.parse("2026-12-20T10:00:00.000001Z");
		int threads = 6;
		CountDownLatch start = new CountDownLatch(1);
		List<Future<?>> futures = new ArrayList<>();

		try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
			for (int i = 0; i < threads; i++) {
				futures.add(executor.submit(() -> {
					start.await();
					RepositoryEntity repo = upsertRepo(777L, "octocat", "concurrent", now);
					transactionTemplate.executeWithoutResult(status -> commitJpaRepository.upsertCommit(
							repo.getId(), "d".repeat(40), "octocat", "Octo", "o@e.com",
							now, "Initial commit", 0, false, now
					));
					return null;
				}));
			}
			start.countDown();
			for (Future<?> future : futures) {
				future.get();
			}
		}

		assertThat(repositoryJpaRepository.count()).isEqualTo(1);
		assertThat(commitJpaRepository.count()).isEqualTo(1);
	}

	private RepositoryEntity upsertRepo(long githubRepoId, String owner, String name, Instant now) {
		return transactionTemplate.execute(status -> {
			repositoryJpaRepository.upsertRepository(
					githubRepoId, owner, name, owner + "/" + name, "main",
					"https://github.com/" + owner + "/" + name, "desc", "Java",
					false, false, now, now, now
			);
			return repositoryJpaRepository.findByGithubRepoId(githubRepoId).orElseThrow();
		});
	}
}
