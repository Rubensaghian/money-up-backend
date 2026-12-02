package com.moneyup.backend.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.EnvironmentAware;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Environment variables and arguments outrank application-dev.properties, so refuse to start if they point dev at
 * something real. A BeanFactoryPostProcessor runs before any DataSource exists, so nothing has connected or migrated.
 */
@Component
@Profile("dev")
public class DevProfileGuard implements BeanFactoryPostProcessor, EnvironmentAware {
    // No query string: the JDBC driver lets parameters there change where it connects.
    private static final String LOCAL_DB = "jdbc:postgresql://(localhost|127\\.0\\.0\\.1)(:\\d+)?/\\w+";

    private Environment environment;

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        check(environment);
    }

    static void check(Environment environment) {
        Binder binder = Binder.get(environment); // matches every spelling Spring itself accepts
        String url = binder.bind("spring.datasource.url", String.class).orElse("");
        if (!url.matches(LOCAL_DB)) {
            throw new IllegalStateException("The dev profile only connects to a localhost database");
        }
        for (String override : new String[] {"spring.datasource.hikari.jdbc-url", "spring.flyway.url"}) {
            if (binder.bind(override, String.class).isBound()) {
                throw new IllegalStateException("The dev profile does not allow " + override);
            }
        }
        if (!"SANDBOX".equals(binder.bind("plaid.environment", String.class).orElse(""))) {
            throw new IllegalStateException("The dev profile only uses the Plaid sandbox");
        }
        if (!environment.getProperty("SENTRY_DSN", "").isBlank()
                || !binder.bind("moneyup.sentry.dsn", String.class).orElse("").isBlank()) {
            throw new IllegalStateException("The dev profile does not report to Sentry: unset SENTRY_DSN");
        }
    }
}
