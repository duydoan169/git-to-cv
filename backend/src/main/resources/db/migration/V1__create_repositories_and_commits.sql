CREATE TABLE repositories (
    id BIGINT NOT NULL AUTO_INCREMENT,
    github_repo_id BIGINT NOT NULL,
    owner VARCHAR(39) NOT NULL,
    name VARCHAR(100) NOT NULL,
    full_name VARCHAR(140) NULL,
    default_branch VARCHAR(255) NULL,
    html_url VARCHAR(512) NULL,
    description TEXT NULL,
    language VARCHAR(100) NULL,
    is_fork BOOLEAN NOT NULL DEFAULT FALSE,
    is_archived BOOLEAN NOT NULL DEFAULT FALSE,
    github_updated_at DATETIME(6) NULL,
    last_scanned_at DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT pk_repositories PRIMARY KEY (id),
    CONSTRAINT uk_repositories_github_repo_id UNIQUE (github_repo_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE commits (
    id BIGINT NOT NULL AUTO_INCREMENT,
    repository_id BIGINT NOT NULL,
    sha VARCHAR(40) NOT NULL,
    author_login VARCHAR(39) NULL,
    author_name MEDIUMTEXT NULL,
    author_email MEDIUMTEXT NULL,
    committed_at DATETIME(6) NULL,
    message MEDIUMTEXT NULL,
    parent_count INT NOT NULL,
    is_skipped BOOLEAN NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT pk_commits PRIMARY KEY (id),
    CONSTRAINT fk_commits_repository_id FOREIGN KEY (repository_id) REFERENCES repositories (id),
    CONSTRAINT uk_commits_repository_sha UNIQUE (repository_id, sha),
    INDEX idx_commits_repository_committed_at (repository_id, committed_at DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
