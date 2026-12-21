package com.documentplatform.identity.spring;

import com.documentplatform.identity.signin.DirectorySockets;
import com.documentplatform.identity.signin.LdapTarget;
import com.documentplatform.identity.signin.LdapTestSignIn;
import com.documentplatform.identity.signin.SamlTarget;
import com.documentplatform.identity.signin.SamlTestSignIn;
import com.documentplatform.identity.signin.TestReport;
import com.documentplatform.notifications.inmemory.InMemorySecretResolver;
import com.documentplatform.notifications.secret.SecretResolver;
import com.documentplatform.outbound.spring.OutboundAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.net.URI;

import static org.junit.jupiter.api.Assertions.*;

/** The SAML and LDAP test sign-ins on the shared outbound rules: built, refused by the address guard, backing off. */
class TestSignInsWiringTest {

    private static ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(OutboundAutoConfiguration.class,
                        IdentityIssuerFetchAutoConfiguration.class, IdentityDirectorySocketsAutoConfiguration.class,
                        IdentityTestSignInsAutoConfiguration.class))
                .withClassLoader(new FilteredClassLoader("com.documentplatform.integration"))
                .withBean(SecretResolver.class, InMemorySecretResolver::new);
    }

    @Test
    void bothTestSignInsGoThroughTheOutboundRules() {
        runner().withPropertyValues("platform.outbound.installation=ON_PREMISES").run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            assertInstanceOf(OutboundDirectorySockets.class, ctx.getBean(DirectorySockets.class));

            TestReport ldap = ctx.getBean(LdapTestSignIn.class).test(LdapTarget.ldaps("169.254.169.254", 636,
                    "cn=platform-test,dc=customer,dc=example", "dc=customer,dc=example", "(uid={0})", "pat.example",
                    LdapTarget.Groups.attribute("memberOf")), "made-up-bind-secret".toCharArray());
            assertEquals(TestReport.Code.IDN_TEST_LDAP_UNREACHABLE, ldap.failure(), ldap.message());
            assertEquals("OUT_ADDRESS_BLOCKED", ldap.reason(), "cloud metadata is always refused");

            TestReport saml = ctx.getBean(SamlTestSignIn.class).test(SamlTarget.fetched(
                    URI.create("https://169.254.169.254/saml/metadata"), "https://idp.customer.example/saml",
                    "memberOf"));
            assertEquals(TestReport.Code.IDN_TEST_SAML_METADATA_UNREACHABLE, saml.failure(), saml.message());
            assertEquals("OUT_ADDRESS_BLOCKED", saml.reason());
        });
    }

    @Test
    void theAppsOwnSocketsAndSignInsWin() {
        DirectorySockets own = (host, port, timeout) -> {
            throw new IOException("the app's own");
        };
        runner().withPropertyValues("platform.outbound.installation=ON_PREMISES")
                .withBean(DirectorySockets.class, () -> own)
                .run(ctx -> {
                    assertSame(own, ctx.getBean(DirectorySockets.class));
                    assertTrue(ctx.containsBean("identityLdapTestSignIn"), "built on the app's sockets");
                });
        LdapTestSignIn ldap = new LdapTestSignIn(own);
        runner().withPropertyValues("platform.outbound.installation=ON_PREMISES")
                .withBean(LdapTestSignIn.class, () -> ldap)
                .run(ctx -> assertSame(ldap, ctx.getBean(LdapTestSignIn.class)));
    }

    @Test
    void withoutOutboundSettingsNothingIsBuilt() {
        runner().run(ctx -> {
            assertNull(ctx.getStartupFailure(), () -> String.valueOf(ctx.getStartupFailure()));
            assertFalse(ctx.containsBean("identityDirectorySockets"));
            assertFalse(ctx.containsBean("identityLdapTestSignIn"));
            assertFalse(ctx.containsBean("identitySamlTestSignIn"));
        });
    }
}
