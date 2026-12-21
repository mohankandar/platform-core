package com.documentplatform.monitoring.spring;

import com.documentplatform.errors.SafeText;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.DefaultResourceLoader;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The bundle holds the app's own config files; a file the app imports stays out until the app names it. */
class BundleImportsTest {

    static final String ROLE_ID = "3f1c9c1e-6f0b-4d57-9a53-0b7f2f6f1a11";

    @Configuration(proxyBeanMethods = false)
    static class App {
    }

    @TempDir
    Path classes;
    @TempDir
    Path elsewhere;

    /** Started by Spring Boot itself, so the property sources carry Boot's own names. */
    private ConfigurableApplicationContext start(String... args) throws Exception {
        ClassLoader own = new URLClassLoader(new URL[]{classes.toUri().toURL()}, getClass().getClassLoader());
        List<String> all = new ArrayList<>(Arrays.asList(args));
        return new SpringApplicationBuilder(App.class).web(WebApplicationType.NONE).logStartupInfo(false)
                .resourceLoader(new DefaultResourceLoader(own)).run(all.toArray(String[]::new));
    }

    private static DiagnosticBundles bundles(ConfigurableApplicationContext ctx, String... includeImports) {
        return new DiagnosticBundles(null, ctx.getEnvironment(), null, Map::of, List.of(), List.of(includeImports));
    }

    private String extraImported() throws Exception {
        Path extra = Files.writeString(elsewhere.resolve("extra.properties"), "platform.partner-note=abc\n"
                + "platform.partner-token=t0k3n\n");
        Files.writeString(classes.resolve("application.properties"), "platform.monitoring.every=60s\n"
                + "spring.config.import=" + extra.toUri() + "\n");
        return "extra.properties";
    }

    @Test
    void anImportedFileStaysOutAndIsListed() throws Exception {
        extraImported();
        try (ConfigurableApplicationContext ctx = start()) {
            assertEquals("abc", ctx.getEnvironment().getProperty("platform.partner-note"), "the app does read it");
            DiagnosticBundles b = bundles(ctx);
            assertEquals("60s", b.configuration().get("platform.monitoring.every"));
            assertNull(b.configuration().get("platform.partner-note"));
            List<String> out = b.leftOutSources();
            assertEquals(1, out.stream().filter(s -> s.contains("extra.properties")).count(), out.toString());
            assertFalse(out.toString().contains("abc") || out.toString().contains("t0k3n"), "names only: " + out);
            assertTrue(out.stream().noneMatch(s -> s.contains("application.properties")), out.toString());
        }
    }

    @Test
    void anImportedFileTheAppNamesIsIncluded() throws Exception {
        String extra = extraImported();
        try (ConfigurableApplicationContext ctx = start()) {
            for (String pattern : List.of(extra, "ext*.properties")) {
                DiagnosticBundles b = bundles(ctx, pattern);
                assertEquals("abc", b.configuration().get("platform.partner-note"), pattern);
                assertTrue(b.leftOutSources().stream().noneMatch(s -> s.contains("extra.properties")), pattern);
            }
            assertNull(bundles(ctx, "other.properties").configuration().get("platform.partner-note"));
        }
    }

    @Test
    void theAppsOwnFilesTheCommandLineAndTheJsonSettingAreIncluded() throws Exception {
        Files.writeString(classes.resolve("application.properties"), "platform.from-main=a\n#---\nplatform.from-second=b\n");
        Files.writeString(classes.resolve("application-prod.properties"), "platform.from-profile=c\n");
        Files.createDirectories(classes.resolve("config"));
        Files.writeString(classes.resolve("config/application.properties"), "platform.from-config-folder=d\n");
        try (ConfigurableApplicationContext ctx = start("--spring.profiles.active=prod", "--platform.from-command-line=e",
                "--spring.application.json={\"platform\":{\"from-json\":\"f\"}}")) {
            Map<String, String> c = bundles(ctx).configuration();
            assertEquals("a", c.get("platform.from-main"), c.toString());
            assertEquals("b", c.get("platform.from-second"), "every document of a file");
            assertEquals("c", c.get("platform.from-profile"));
            assertEquals("d", c.get("platform.from-config-folder"));
            assertEquals("e", c.get("platform.from-command-line"));
            assertEquals("f", c.get("platform.from-json"));
        }
    }

    /** An imported file may be called application.properties too: what counts is how it came in. */
    @Test
    void anImportedFileWithTheAppsFileNameStaysOut() throws Exception {
        Path other = Files.writeString(elsewhere.resolve("application.properties"), "platform.partner-note=abc\n");
        Files.writeString(classes.resolve("application.properties"), "spring.config.import=" + other.toUri() + "\n");
        try (ConfigurableApplicationContext ctx = start()) {
            assertEquals("abc", ctx.getEnvironment().getProperty("platform.partner-note"));
            assertNull(bundles(ctx).configuration().get("platform.partner-note"));
        }
    }

    @Test
    void aFileFromAnExtraConfigLocationStaysOutUntilNamed() throws Exception {
        Files.writeString(elsewhere.resolve("application.properties"), "platform.partner-note=abc\n");
        try (ConfigurableApplicationContext ctx = start("--spring.config.additional-location=" + elsewhere.toUri())) {
            assertEquals("abc", ctx.getEnvironment().getProperty("platform.partner-note"));
            assertNull(bundles(ctx).configuration().get("platform.partner-note"));
            assertEquals("abc", bundles(ctx, "application.properties").configuration().get("platform.partner-note"));
        }
    }

    /** The whole bundle as text: the Vault role ID and the imported values are nowhere in it. */
    @Test
    void noPlantedValueIsAnywhereInTheBundle() throws Exception {
        extraImported();
        Files.writeString(classes.resolve("application-prod.properties"), "platform.crypto.vault.role-id=" + ROLE_ID + "\n");
        try (ConfigurableApplicationContext ctx = start("--spring.profiles.active=prod",
                "--platform.vault-login=" + ROLE_ID)) {
            DiagnosticBundles b = bundles(ctx);
            java.io.ByteArrayOutputStream zip = new java.io.ByteArrayOutputStream();
            com.documentplatform.monitoring.DiagnosticBundle.build(zip, b.inputs(List.of()));
            StringBuilder text = new StringBuilder();
            try (var in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(zip.toByteArray()))) {
                while (in.getNextEntry() != null) {
                    text.append(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).append('\n');
                }
            }
            for (String never : List.of(ROLE_ID, "abc", "t0k3n")) {
                assertFalse(text.toString().replaceAll("sha256 [0-9a-f]{64}", "").contains(never), never);
            }
            assertTrue(text.toString().contains("platform.crypto.vault.role-id=" + SafeText.REMOVED), text.toString());
            assertTrue(text.toString().contains("extra.properties"), "the left-out file is named");
        }
    }
}
