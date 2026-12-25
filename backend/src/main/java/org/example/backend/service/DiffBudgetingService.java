package org.example.backend.service;

import org.example.backend.model.dto.internal.BudgetedCommitDiff;
import org.example.backend.service.GitHubClient.GitHubCommitDetailResponse;

public interface DiffBudgetingService {

	BudgetedCommitDiff budgetCommitDiff(String requestedSha, GitHubCommitDetailResponse commitDetail);
}
