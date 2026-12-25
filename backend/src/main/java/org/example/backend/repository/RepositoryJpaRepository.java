package org.example.backend.repository;

import java.time.Instant;
import java.util.Optional;
import org.example.backend.model.entities.RepositoryEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RepositoryJpaRepository extends JpaRepository<RepositoryEntity, Long> {

	Optional<RepositoryEntity> findByGithubRepoId(Long githubRepoId);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query(value = """
			INSERT INTO repositories (
			    github_repo_id, owner, name, full_name, default_branch,
			    html_url, description, language, is_fork, is_archived,
			    github_updated_at, last_scanned_at, created_at, updated_at
			) VALUES (
			    :githubRepoId, :owner, :name, :fullName, :defaultBranch,
			    :htmlUrl, :description, :language, :isFork, :isArchived,
			    :githubUpdatedAt, :lastScannedAt, :now, :now
			) AS new
			ON DUPLICATE KEY UPDATE
			    owner = new.owner,
			    name = new.name,
			    full_name = new.full_name,
			    default_branch = new.default_branch,
			    html_url = new.html_url,
			    description = new.description,
			    language = new.language,
			    is_fork = new.is_fork,
			    is_archived = new.is_archived,
			    github_updated_at = new.github_updated_at,
			    last_scanned_at = new.last_scanned_at,
			    updated_at = new.updated_at
			""", nativeQuery = true)
	void upsertRepository(
			@Param("githubRepoId") Long githubRepoId,
			@Param("owner") String owner,
			@Param("name") String name,
			@Param("fullName") String fullName,
			@Param("defaultBranch") String defaultBranch,
			@Param("htmlUrl") String htmlUrl,
			@Param("description") String description,
			@Param("language") String language,
			@Param("isFork") boolean isFork,
			@Param("isArchived") boolean isArchived,
			@Param("githubUpdatedAt") Instant githubUpdatedAt,
			@Param("lastScannedAt") Instant lastScannedAt,
			@Param("now") Instant now
	);
}
