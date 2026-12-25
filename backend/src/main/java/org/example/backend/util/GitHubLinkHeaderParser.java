package org.example.backend.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class GitHubLinkHeaderParser {

	private static final Pattern LINK_ENTRY_PATTERN = Pattern.compile("<([^>]+)>\\s*((?:;\\s*[^,]+)*)");
	private static final Pattern REL_PARAM_PATTERN = Pattern.compile("(?i);\\s*rel\\s*=\\s*(?:\"([^\"]*)\"|([^;,\\s]+))");

	private GitHubLinkHeaderParser() {
	}

	public static String extractNextUrl(String linkHeader) {
		if (linkHeader == null || linkHeader.isBlank()) {
			return null;
		}

		Matcher entryMatcher = LINK_ENTRY_PATTERN.matcher(linkHeader);
		while (entryMatcher.find()) {
			String url = entryMatcher.group(1).trim();
			String params = entryMatcher.group(2);
			if (url.isEmpty() || params == null || params.isBlank()) {
				continue;
			}
			if (hasNextRelation(params)) {
				return url;
			}
		}
		return null;
	}

	private static boolean hasNextRelation(String params) {
		Matcher relMatcher = REL_PARAM_PATTERN.matcher(params);
		while (relMatcher.find()) {
			String relValue = relMatcher.group(1) != null ? relMatcher.group(1) : relMatcher.group(2);
			if (relValue == null) {
				continue;
			}
			for (String token : relValue.trim().split("\\s+")) {
				if ("next".equalsIgnoreCase(token)) {
					return true;
				}
			}
		}
		return false;
	}
}
