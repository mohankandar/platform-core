package com.documentplatform.web.spring;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerExceptionResolver;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WebWiringTest {

    final WebApplicationContextRunner web = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(WebAutoConfiguration.class));

    @Test
    void aServletAppGetsTheLimitWithItsDefaults() {
        web.run(ctx -> {
            RequestBodyLimitFilter filter = ctx.getBean(RequestBodyLimitFilter.class);
            assertThat(filter.limit()).isEqualTo(2L * 1024 * 1024);
            assertThat(filter.fileLimit()).isEqualTo(100L * 1024 * 1024);
            assertThat(filter.exemptTypes()).containsExactly("multipart/*", "application/pdf");
        });
    }

    @Test
    void theSettingsAreTheInstallations() {
        web.withPropertyValues("platform.web.max-request-body=64KB", "platform.web.max-file-body=10MB",
                        "platform.web.exempt-types= Image/* ,text/csv")
                .run(ctx -> {
                    RequestBodyLimitFilter filter = ctx.getBean(RequestBodyLimitFilter.class);
                    assertThat(filter.limit()).isEqualTo(64L * 1024);
                    assertThat(filter.fileLimit()).isEqualTo(10L * 1024 * 1024);
                    assertThat(filter.exemptTypes()).containsExactly("image/*", "text/csv");
                });
    }

    @Test
    void wrongSettingsStopTheStartNamingEveryProblem() {
        web.withPropertyValues("platform.web.max-request-body=4MB", "platform.web.max-file-body=1MB",
                "platform.web.exempt-types=*/*,pdf,Application/*,text/*").run(ctx -> {
            assertThat(ctx).hasFailed();
            Throwable failure = ctx.getStartupFailure();
            while (!(failure instanceof WebConfigException) && failure.getCause() != null) failure = failure.getCause();
            assertThat(failure).isInstanceOf(WebConfigException.class);
            List<String> problems = ((WebConfigException) failure).problems();
            assertThat(problems).hasSize(5);
            assertThat(String.join(" ", problems)).contains("max-file-body", "exempt-types[0]", "exempt-types[1]",
                    "exempt-types[2] (application/*)", "exempt-types[3] (text/*)");
            assertThat(failure.getMessage()).startsWith("WEB_SETTINGS_INVALID");
            assertThat(new WebFailureAnalyzer().analyze(ctx.getStartupFailure())).isNotNull();
        });
    }

    @Test
    void theAppsResolverIsTheOneUsed() {
        web.withUserConfiguration(Resolver.class).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(RequestBodyLimitFilter.class)).isNotNull();
        });
    }

    @Test
    void anAppsOwnFilterTakesItsPlace() {
        web.withUserConfiguration(OwnFilter.class).run(ctx ->
                assertThat(ctx.getBean(RequestBodyLimitFilter.class).limit()).isEqualTo(5));
    }

    @Test
    void anAppThatIsNotAServletAppGetsNothing() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(WebAutoConfiguration.class))
                .run(ctx -> assertThat(ctx).doesNotHaveBean(RequestBodyLimitFilter.class));
    }

    @Configuration(proxyBeanMethods = false)
    static class Resolver {
        @Bean
        HandlerExceptionResolver handlerExceptionResolver() {
            return (request, response, handler, ex) -> null;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnFilter {
        @Bean
        RequestBodyLimitFilter ownLimit() {
            return new RequestBodyLimitFilter(5, 5, List.of(), null);
        }
    }
}
