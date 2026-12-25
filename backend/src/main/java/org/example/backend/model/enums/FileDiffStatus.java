package org.example.backend.model.enums;

public enum FileDiffStatus {
	FULL,
	CAPPED,
	TRUNCATED_BY_BUDGET,
	OMITTED_BY_BUDGET,
	EXCLUDED,
	MISSING_PATCH
}
