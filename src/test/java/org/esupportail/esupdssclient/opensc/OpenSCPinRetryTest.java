package org.esupportail.esupdssclient.opensc;

import eu.europa.esig.dss.enumerations.DigestAlgorithm;
import eu.europa.esig.dss.model.DSSException;
import eu.europa.esig.dss.model.SignatureValue;
import eu.europa.esig.dss.model.ToBeSigned;
import eu.europa.esig.dss.token.DSSPrivateKeyEntry;
import eu.europa.esig.dss.token.SignatureTokenConnection;
import org.esupportail.esupdssclient.CancelledOperationException;
import org.esupportail.esupdssclient.api.EsupDSSClientPasswordInputCallback;
import org.esupportail.esupdssclient.api.PinRetryException;
import org.esupportail.esupdssclient.api.PinStatus;
import org.junit.Test;

import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

public class OpenSCPinRetryTest {
    @Test
    public void retriesSameSignatureAndClearsFailedSecrets() {
        Fixture fixture = new Fixture(5, 2);
        assertSame(fixture.signature, fixture.sign());
        assertEquals(3, fixture.prompts.get());
        verify(fixture.callback, times(2)).retryPin(any());
        for (KeyStore.PasswordProtection password : fixture.passwords.subList(0, 2)) {
            assertThrows(IllegalStateException.class, password::getPassword);
        }
        fixture.proxy.close();
        assertThrows(IllegalStateException.class, fixture.passwords.get(2)::getPassword);
    }

    @Test
    public void stopsAfterTwoFailuresWhenOneAttemptRemains() {
        Fixture fixture = new Fixture(3, 2);
        PinRetryException error = assertThrows(PinRetryException.class, fixture::sign);
        assertEquals("signing.pin.too_many", error.getMessageKey());
        assertEquals(2, fixture.prompts.get());
        verify(fixture.callback, times(1)).retryPin(any());
        fixture.proxy.close();
    }

    @Test
    public void permitsRemainingAttemptAfterFirstFailure() {
        Fixture fixture = new Fixture(2, 1);
        assertSame(fixture.signature, fixture.sign());
        assertEquals(2, fixture.prompts.get());
        fixture.proxy.close();
    }

    @Test
    public void newSessionCanUseLastAttemptAfterPreviousSessionStopped() {
        Fixture fixture = new Fixture(3, 2);
        assertThrows(PinRetryException.class, fixture::sign);
        fixture.proxy.close();
        fixture.failures.set(0);
        fixture.attempts.set(0);
        assertSame(fixture.signature, fixture.sign());
        assertEquals(3, fixture.prompts.get());
        fixture.proxy.close();
    }

    @Test
    public void lockedPinStopsImmediately() {
        Fixture fixture = new Fixture(1, 1);
        PinRetryException error = assertThrows(PinRetryException.class, fixture::sign);
        assertEquals("signing.pin.locked", error.getMessageKey());
        assertEquals(1, fixture.prompts.get());
        verify(fixture.callback, never()).retryPin(any());
        fixture.proxy.close();
    }

    @Test
    public void finalTryFlagStopsEvenWhenExactCountIsUnavailable() {
        Fixture fixture = new Fixture(3, 2);
        fixture.exactCount = false;
        assertThrows(PinRetryException.class, fixture::sign);
        assertEquals(2, fixture.prompts.get());
        fixture.proxy.close();
    }

    @Test
    public void otherErrorsAreNeverRetried() {
        Fixture fixture = new Fixture(5, 1);
        fixture.errorCode = "Device removed";
        assertThrows(DSSException.class, fixture::sign);
        assertEquals(1, fixture.prompts.get());
        verify(fixture.callback, never()).retryPin(any());
        fixture.proxy.close();
    }

    @Test
    public void userCanCancelNextPrompt() {
        Fixture fixture = new Fixture(5, 1);
        when(fixture.callback.getPassword()).thenReturn("1234".toCharArray())
                .thenThrow(new CancelledOperationException());
        assertThrows(CancelledOperationException.class, fixture::sign);
        assertEquals(1, fixture.attempts.get());
        fixture.proxy.close();
    }

    @Test
    public void nextPromptWaitsForDeviceStatusRead() throws Exception {
        Fixture fixture = new Fixture(5, 1);
        java.util.concurrent.CountDownLatch reading = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        fixture.reading = reading;
        fixture.release = release;
        java.util.concurrent.CompletableFuture<SignatureValue> signing = java.util.concurrent.CompletableFuture.supplyAsync(fixture::sign);
        try {
            assertTrue(reading.await(2, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1, fixture.prompts.get());
            assertEquals(1, fixture.attempts.get());
            verify(fixture.callback, never()).retryPin(any());
            release.countDown();
            assertSame(fixture.signature, signing.get(3, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(2, fixture.prompts.get());
        } finally {
            release.countDown();
            fixture.proxy.close();
        }
    }

    @Test
    public void unavailableDeviceStatusPreventsAnotherAttempt() {
        Fixture fixture = new Fixture(5, 1);
        fixture.unknownStatus = true;
        PinRetryException error = assertThrows(PinRetryException.class, fixture::sign);
        assertEquals("signing.pin.status_unavailable", error.getMessageKey());
        assertEquals(1, fixture.prompts.get());
        verify(fixture.callback, never()).retryPin(any());
        fixture.proxy.close();
    }

    private static class Fixture {
        private final EsupDSSClientPasswordInputCallback callback = mock(EsupDSSClientPasswordInputCallback.class);
        private final DSSPrivateKeyEntry key = mock(DSSPrivateKeyEntry.class);
        private final ToBeSigned value = new ToBeSigned(new byte[] { 1 });
        private final SignatureValue signature = new SignatureValue();
        private final AtomicInteger prompts = new AtomicInteger();
        private final AtomicInteger attempts = new AtomicInteger();
        private final AtomicInteger failures;
        private final AtomicInteger remaining;
        private final AtomicReference<PinStatus> status;
        private final List<KeyStore.PasswordProtection> passwords = new ArrayList<>();
        private final OpenSCProductAdapter.OpenSCTokenProxy proxy;
        private boolean exactCount = true;
        private boolean unknownStatus;
        private java.util.concurrent.CountDownLatch reading;
        private java.util.concurrent.CountDownLatch release;
        private String errorCode = "CKR_PIN_INCORRECT";

        private Fixture(int remaining, int failures) {
            this.remaining = new AtomicInteger(remaining);
            this.failures = new AtomicInteger(failures);
            status = new AtomicReference<>(new PinStatus(remaining, PinStatus.State.UNKNOWN));
            when(callback.getPassword()).thenAnswer(invocation -> {
                prompts.incrementAndGet();
                return "1234".toCharArray();
            });
            when(callback.retryPin(any())).thenReturn(true);
            OpenSCSignatureToken token = mock(OpenSCSignatureToken.class);
            when(token.readPinStatus(key)).thenAnswer(invocation -> {
                if (attempts.get() > 0 && !Thread.currentThread().getName().equals("signing-pin-status") && reading != null) {
                    reading.countDown();
                    assertTrue(release.await(3, java.util.concurrent.TimeUnit.SECONDS));
                }
                return status.get();
            });
            proxy = new OpenSCProductAdapter.OpenSCTokenProxy(callback, password -> {
                if (password == null) {
                    return token;
                }
                passwords.add(password);
                SignatureTokenConnection connection = mock(SignatureTokenConnection.class);
                when(connection.sign(value, DigestAlgorithm.SHA256, key)).thenAnswer(invocation -> {
                    if (attempts.getAndIncrement() < this.failures.get()) {
                        int count = this.remaining.decrementAndGet();
                        PinStatus.State state = PinStatus.State.UNKNOWN;
                        if (count == 1) {
                            state = PinStatus.State.FINAL_TRY;
                        } else if (count == 0) {
                            state = PinStatus.State.LOCKED;
                        }
                        if (unknownStatus) {
                            status.set(new PinStatus(null, PinStatus.State.UNKNOWN));
                        } else if (exactCount) {
                            status.set(new PinStatus(count, state));
                        } else {
                            if (count > 1) {
                                state = PinStatus.State.COUNT_LOW;
                            }
                            status.set(new PinStatus(null, state));
                        }
                        throw new DSSException(errorCode);
                    }
                    return signature;
                });
                return connection;
            });
        }

        private SignatureValue sign() {
            proxy.getKeys();
            return proxy.sign(value, DigestAlgorithm.SHA256, key);
        }
    }
}
