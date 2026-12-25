package org.example.backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.example.backend.model.dto.request.ResolveRepositoryRequest;
import org.example.backend.model.dto.response.AuthorDiscoveryResponse;
import org.example.backend.model.dto.response.PagedRepositoriesResponse;
import org.example.backend.model.dto.response.RepositoryDetailsResponse;
import org.example.backend.service.GitHubDiscoveryService;
import org.example.backend.util.GitHubUrlParser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/github")
@Tag(name = "GitHub Discovery", description = "Public GitHub repository discovery, URL resolution, and author selection")
public class GitHubController {

	private final GitHubDiscoveryService gitHubDiscoveryService;

	public GitHubController(GitHubDiscoveryService gitHubDiscoveryService) {
		this.gitHubDiscoveryService = gitHubDiscoveryService;
	}

	@GetMapping("/users/{username}/repositories")
	@Operation(summary = "List public owned repositories for a GitHub username")
	public PagedRepositoriesResponse listUserRepositories(
			@PathVariable
			@NotBlank
			@Size(max = GitHubUrlParser.USERNAME_OR_OWNER_MAX_LENGTH)
			@Pattern(regexp = GitHubUrlParser.USERNAME_OR_OWNER_REGEX)
			String username,
			@RequestParam(defaultValue = "1") @Min(1) int page,
			@RequestParam(defaultValue = "30") @Min(1) @Max(100) int perPage
	) {
		return gitHubDiscoveryService.listOwnedRepositories(username, page, perPage);
	}

	@PostMapping("/repositories/resolve")
	@Operation(summary = "Validate and resolve a public GitHub repository URL")
	public RepositoryDetailsResponse resolveRepository(
			@Valid @RequestBody ResolveRepositoryRequest request
	) {
		return gitHubDiscoveryService.resolveRepository(request.url());
	}

	@GetMapping("/repositories/{owner}/{repo}/authors")
	@Operation(summary = "Discover author candidates on a repository's default branch")
	public AuthorDiscoveryResponse discoverAuthors(
			@PathVariable
			@NotBlank
			@Size(max = GitHubUrlParser.USERNAME_OR_OWNER_MAX_LENGTH)
			@Pattern(regexp = GitHubUrlParser.USERNAME_OR_OWNER_REGEX)
			String owner,
			@PathVariable
			@NotBlank
			@Size(max = GitHubUrlParser.REPO_MAX_LENGTH)
			@Pattern(regexp = GitHubUrlParser.REPO_REGEX)
			String repo
	) {
		return gitHubDiscoveryService.discoverAuthors(owner, repo);
	}
}
