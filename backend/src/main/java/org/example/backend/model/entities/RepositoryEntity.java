package org.example.backend.model.entities;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "repositories")
@Getter
@Setter
@NoArgsConstructor
public class RepositoryEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "github_repo_id", nullable = false, unique = true)
	private Long githubRepoId;

	@Column(name = "owner", nullable = false, length = 39)
	private String owner;

	@Column(name = "name", nullable = false, length = 100)
	private String name;

	@Column(name = "full_name", length = 140)
	private String fullName;

	@Column(name = "default_branch", length = 255)
	private String defaultBranch;

	@Column(name = "html_url", length = 512)
	private String htmlUrl;

	@Column(name = "description", columnDefinition = "TEXT")
	private String description;

	@Column(name = "language", length = 100)
	private String language;

	@Column(name = "is_fork", nullable = false)
	private boolean isFork;

	@Column(name = "is_archived", nullable = false)
	private boolean isArchived;

	@Column(name = "github_updated_at")
	private Instant githubUpdatedAt;

	@Column(name = "last_scanned_at")
	private Instant lastScannedAt;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;
}
