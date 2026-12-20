package com.documentplatform.web.spring;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * The shared web pieces in a servlet app with Spring MVC: the {@link RequestBodyLimitFilter} from
 * {@code platform.web.*}, refusing through the app's {@code handlerExceptionResolver}. An app's own
 * {@link RequestBodyLimitFilter} bean takes its place.
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass({jakarta.servlet.Filter.class, HandlerExceptionResolver.class})
@EnableConfigurationProperties(WebProperties.class)
public class WebAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    RequestBodyLimitFilter platformRequestBodyLimitFilter(WebProperties properties,
            @Qualifier("handlerExceptionResolver") ObjectProvider<HandlerExceptionResolver> errors) {
        WebSettings settings = WebSettings.from(properties);
        return new RequestBodyLimitFilter(settings.maxRequestBody(), settings.maxFileBody(),
                settings.exemptTypes(), errors.getIfAvailable());
    }
}
