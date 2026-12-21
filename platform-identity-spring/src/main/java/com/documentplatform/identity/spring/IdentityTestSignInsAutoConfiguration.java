package com.documentplatform.identity.spring;

import com.documentplatform.identity.signin.DirectorySockets;
import com.documentplatform.identity.signin.IssuerFetch;
import com.documentplatform.identity.signin.LdapTestSignIn;
import com.documentplatform.identity.signin.SamlTestSignIn;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

import java.time.Clock;

/**
 * The SAML and LDAP test sign-ins for the app's login-connection screen: {@link SamlTestSignIn} on the issuer fetch
 * (the metadata over the shared outbound rules) and {@link LdapTestSignIn} on the {@link DirectorySockets}. Nothing
 * calls them on its own. Each backs off for the app's own.
 */
@AutoConfiguration(after = {IdentityIssuerFetchAutoConfiguration.class,
        IdentityDirectorySocketsAutoConfiguration.class})
public class IdentityTestSignInsAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(SamlTestSignIn.class)
    @ConditionalOnBean(IssuerFetch.class)
    SamlTestSignIn identitySamlTestSignIn(IssuerFetch fetch, ObjectProvider<Clock> clock) {
        return new SamlTestSignIn(fetch, clock.getIfAvailable(Clock::systemUTC));
    }

    @Bean
    @ConditionalOnMissingBean(LdapTestSignIn.class)
    @ConditionalOnBean(DirectorySockets.class)
    LdapTestSignIn identityLdapTestSignIn(DirectorySockets sockets) {
        return new LdapTestSignIn(sockets);
    }
}
