package com.documentplatform.outbound;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 1.4.0 item 4: the internal hosts an installation names one by one, and the union of the refusals the platform and an
 * app kept apart (nothing either refused before is allowed now). Made-up names, a fixed resolver.
 */
class AddressGuardHostsTest {

    private static final Map<String, String> DNS = Map.of(
            "erp.corp.example", "10.20.30.40",
            "other.corp.example", "10.20.30.41",
            "sneaky.corp.example", "169.254.169.254",
            "public.example", "93.184.216.34",
            "localhost", "127.0.0.1",
            "self.corp.example", "127.0.1.1",
            "self6.corp.example", "::1",
            "mapped.corp.example", "::ffff:127.0.0.1",
            "compat.corp.example", "::127.0.0.1");

    private static InetAddress[] resolve(String host) throws UnknownHostException {
        String a = DNS.get(host);
        if (a == null) {
            if (host.matches("[0-9.]+")) return new InetAddress[] {InetAddress.getByName(host)};
            throw new UnknownHostException("made-up");
        }
        return new InetAddress[] {InetAddress.getByName(a)};
    }

    private static final AddressGuard.Resolver FIXED = AddressGuardHostsTest::resolve;

    private static AddressGuard guard(List<String> hosts) {
        return AddressGuard.forInstallation(Installation.onPremises(), hosts, FIXED);
    }

    private static Optional<OutboundCode> check(AddressGuard g, String host) {
        return g.check(host, false);
    }

    @Test
    void aNamedHostMayBeInternalAndNoOtherIs() {
        AddressGuard g = guard(List.of("ERP.corp.example.", " erp.corp.example "));
        assertEquals(Optional.empty(), check(g, "erp.corp.example"));
        assertEquals(Optional.empty(), check(g, "ERP.Corp.Example."));
        assertEquals(Optional.of(OutboundCode.OUT_ADDRESS_BLOCKED), check(g, "other.corp.example"));
        assertEquals(Optional.of(OutboundCode.OUT_ADDRESS_BLOCKED), check(g, "10.20.30.40"),
                "allowed by name only, never by its address");
        assertEquals(Optional.empty(), check(g, "public.example"));
    }

    @Test
    void aWrittenAddressInTheListAllowsNothing() {
        AddressGuard g = guard(List.of("10.20.30.40", "[fd00::1]", "::1", "0x0a141e28"));
        assertEquals(Optional.of(OutboundCode.OUT_ADDRESS_BLOCKED), check(g, "10.20.30.40"));
        assertEquals(Optional.of(OutboundCode.OUT_ADDRESS_BLOCKED), check(g, "erp.corp.example"));
    }

    @Test
    void cloudMetadataStaysRefusedForANamedHost() {
        AddressGuard g = guard(List.of("sneaky.corp.example", "metadata.google.internal"));
        assertEquals(Optional.of(OutboundCode.OUT_ADDRESS_BLOCKED), check(g, "sneaky.corp.example"));
        assertEquals(Optional.of(OutboundCode.OUT_ADDRESS_BLOCKED), check(g, "metadata.google.internal"));
    }

    /** Naming a host never reaches the machine itself. */
    @Test
    void localhostMayNotBeNamed() {
        assertEquals(Optional.of(OutboundCode.OUT_ADDRESS_BLOCKED), check(guard(List.of()), "localhost"));
        for (String name : new String[] {"localhost", "LOCALHOST.", "app.localhost"}) {
            assertThrows(IllegalArgumentException.class, () -> guard(List.of("erp.corp.example", name)), name);
        }
    }

    @Test
    void aNamedHostThatResolvesToThisMachineIsRefused() {
        for (String self : new String[] {"self.corp.example", "self6.corp.example", "mapped.corp.example",
                "compat.corp.example"}) {
            assertEquals(Optional.of(OutboundCode.OUT_ADDRESS_BLOCKED), check(guard(List.of(self)), self), self);
        }
        assertEquals(Optional.empty(), check(guard(List.of("erp.corp.example")), "erp.corp.example"));
    }

    @Test
    void anInstallationThatAllowsInternalAddressesStillReachesThisMachine() {
        AddressGuard all = AddressGuard.forInstallation(Installation.onPremises().withInternalAddresses(true),
                List.of("self.corp.example"), FIXED);
        assertEquals(Optional.empty(), check(all, "self.corp.example"));
        assertEquals(Optional.empty(), check(all, "localhost"));
    }

    @Test
    void theHostedServiceTakesNoInternalHosts() {
        assertThrows(IllegalArgumentException.class,
                () -> AddressGuard.forInstallation(Installation.hostedService(), List.of("erp.corp.example"), FIXED));
        AddressGuard none = AddressGuard.forInstallation(Installation.hostedService(), List.of(), FIXED);
        assertEquals(Optional.of(OutboundCode.OUT_ADDRESS_BLOCKED), check(none, "erp.corp.example"));
    }

    @Test
    void anInstallationThatAllowsInternalAddressesStillDoes() {
        AddressGuard all = AddressGuard.forInstallation(Installation.onPremises().withInternalAddresses(true), List.of(),
                FIXED);
        assertEquals(Optional.empty(), check(all, "other.corp.example"));
    }

    /** What the app refused and the platform did not: refused for every caller now. */
    @Test
    void theUnionOfBothRefusalLists() throws Exception {
        AddressGuard strict = new AddressGuard(false);
        for (String address : new String[] {"192.0.0.8", "192.0.0.170", "240.0.0.1", "250.1.2.3", "254.255.255.254"}) {
            assertEquals(Optional.of(OutboundCode.OUT_ADDRESS_BLOCKED), strict.check(address, false), address);
            assertTrue(AddressGuard.internal(InetAddress.getByName(address)), address);
        }
        assertEquals(Optional.of(OutboundCode.OUT_ADDRESS_BLOCKED), new AddressGuard(true).check("metadata.azure.com", false));
        assertEquals(Optional.of(OutboundCode.OUT_ADDRESS_BLOCKED), new AddressGuard(true).check("METADATA.AZURE.COM.", false));
        // What the platform refused already stays refused.
        assertEquals(Optional.of(OutboundCode.OUT_ADDRESS_BLOCKED), strict.check("198.18.0.1", false));
        assertEquals(Optional.of(OutboundCode.OUT_ADDRESS_BLOCKED), new AddressGuard(true).check("169.254.169.254", false));
        assertEquals(Optional.of(OutboundCode.OUT_ADDRESS_BLOCKED), new AddressGuard(true).check("::ffff:169.254.169.254", false));
        // Neighbours stay public.
        assertEquals(Optional.empty(), strict.check("192.0.1.1", false));
        assertEquals(Optional.empty(), strict.check("223.255.255.254", false));
    }
}
