package org.example.backend.config;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class DataSourceCredentialsValidator implements InitializingBean {

	private final ObjectProvider<JdbcConnectionDetails> connectionDetailsProvider;

	public DataSourceCredentialsValidator(ObjectProvider<JdbcConnectionDetails> connectionDetailsProvider) {
		this.connectionDetailsProvider = connectionDetailsProvider;
	}

	@Override
	public void afterPropertiesSet() {
		connectionDetailsProvider.ifAvailable(this::validate);
	}

	void validate(JdbcConnectionDetails connectionDetails) {
		if (!StringUtils.hasText(connectionDetails.getUsername())) {
			throw new IllegalStateException("spring.datasource.username (MYSQL_USER) must not be blank");
		}
		if (!StringUtils.hasText(connectionDetails.getPassword())) {
			throw new IllegalStateException("spring.datasource.password (MYSQL_PASSWORD) must not be blank");
		}
	}
}
