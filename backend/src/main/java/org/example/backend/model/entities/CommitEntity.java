package org.example.backend.model.entities;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "commits")
@Getter
@Setter
@NoArgsConstructor
public class CommitEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "repository_id", nullable = false)
	private RepositoryEntity repository;

	@Column(name = "sha", nullable = false, length = 40)
	private String sha;

	@Column(name = "author_login", length = 39)
	private String authorLogin;

	@Column(name = "author_name", columnDefinition = "MEDIUMTEXT")
	private String authorName;

	@Column(name = "author_email", columnDefinition = "MEDIUMTEXT")
	private String authorEmail;

	@Column(name = "committed_at")
	private Instant committedAt;

	@Column(name = "message", columnDefinition = "MEDIUMTEXT")
	private String message;

	@Column(name = "parent_count", nullable = false)
	private int parentCount;

	@Column(name = "is_skipped", nullable = false)
	private boolean isSkipped;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;
}
