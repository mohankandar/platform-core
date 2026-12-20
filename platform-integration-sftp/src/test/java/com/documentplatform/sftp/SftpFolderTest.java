package com.documentplatform.sftp;

import com.documentplatform.identity.EntityUuid;
import com.documentplatform.integration.IntegrationCode;
import com.documentplatform.integration.config.FolderTarget;
import com.documentplatform.integration.config.IntegrationConfig;
import com.documentplatform.integration.config.Limits;
import com.documentplatform.integration.config.SftpServer;
import com.documentplatform.integration.config.WatchSource;
import com.documentplatform.integration.engine.Delivery;
import com.documentplatform.integration.folder.ExportInfo;
import com.documentplatform.integration.folder.FileLocations;
import com.documentplatform.integration.folder.FolderExport;
import com.documentplatform.integration.intake.IntakeAnswer;
import com.documentplatform.integration.intake.IntakeFile;
import com.documentplatform.integration.result.AttemptResult;
import com.documentplatform.integration.result.HealthResult;
import com.documentplatform.integration.result.Outcome;
import com.documentplatform.integration.scan.Scanning;
import com.documentplatform.integration.store.StoredIntegration;
import com.documentplatform.integration.watch.Drop;
import com.documentplatform.integration.watch.WatchResult;
import com.documentplatform.integration.watch.WatchedFolder;
import com.documentplatform.notifications.inmemory.InMemorySecretResolver;
import com.documentplatform.notifications.secret.SecretRef;
import com.documentplatform.notifications.secret.SecretResolver;
import com.documentplatform.outbound.Installation;
import com.documentplatform.sftp.testkit.MockSftpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Provider;
import java.security.Security;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A folder export and a watched folder on an SFTP server: the package written as on a local folder, the host key
 * always checked, sign-in by password or key, old algorithms refused, the address rules, every failure with its code,
 * and the JVM's security providers left alone. Only against the local test server.
 */
class SftpFolderTest {

    static final String SLOT = "ENT-0001";
    static final UUID ENTITY = EntityUuid.fromSlotId(SLOT);
    static final SecretRef PASSWORD = SecretRef.of("int/" + ENTITY + "/sftp-password");
    static final SecretRef KEY = SecretRef.of("int/" + ENTITY + "/sftp-key");
    static final SecretRef PASSPHRASE = SecretRef.of("int/" + ENTITY + "/sftp-key-passphrase");
    static final String OTHER_FINGERPRINT = "SHA256:" + "Q".repeat(43);
    /** The test server is on 127.0.0.1: an installation that allows internal addresses. */
    static final Installation LOCAL = Installation.onPremises().withInternalAddresses(true);

    @TempDir
    Path tmp;
    Path rootDir;
    MockSftpServer server;
    InMemorySecretResolver secrets;
    SftpFileLocations locations;
    List<Provider> providersBefore;

    @BeforeEach
    void start() throws IOException {
        providersBefore = Arrays.asList(Security.getProviders());
        rootDir = Files.createDirectories(tmp.resolve("server"));
        server = MockSftpServer.start(rootDir).withPassword("exporter", "pw-for-tests");
        server.folder("out");
        server.folder("in");
        secrets = new InMemorySecretResolver().put(PASSWORD, "pw-for-tests");
        locations = new SftpFileLocations(LOCAL, secrets);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    SftpServer sftp() {
        return new SftpServer(server.host(), server.port(), "exporter", new SftpServer.Password(PASSWORD),
                List.of(server.hostKeyFingerprint()), Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(5));
    }

    StoredIntegration export(SftpServer s) {
        return new StoredIntegration(IntegrationConfig.folderExport(ENTITY, "PRODUCT_A", "SFTP export",
                FolderTarget.of("/out")).withLimits(Limits.DEFAULT.withReadTimeout(Duration.ofSeconds(10)))
                .withSftp(s), 1, "admin", Instant.now());
    }

    FolderExport exporter(Installation i) {
        return new FolderExport(i, new SftpFileLocations(i, secrets), Clock.systemUTC());
    }

    static Delivery delivery(String packageId) {
        return Delivery.of(packageId, List.of(
                Delivery.Document.of("doc-1", "statement.pdf", "application/pdf",
                        ("%PDF-1.4 made-up statement " + "x".repeat(5000)).getBytes(StandardCharsets.UTF_8)),
                Delivery.Document.of("doc-2", "letter.pdf", "application/pdf",
                        ("%PDF-1.4 made-up letter " + "y".repeat(3000)).getBytes(StandardCharsets.UTF_8))),
                Map.of());
    }

    AttemptResult send(SftpServer s, String packageId) {
        return send(export(s), packageId);
    }

    AttemptResult send(StoredIntegration c, String packageId) {
        return exporter(LOCAL).attempt(c, delivery(packageId), ExportInfo.of(SLOT));
    }

    List<String> names(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    // ---- Export ----

    @Test
    void aPackageIsWrittenWithItsManifestAndNothingPartialIsLeft() throws IOException {
        StoredIntegration c = export(sftp());
        AttemptResult r = send(c, "PKG-1");
        assertEquals(Outcome.SENT, r.outcome(), r.toString());
        assertEquals(List.of("PKG-1"), names(rootDir.resolve("out")));
        assertEquals(List.of("letter.pdf", "manifest.json", "statement.pdf"), names(rootDir.resolve("out/PKG-1")));
        assertArrayEquals(delivery("PKG-1").documents().get(0).content().open().readAllBytes(),
                Files.readAllBytes(rootDir.resolve("out/PKG-1/statement.pdf")));
        assertEquals(Outcome.ALREADY_RECEIVED, send(c, "PKG-1").outcome());
    }

    @Test
    void signingInWithAKeyWithOrWithoutAPassphraseWorks() {
        secrets.put(KEY, server.withKey("keyed", null));
        SftpServer plain = new SftpServer(server.host(), server.port(), "keyed", new SftpServer.Key(KEY, null),
                List.of(server.hostKeyFingerprint()), null, null, null);
        assertEquals(Outcome.SENT, send(plain, "PKG-K1").outcome());

        secrets.put(KEY, server.withKey("keyed2", "made-up passphrase"));
        secrets.put(PASSPHRASE, "made-up passphrase");
        SftpServer guarded = new SftpServer(server.host(), server.port(), "keyed2",
                new SftpServer.Key(KEY, PASSPHRASE), List.of(server.hostKeyFingerprint()), null, null, null);
        assertEquals(Outcome.SENT, send(guarded, "PKG-K2").outcome());
    }

    @Test
    void aKeyThatCannotBeReadIsItsOwnCode() {
        secrets.put(KEY, "not a key at all");
        SftpServer s = new SftpServer(server.host(), server.port(), "keyed", new SftpServer.Key(KEY, null),
                List.of(server.hostKeyFingerprint()), null, null, null);
        assertEquals(IntegrationCode.INT_SFTP_KEY_INVALID, send(s, "PKG-K3").code());

        secrets.put(KEY, server.withKey("keyed3", "right"));
        secrets.put(PASSPHRASE, "wrong");
        SftpServer wrong = new SftpServer(server.host(), server.port(), "keyed3", new SftpServer.Key(KEY, PASSPHRASE),
                List.of(server.hostKeyFingerprint()), null, null, null);
        assertEquals(IntegrationCode.INT_SFTP_KEY_INVALID, send(wrong, "PKG-K4").code());
    }

    // ---- Host key ----

    @Test
    void anUnpinnedHostKeyStopsBeforeSignInAndTheScreenCanShowIt() throws Exception {
        SftpServer s = sftp().withHostKeys(List.of(OTHER_FINGERPRINT));
        AttemptResult r = send(s, "PKG-2");
        assertEquals(IntegrationCode.INT_SFTP_HOST_KEY_MISMATCH, r.code());
        assertEquals(Outcome.NOT_CONFIGURED, r.outcome());
        assertEquals(0, server.signIns(), "no password was offered");
        assertEquals(List.of(), names(rootDir.resolve("out")));

        SftpFileLocations.PresentedKey shown = locations.presentedHostKey(export(s).config());
        assertEquals(server.hostKeyFingerprint(), shown.fingerprint());
        assertEquals("ssh-ed25519", shown.algorithm());
        assertFalse(shown.pinned());
        assertTrue(locations.presentedHostKey(export(sftp()).config()).pinned());
        assertEquals(0, server.signIns());
    }

    @Test
    void aChangedHostKeyIsRefusedUntilItIsPinnedAndTwoKeysMayBePinned() {
        String before = server.hostKeyFingerprint();
        server.changeHostKey();
        SftpServer old = sftp().withHostKeys(List.of(before));
        assertEquals(IntegrationCode.INT_SFTP_HOST_KEY_MISMATCH, send(old, "PKG-3").code());
        SftpServer both = sftp().withHostKeys(List.of(before, server.hostKeyFingerprint()));
        assertEquals(Outcome.SENT, send(both, "PKG-3").outcome());
    }

    @Test
    void aServerWithOnlyOldAlgorithmsIsRefused() {
        server.oldAlgorithmsOnly();
        AttemptResult r = send(sftp(), "PKG-4");
        assertEquals(IntegrationCode.INT_SFTP_NO_SHARED_ALGORITHM, r.code(), r.toString());
        assertEquals(0, server.signIns());
    }

    // ---- Sign-in and the server ----

    @Test
    void aRefusedSignInAndAMissingSecretHaveTheirCodes() {
        server.refuseSignIn(true);
        AttemptResult refused = send(sftp(), "PKG-5");
        assertEquals(IntegrationCode.INT_SIGN_IN_REFUSED, refused.code());
        assertEquals(Outcome.SIGN_IN_FAILED, refused.outcome());
        server.refuseSignIn(false);

        InMemorySecretResolver empty = new InMemorySecretResolver();
        AttemptResult missing = new FolderExport(LOCAL, new SftpFileLocations(LOCAL, empty), Clock.systemUTC())
                .attempt(export(sftp()), delivery("PKG-5"), ExportInfo.of(SLOT));
        assertEquals(IntegrationCode.INT_SECRET_NOT_FOUND, missing.code());
        empty.unavailable(true);
        AttemptResult down = new FolderExport(LOCAL, new SftpFileLocations(LOCAL, empty), Clock.systemUTC())
                .attempt(export(sftp()), delivery("PKG-5"), ExportInfo.of(SLOT));
        assertEquals(IntegrationCode.INT_SECRET_UNAVAILABLE, down.code());
    }

    @Test
    void aServerWithoutSftpForTheAccountIsItsOwnCode() {
        server.withoutSftp();
        assertEquals(IntegrationCode.INT_SFTP_NO_SFTP, send(sftp(), "PKG-6").code());
    }

    @Test
    void aServerThatIsDownCannotBeConnectedAndComesBack() {
        server.down();
        AttemptResult r = send(sftp(), "PKG-7");
        assertEquals(Outcome.CANT_CONNECT, r.outcome());
        assertEquals(IntegrationCode.INT_CANT_CONNECT, r.code());
        server.up();
        assertEquals(Outcome.SENT, send(sftp(), "PKG-7").outcome());
    }

    @Test
    void theAddressRulesApplyBeforeAnyConnection() {
        Installation strict = Installation.onPremises();
        AttemptResult r = exporter(strict).attempt(export(sftp()), delivery("PKG-8"), ExportInfo.of(SLOT));
        assertEquals(IntegrationCode.INT_CONFIG_INVALID, r.code(), "the save check already refuses 127.0.0.1");
        // The connection itself checks the address too (a name that resolves to an internal address only at run
        // time passes the save check): asked directly, past the save check, it refuses before connecting.
        AtomicInteger reads = new AtomicInteger();
        SecretResolver counting = ref -> {
            reads.incrementAndGet();
            return secrets.resolve(ref);
        };
        FileLocations.Unavailable refused = assertThrows(FileLocations.Unavailable.class,
                () -> new SftpFileLocations(strict, counting).forExport(export(sftp()).config()));
        assertEquals(IntegrationCode.INT_ADDRESS_BLOCKED, refused.code());
        assertEquals(Outcome.CANT_CONNECT, refused.outcome());
        assertEquals(0, server.signIns());
        assertEquals(0, reads.get(), "a refused address never touches the secret store");
    }

    // ---- Writing ----

    @Test
    void aFullServerIsReportedFullAndNoFinalFolderAppears() throws IOException {
        server.fullAfter(4000);
        AttemptResult r = send(sftp(), "PKG-9");
        assertEquals(IntegrationCode.INT_FOLDER_FULL, r.code(), r.toString());
        assertFalse(Files.exists(rootDir.resolve("out/PKG-9")));
    }

    @Test
    void aDroppedConnectionIsConnectionLostAndNoFinalFolderAppears() {
        server.dropAfter(4000);
        AttemptResult r = send(sftp(), "PKG-10");
        assertEquals(IntegrationCode.INT_CONNECTION_LOST, r.code(), r.toString());
        assertEquals(Outcome.CANT_CONNECT, r.outcome());
        assertFalse(Files.exists(rootDir.resolve("out/PKG-10")));
    }

    @Test
    void whatIsReadBackMustBeWhatWasSent() {
        server.corruptReads(true);
        AttemptResult r = send(sftp(), "PKG-11");
        assertEquals(IntegrationCode.INT_INTEGRITY_MISMATCH, r.code());
        assertFalse(Files.exists(rootDir.resolve("out/PKG-11")));
    }

    @Test
    void aServerSlowerThanTheOperationTimeoutTimesOut() {
        server.slow(Duration.ofSeconds(3));
        SftpServer impatient = sftp().withTimeouts(Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(1));
        AttemptResult r = send(impatient, "PKG-12");
        assertEquals(IntegrationCode.INT_TIMEOUT, r.code(), r.toString());
    }

    @Test
    void aPackageFolderOfTheSameNameWithOtherContentIsNeverReplaced() throws IOException {
        Files.createDirectories(rootDir.resolve("out/PKG-13"));
        Files.writeString(rootDir.resolve("out/PKG-13/manifest.json"), "{\"someone\":\"else\"}");
        assertEquals(IntegrationCode.INT_FOLDER_EXISTS_DIFFERENT, send(sftp(), "PKG-13").code());
        assertEquals("{\"someone\":\"else\"}", Files.readString(rootDir.resolve("out/PKG-13/manifest.json")));
    }

    @Test
    void aLinkWhereThePackageFolderBelongsIsNeverFollowed() throws IOException {
        Path elsewhere = Files.createDirectories(tmp.resolve("elsewhere"));
        try {
            Files.createSymbolicLink(rootDir.resolve("out/PKG-14"), elsewhere);
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            org.junit.jupiter.api.Assumptions.abort("this system does not let a test make a link");
        }
        AttemptResult r = send(sftp(), "PKG-14");
        assertEquals(IntegrationCode.INT_FOLDER_LINK_REFUSED, r.code(), r.toString());
        assertEquals(List.of(), names(elsewhere));
    }

    @Test
    void aLinkInPlaceOfTheExportFolderIsNotAFolder() throws IOException {
        try {
            Files.createSymbolicLink(rootDir.resolve("out-link"), rootDir.resolve("out"));
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            org.junit.jupiter.api.Assumptions.abort("this system does not let a test make a link");
        }
        StoredIntegration viaLink = new StoredIntegration(IntegrationConfig.folderExport(ENTITY, "PRODUCT_A",
                "SFTP export", FolderTarget.of("/out-link")).withSftp(sftp()), 1, "admin", Instant.now());
        AttemptResult r = send(viaLink, "PKG-15");
        assertEquals(IntegrationCode.INT_FOLDER_NOT_FOUND, r.code(), r.toString());
        assertEquals(List.of(), names(rootDir.resolve("out")));
    }

    @Test
    void healthAndTheTestActionLeaveNothingBehind() throws IOException {
        HealthResult h = exporter(LOCAL).health(export(sftp()));
        assertEquals(IntegrationCode.INT_HEALTHY, h.code());
        AttemptResult t = exporter(LOCAL).test(export(sftp()), delivery("TEST"));
        assertEquals(Outcome.SENT, t.outcome(), t.toString());
        assertEquals(List.of(), names(rootDir.resolve("out")));
        server.changeHostKey();
        assertEquals(IntegrationCode.INT_SFTP_HOST_KEY_MISMATCH, exporter(LOCAL).health(export(sftp()
                .withHostKeys(List.of(OTHER_FINGERPRINT)))).code());
    }

    @Test
    void aLocalFolderStillUsesTheLocalFiles() throws IOException {
        Path local = Files.createDirectories(tmp.resolve("local"));
        StoredIntegration c = new StoredIntegration(IntegrationConfig.folderExport(ENTITY, "PRODUCT_A", "Local",
                FolderTarget.of(local.toString())), 1, "admin", Instant.now());
        assertEquals(Outcome.SENT, exporter(LOCAL).attempt(c, delivery("PKG-L"), ExportInfo.of(SLOT)).outcome());
        assertTrue(Files.exists(local.resolve("PKG-L/manifest.json")));
    }

    // ---- Watched folder ----

    @Test
    void aDropOnTheServerIsClaimedHandedOverAndArchived() throws IOException {
        Path drop = Files.createDirectories(rootDir.resolve("in/DROP-1"));
        Files.writeString(drop.resolve("contract.pdf"), "%PDF-1.4 made-up contract");
        Files.writeString(drop.resolve("ready.marker"), "");
        Instant old = Instant.now().minus(Duration.ofMinutes(5));
        for (Path p : List.of(drop.resolve("contract.pdf"), drop.resolve("ready.marker"))) {
            Files.setLastModifiedTime(p, java.nio.file.attribute.FileTime.from(old));
        }
        StoredIntegration w = new StoredIntegration(IntegrationConfig.watchedFolder(ENTITY, "PRODUCT_A", "Inbox",
                WatchSource.of("/in", WatchSource.Layout.SUBFOLDER, "ready.marker")
                        .withTriggerType(WatchSource.TriggerType.MARKER)).withSftp(sftp()), 1, "admin", Instant.now());
        List<String> read = new ArrayList<>();
        WatchResult r = new WatchedFolder(locations, LOCAL, Scanning.OFF, Clock.systemUTC()).pass(w, (Drop d) -> {
            for (IntakeFile f : d.files()) {
                try (InputStream in = f.open()) {
                    read.add(f.name() + "=" + new String(in.readAllBytes(), StandardCharsets.UTF_8));
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }
            return IntakeAnswer.TAKEN;
        });
        assertTrue(r.ok(), r.toString());
        assertEquals(1, r.taken());
        assertEquals(List.of("contract.pdf=%PDF-1.4 made-up contract"), read);
        assertFalse(Files.exists(drop));
        assertEquals(1, names(rootDir.resolve("in/_archive")).size());
        assertEquals(IntegrationCode.INT_HEALTHY,
                new WatchedFolder(locations, LOCAL, Scanning.OFF, Clock.systemUTC()).health(w).code());
    }

    @Test
    void aWatchedFolderOnADownServerStopsThePassWithCantConnect() {
        StoredIntegration w = new StoredIntegration(IntegrationConfig.watchedFolder(ENTITY, "PRODUCT_A", "Inbox",
                WatchSource.of("/in", WatchSource.Layout.SUBFOLDER, "ready.marker")
                        .withTriggerType(WatchSource.TriggerType.MARKER)).withSftp(sftp()), 1, "admin", Instant.now());
        server.down();
        WatchResult r = new WatchedFolder(locations, LOCAL, Scanning.OFF, Clock.systemUTC()).pass(w,
                d -> IntakeAnswer.TAKEN);
        assertEquals(IntegrationCode.INT_CANT_CONNECT, r.failure().code());
    }

    // ---- The JVM ----

    @Test
    void theJvmsSecurityProvidersAreNotChanged() {
        send(sftp(), "PKG-P");
        assertEquals(providersBefore, Arrays.asList(Security.getProviders()));
        assertNull(Security.getProvider("BC"));
    }

    @Test
    void anAppWithoutTheSftpModuleRefusesAnSftpFolder() {
        AttemptResult r = new FolderExport(LOCAL, FileLocations.local(), Clock.systemUTC())
                .attempt(export(sftp()), delivery("PKG-N"), ExportInfo.of(SLOT));
        assertEquals(IntegrationCode.INT_SFTP_NOT_INSTALLED, r.code());
    }
}
