package com.documentplatform.identity.spring;

import com.documentplatform.identity.signin.DirectorySockets;
import com.documentplatform.notifications.secret.SecretResolver;
import com.documentplatform.outbound.Installation;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * The LDAP test sign-in's connections over the shared outbound rules (the address guard with the checked address
 * pinned, or the installation's proxy with its sign-in; the private CA trusted), when the {@link Installation} bean is
 * there (platform-outbound-spring, from {@code platform.outbound.*}). Backs off for an app-defined
 * {@link DirectorySockets}.
 */
@AutoConfiguration(afterName = "com.documentplatform.outbound.spring.OutboundAutoConfiguration")
public class IdentityDirectorySocketsAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(DirectorySockets.class)
    @ConditionalOnBean(Installation.class)
    DirectorySockets identityDirectorySockets(Installation installation, ObjectProvider<SecretResolver> secrets) {
        return new OutboundDirectorySockets(installation, secrets.getIfAvailable());
    }
}
