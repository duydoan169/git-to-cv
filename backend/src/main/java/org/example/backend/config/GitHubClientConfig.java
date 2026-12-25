package org.example.backend.config;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class GitHubClientConfig {

	private static final String GITHUB_API_MEDIA_TYPE = "application/vnd.github+json";
	private static final String GITHUB_API_VERSION_HEADER = "X-GitHub-Api-Version";
	private static final String GITHUB_API_VERSION = "2022-11-28";
	private static final String USER_AGENT = "git-to-cv";

	@Bean("githubHttpClient")
	public HttpClient githubHttpClient(GitHubProperties gitHubProperties, HttpProperties httpProperties) {
		long connectTimeoutMs = Math.min(gitHubProperties.connectTimeoutMs(), httpProperties.analyzeTimeBudgetMs());
		return HttpClient.newBuilder()
				.connectTimeout(Duration.ofMillis(connectTimeoutMs))
				.build();
	}

	@Bean("githubRestClientBuilder")
	public RestClient.Builder githubRestClientBuilder(GitHubProperties gitHubProperties) {
		return RestClient.builder()
				.baseUrl(gitHubProperties.baseUrl())
				.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + gitHubProperties.token())
				.defaultHeader(HttpHeaders.ACCEPT, GITHUB_API_MEDIA_TYPE)
				.defaultHeader(GITHUB_API_VERSION_HEADER, GITHUB_API_VERSION)
				.defaultHeader(HttpHeaders.USER_AGENT, USER_AGENT);
	}

	@Bean("githubRestClientProvider")
	public Function<Duration, RestClient> githubRestClientProvider(
			@Qualifier("githubRestClientBuilder") RestClient.Builder baseBuilder,
			@Qualifier("githubHttpClient") HttpClient sharedHttpClient
	) {
		return readTimeout -> createAttemptClient(baseBuilder, sharedHttpClient, readTimeout);
	}

	public static RestClient createAttemptClient(
			RestClient.Builder baseBuilder,
			HttpClient sharedHttpClient,
			Duration readTimeout
	) {
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(sharedHttpClient);
		factory.setReadTimeout(readTimeout);
		return baseBuilder.clone().requestFactory(factory).build();
	}
}
