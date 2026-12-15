package org.esupportail.esupdssclient.opensc;

import org.esupportail.esupdssclient.api.PinStatus;
import org.junit.Test;
import static org.junit.Assert.*;

public class OpenSCPinStatusTest {
    private final String keys = "Private RSA Key [Signing]\n\tID : 0001\n\tAuth ID : 83\n";
    private final String pins = "PIN [PIN]\n\tID : 11\n\tTries left : 5\n"
            + "PIN [Digital Signature PIN]\n\tID : 83\n\tTries left : 3\n";

    @Test
    public void mapsVirtualSigningSlotToPhysicalReader() {
        String slots = "Slot 1 (0x1): Reader (serial) 00 00\n"
                + "Slot 8 (0x11): Reader (serial) 00 00 (Digital Signature Pin)\n";
        assertEquals("Reader (serial) 00 00", OpenSCPinStatus.readerName(slots, "0x11"));
        assertEquals("Reader (serial) 00 00", OpenSCPinStatus.readerName(slots, "0x1"));
    }

    @Test
    public void verifiesCertificateAndFallsBackWhenPkcs15IsUnavailable() throws Exception {
        OpenSCSignatureToken token = org.mockito.Mockito.mock(OpenSCSignatureToken.class,
                org.mockito.Mockito.CALLS_REAL_METHODS);
        set(token, "slot", " --slot 0x4");
        set(token, "module", " --module driver");
        set(token, "resolvedId", "vendor-object-id");
        String slots = "Slot 1 (0x4): Reader\n token flags : user PIN count low\n";
        org.mockito.Mockito.doReturn(slots.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .when(token).launchProcess("pkcs11-tool --list-slots --module driver", false);
        byte[] certificate;
        try (java.io.InputStream input = getClass().getResourceAsStream("/dummy-cert.pem")) {
            certificate = input.readAllBytes();
        }
        eu.europa.esig.dss.token.DSSPrivateKeyEntry key = org.mockito.Mockito.mock(eu.europa.esig.dss.token.DSSPrivateKeyEntry.class);
        org.mockito.Mockito.when(key.getCertificate()).thenReturn(eu.europa.esig.dss.spi.DSSUtils.loadCertificate(certificate));
        String certCommand = "pkcs15-tool --read-certificate \"0001\" --reader \"Reader\"";
        org.mockito.Mockito.doReturn(certificate).when(token).launchProcess(certCommand, false);
        org.mockito.Mockito.doReturn((keys + pins).getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .when(token).launchProcess("pkcs15-tool --list-keys --list-pins --reader \"Reader\"", false);
        assertEquals(Integer.valueOf(3), token.readPinStatus(key).getRemaining());
        org.mockito.Mockito.doThrow(new eu.europa.esig.dss.model.DSSException("Unavailable"))
                .when(token).launchProcess(certCommand, false);
        assertNull(token.readPinStatus(key).getRemaining());
        assertEquals(PinStatus.State.COUNT_LOW, token.readPinStatus(key).getState());
        org.mockito.Mockito.doReturn(certificate).when(token).launchProcess(certCommand, false);
        org.mockito.Mockito.when(key.getCertificate()).thenReturn(null);
        assertNull(token.readPinStatus(key).getRemaining());
    }

    @Test
    public void nativeAndOpenScModulesReportTheSameSelectedKeyCounter() throws Exception {
        byte[] certificate;
        try (java.io.InputStream input = getClass().getResourceAsStream("/dummy-cert.pem")) {
            certificate = input.readAllBytes();
        }
        eu.europa.esig.dss.token.DSSPrivateKeyEntry key = org.mockito.Mockito.mock(eu.europa.esig.dss.token.DSSPrivateKeyEntry.class);
        org.mockito.Mockito.when(key.getCertificate()).thenReturn(eu.europa.esig.dss.spi.DSSUtils.loadCertificate(certificate));
        for (String driver : new String[] { "native", "opensc" }) {
            OpenSCSignatureToken token = org.mockito.Mockito.mock(OpenSCSignatureToken.class,
                    org.mockito.Mockito.CALLS_REAL_METHODS);
            set(token, "slot", " --slot 0x1");
            set(token, "module", " --module " + driver);
            set(token, "resolvedId", driver + "-object-id");
            org.mockito.Mockito.doReturn("Slot 1 (0x1): Reader\n token flags : PIN initialized\n".getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    .when(token).launchProcess("pkcs11-tool --list-slots --module " + driver, false);
            org.mockito.Mockito.doReturn(certificate).when(token)
                    .launchProcess("pkcs15-tool --read-certificate \"0001\" --reader \"Reader\"", false);
            String metadataCommand = "pkcs15-tool --list-keys --list-pins --reader \"Reader\"";
            for (int remaining : new int[] { 5, 4, 5 }) {
                String metadata = keys.replace("Auth ID : 83", "Auth ID : 11")
                        + pins.replace("left : 5", "left : " + remaining);
                org.mockito.Mockito.doReturn(metadata.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                        .when(token).launchProcess(metadataCommand, false);
                assertEquals(driver, Integer.valueOf(remaining), token.readPinStatus(key).getRemaining());
            }
        }
    }

    private void set(OpenSCSignatureToken token, String name, String value) throws Exception {
        java.lang.reflect.Field field = OpenSCSignatureToken.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(token, value);
    }

    @Test
    public void selectsAuthenticationIdRatherThanFirstPin() {
        assertEquals(Integer.valueOf(3), OpenSCPinStatus.remaining(keys, pins, "00:01"));
        assertEquals(Integer.valueOf(0), OpenSCPinStatus.remaining(keys, pins.replace("left : 3", "left : 0"), "0001"));
    }

    @Test
    public void unknownAndAmbiguousAssociationsHaveNoCount() {
        assertNull(OpenSCPinStatus.remaining(keys, pins, "02"));
        assertNull(OpenSCPinStatus.remaining(keys + keys, pins, "0001"));
        assertNull(OpenSCPinStatus.remaining(keys, pins + pins, "0001"));
        assertNull(OpenSCPinStatus.remaining(keys, pins.replace("left : 3", "left : -1"), "0001"));
        assertNull(OpenSCPinStatus.remaining(keys.replace("Auth ID : 83", "Auth ID : 99"), pins, "0001"));
    }

    @Test
    public void isolatesSelectedSlotAndPrioritizesLockedState() {
        String slots = "Slot 0 (0x0): First\n token flags : user PIN locked\n"
                + "Slot 1 (0x1): Second\n token flags : final user PIN try\n";
        assertEquals(PinStatus.State.FINAL_TRY, OpenSCPinStatus.flags(OpenSCPinStatus.slotBlock(slots, "0x1")).getState());
        assertEquals(PinStatus.State.LOCKED, OpenSCPinStatus.flags("user PIN count low, final user PIN try, user PIN locked").getState());
        assertEquals(PinStatus.State.COUNT_LOW, OpenSCPinStatus.flags("user PIN count low").getState());
        assertEquals(PinStatus.State.UNKNOWN, OpenSCPinStatus.flags("PIN initialized").getState());
    }
}
