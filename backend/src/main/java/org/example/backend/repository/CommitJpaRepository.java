package org.example.backend.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.example.backend.model.entities.CommitEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CommitJpaRepository extends JpaRepository<CommitEntity, Long> {

	Optional<CommitEntity> findByRepositoryIdAndSha(Long repositoryId, String sha);

	List<CommitEntity> findByRepositoryIdOrderByCommittedAtDesc(Long repositoryId);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query(value = """
			INSERT INTO commits (
			    repository_id, sha, author_login, author_name, author_email,
			    committed_at, message, parent_count, is_skipped, created_at
			) VALUES (
			    :repositoryId, :sha, :authorLogin, :authorName, :authorEmail,
			    :committedAt, :message, :parentCount, :isSkipped, :createdAt
			)
			ON DUPLICATE KEY UPDATE sha = commits.sha
			""", nativeQuery = true)
	void upsertCommit(
			@Param("repositoryId") Long repositoryId,
			@Param("sha") String sha,
			@Param("authorLogin") String authorLogin,
			@Param("authorName") String authorName,
			@Param("authorEmail") String authorEmail,
			@Param("committedAt") Instant committedAt,
			@Param("message") String message,
			@Param("parentCount") int parentCount,
			@Param("isSkipped") boolean isSkipped,
			@Param("createdAt") Instant createdAt
	);
}
