package org.example.backend.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.example.backend.model.dto.request.ScanTimelineRequest;
import org.example.backend.model.dto.response.CommitTimelineResponse;
import org.example.backend.service.CommitTimelineService;
import org.example.backend.util.GitHubUrlParser;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/repositories")
@Tag(name = "Commit Timeline", description = "Public GitHub commit ingestion, persistence, and timeline scanning")
public class CommitTimelineController {

	private final CommitTimelineService commitTimelineService;

	public CommitTimelineController(CommitTimelineService commitTimelineService) {
		this.commitTimelineService = commitTimelineService;
	}

	@PostMapping("/{owner}/{repo}/timeline/scan")
	@Operation(summary = "Scan and persist the current default-branch commit timeline for a public repository")
	public CommitTimelineResponse scanTimeline(
			@PathVariable
			@NotBlank
			@Size(max = GitHubUrlParser.USERNAME_OR_OWNER_MAX_LENGTH)
			@Pattern(regexp = GitHubUrlParser.USERNAME_OR_OWNER_REGEX)
			String owner,
			@PathVariable
			@NotBlank
			@Size(max = GitHubUrlParser.REPO_MAX_LENGTH)
			@Pattern(regexp = GitHubUrlParser.REPO_REGEX)
			String repo,
			@Valid @RequestBody(required = false) ScanTimelineRequest request
	) {
		return commitTimelineService.scanTimeline(owner, repo, request);
	}
}
