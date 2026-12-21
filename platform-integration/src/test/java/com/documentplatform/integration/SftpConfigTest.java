package com.documentplatform.integration;

import com.documentplatform.integration.config.ConfigCheck;
import com.documentplatform.integration.config.ConfigJson;
import com.documentplatform.integration.config.ConfigProblem;
import com.documentplatform.integration.config.FolderTarget;
import com.documentplatform.integration.config.IntegrationConfig;
import com.documentplatform.integration.config.SftpServer;
import com.documentplatform.integration.config.WatchSource;
import com.documentplatform.notifications.secret.SecretRef;
import com.documentplatform.outbound.Installation;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** A folder export or a watched folder on an SFTP server: the settings, the save check and the stored form. */
class SftpConfigTest {

    static final UUID ENTITY = UUID.fromString("00000000-0000-0000-0000-0000000000f1");
    static final String KEY = "SHA256:" + "A".repeat(43);
    static final String NEXT_KEY = "SHA256:" + "b1+/".repeat(10) + "xyz";

    static SftpServer server() {
        return SftpServer.of("sftp.example.test", "exporter",
                new SftpServer.Password(SecretRef.of("int/" + ENTITY + "/sftp-password")), List.of(KEY));
    }

    static IntegrationConfig export(String folder, SftpServer s) {
        return IntegrationConfig.folderExport(ENTITY, "PRODUCT_A", "SFTP export", FolderTarget.of(folder)).withSftp(s);
    }

    static IntegrationConfig watch(String root, SftpServer s) {
        return IntegrationConfig.watchedFolder(ENTITY, "PRODUCT_A", "SFTP intake",
                WatchSource.of(root, WatchSource.Layout.SUBFOLDER, "ready.marker")
                        .withTriggerType(WatchSource.TriggerType.MARKER))
                .withSftp(s);
    }

    static List<String> where(IntegrationConfig c, Installation i) {
        return ConfigCheck.check(c, i).errors().stream().map(ConfigProblem::where).toList();
    }

    static List<IntegrationCode> codes(IntegrationConfig c, Installation i) {
        return ConfigCheck.check(c, i).errors().stream().map(ConfigProblem::code).toList();
    }

    @Test
    void aFolderExportAndAWatchedFolderOnAnSftpServerPassTheSaveCheck() {
        assertEquals(List.of(), codes(export("/outbound/acme", server()), Installation.onPremises()));
        assertEquals(List.of(), codes(watch("/inbound/acme", server()), Installation.onPremises()));
        SftpServer key = SftpServer.of("10.0.0.5", "intake", new SftpServer.Key(
                SecretRef.of("int/" + ENTITY + "/sftp-key"), SecretRef.of("int/" + ENTITY + "/sftp-key-pass")),
                List.of(KEY, NEXT_KEY)).withPort(2222);
        assertEquals(List.of(), codes(watch("/in", key), Installation.onPremises().withInternalAddresses(true)));
    }

    @Test
    void anSftpFolderIsAllowedOnTheHostedServiceALocalOneIsNot() {
        assertEquals(List.of(), codes(export("/outbound/acme", server()), Installation.hostedService()));
        assertEquals(List.of(), codes(watch("/inbound/acme", server()), Installation.hostedService()));
        assertEquals(List.of(IntegrationCode.INT_CONFIG_FOLDER_HOSTED),
                codes(export("/outbound/acme", null), Installation.hostedService()));
    }

    @Test
    void theFolderOnTheServerIsAnAbsoluteServerPath() {
        for (String bad : List.of("D:\\exports", "\\\\fs\\share", "relative/path", "//double", "/a/../b", "/a/./b",
                "/a\nb", "/a\\b")) {
            assertEquals(List.of(IntegrationCode.INT_CONFIG_FOLDER_INVALID), codes(export(bad, server()),
                    Installation.onPremises()), bad);
            assertTrue(codes(watch(bad, server()), Installation.onPremises())
                    .contains(IntegrationCode.INT_CONFIG_WATCH_INVALID), bad);
        }
        for (String ok : List.of("/", "/in", "/home/exporter/out box", "/a:b")) {
            assertTrue(SftpServer.validPath(ok), ok);
        }
    }

    @Test
    void theServerSettingsAreCheckedEachWhereItIs() {
        SftpServer s = server();
        assertEquals(List.of("sftp.host"), where(export("/o", new SftpServer("bad host!", 22, "u", s.signIn(),
                List.of(KEY), s.connectTimeout(), s.signInTimeout(), s.operationTimeout())), Installation.onPremises()));
        assertEquals(List.of("sftp.port"), where(export("/o", s.withPort(0)), Installation.onPremises()));
        assertEquals(List.of("sftp.port"), where(export("/o", s.withPort(65536)), Installation.onPremises()));
        assertEquals(List.of("sftp.user"), where(export("/o", new SftpServer(s.host(), 22, "a\tb", s.signIn(),
                List.of(KEY), s.connectTimeout(), s.signInTimeout(), s.operationTimeout())), Installation.onPremises()));
        assertEquals(List.of("sftp.hostKeys"), where(export("/o", s.withHostKeys(List.of())),
                Installation.onPremises()));
        assertEquals(List.of("sftp.hostKeys"), where(export("/o", s.withHostKeys(List.of("MD5:aa:bb"))),
                Installation.onPremises()));
        assertEquals(List.of("sftp.hostKeys"), where(export("/o", s.withHostKeys(List.of("SHA256:short"))),
                Installation.onPremises()));
        assertEquals(List.of("sftp.connectTimeout"), where(export("/o",
                s.withTimeouts(Duration.ZERO, s.signInTimeout(), s.operationTimeout())), Installation.onPremises()));
        assertEquals(List.of("sftp.operationTimeout"), where(export("/o",
                s.withTimeouts(s.connectTimeout(), s.signInTimeout(), Duration.ofHours(1))), Installation.onPremises()));
        for (IntegrationCode code : codes(export("/o", s.withPort(0)), Installation.onPremises())) {
            assertEquals(IntegrationCode.INT_CONFIG_SFTP_INVALID, code);
        }
    }

    @Test
    void theHostIsCheckedByTheAddressRules() {
        SftpServer metadata = new SftpServer("169.254.169.254", 22, "u", server().signIn(), List.of(KEY),
                SftpServer.DEFAULT_CONNECT_TIMEOUT, SftpServer.DEFAULT_SIGN_IN_TIMEOUT,
                SftpServer.DEFAULT_OPERATION_TIMEOUT);
        assertEquals(List.of(IntegrationCode.INT_CONFIG_ADDRESS_INVALID),
                codes(export("/o", metadata), Installation.onPremises().withInternalAddresses(true)));
        SftpServer internal = new SftpServer("10.1.2.3", 22, "u", server().signIn(), List.of(KEY),
                SftpServer.DEFAULT_CONNECT_TIMEOUT, SftpServer.DEFAULT_SIGN_IN_TIMEOUT,
                SftpServer.DEFAULT_OPERATION_TIMEOUT);
        assertEquals(List.of(IntegrationCode.INT_CONFIG_ADDRESS_INVALID),
                codes(export("/o", internal), Installation.onPremises()));
    }

    @Test
    void theSftpSecretsAreUnderTheIntegrationsOwnEntity() {
        SftpServer other = SftpServer.of("sftp.example.test", "u", new SftpServer.Key(
                SecretRef.of("int/ENT-9999/key"), SecretRef.of("int/" + ENTITY + "/pass")), List.of(KEY));
        assertEquals(List.of("sftp.signIn.privateKey"), where(export("/o", other), Installation.onPremises()));
        assertEquals(List.of(IntegrationCode.INT_CONFIG_SECRET_SCOPE), codes(export("/o", other),
                Installation.onPremises()));
    }

    @Test
    void onlyTheFolderKindsMayHaveAnSftpServer() {
        IntegrationConfig callback = IntegrationConfig.callback(ENTITY, "PRODUCT_A", "cb",
                new com.documentplatform.integration.config.Endpoint(java.net.URI.create("https://r.example.test"), false),
                new com.documentplatform.integration.config.SignIn.None(),
                SecretRef.of("int/" + ENTITY + "/cb")).withSftp(server());
        assertTrue(where(callback, Installation.onPremises()).contains("sftp"));
    }

    @Test
    void theStoredFormKeepsTheServerAndNoSecretValue() {
        IntegrationConfig password = export("/outbound/acme", server().withPort(2022)
                .withTimeouts(Duration.ofSeconds(5), Duration.ofSeconds(7), Duration.ofSeconds(30)));
        String json = ConfigJson.write(password);
        assertEquals(password, ConfigJson.read(json));
        assertTrue(json.contains("int/" + ENTITY + "/sftp-password"));
        IntegrationConfig key = watch("/in", SftpServer.of("sftp.example.test", "u", new SftpServer.Key(
                SecretRef.of("int/" + ENTITY + "/k"), null), List.of(KEY, NEXT_KEY)));
        assertEquals(key, ConfigJson.read(ConfigJson.write(key)));
        IntegrationConfig local = export("/srv/exports", null);
        assertFalse(ConfigJson.write(local).contains("sftp"));
        assertEquals(local, ConfigJson.read(ConfigJson.write(local)));
        assertEquals(List.of("sftp.hostKeys[0]", "sftp.hostKeys[1]"), ConfigJson.changedFields(password,
                password.withSftp(password.sftp().withHostKeys(List.of(NEXT_KEY, KEY)))));
    }
}
