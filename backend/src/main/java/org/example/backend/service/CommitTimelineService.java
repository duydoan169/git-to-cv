package org.example.backend.service;

import org.example.backend.model.dto.request.ScanTimelineRequest;
import org.example.backend.model.dto.response.CommitTimelineResponse;

public interface CommitTimelineService {

	CommitTimelineResponse scanTimeline(String owner, String repo, ScanTimelineRequest request);
}
