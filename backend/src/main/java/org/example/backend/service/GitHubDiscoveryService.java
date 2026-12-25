package org.example.backend.service;

import org.example.backend.model.dto.response.AuthorDiscoveryResponse;
import org.example.backend.model.dto.response.PagedRepositoriesResponse;
import org.example.backend.model.dto.response.RepositoryDetailsResponse;

public interface GitHubDiscoveryService {

	PagedRepositoriesResponse listOwnedRepositories(String username, int page, int perPage);

	RepositoryDetailsResponse resolveRepository(String url);

	AuthorDiscoveryResponse discoverAuthors(String owner, String repo);
}
