package org.esupportail.esupdssclient.opensc;

import eu.europa.esig.dss.enumerations.DigestAlgorithm;
import eu.europa.esig.dss.enumerations.SignatureAlgorithm;
import eu.europa.esig.dss.model.DSSException;
import eu.europa.esig.dss.model.Digest;
import eu.europa.esig.dss.model.SignatureValue;
import eu.europa.esig.dss.model.ToBeSigned;
import eu.europa.esig.dss.token.DSSPrivateKeyEntry;
import eu.europa.esig.dss.token.PasswordInputCallback;
import eu.europa.esig.dss.token.SignatureTokenConnection;
import org.junit.Test;

import java.security.KeyStore;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;

public class OpenSCTokenProxyTest {

    @Test
    public void publishesRemainingAttemptsAfterSelectionWithoutRequestingPin() throws Exception {
        org.esupportail.esupdssclient.api.EsupDSSClientPasswordInputCallback callback =
                mock(org.esupportail.esupdssclient.api.EsupDSSClientPasswordInputCallback.class);
        OpenSCSignatureToken keyConnection = mock(OpenSCSignatureToken.class);
        DSSPrivateKeyEntry key = mock(DSSPrivateKeyEntry.class);
        org.esupportail.esupdssclient.api.PinStatus state = new org.esupportail.esupdssclient.api.PinStatus(3,
                org.esupportail.esupdssclient.api.PinStatus.State.UNKNOWN);
        org.mockito.Mockito.when(keyConnection.readPinStatus(key)).thenReturn(state);
        OpenSCProductAdapter.OpenSCTokenProxy proxy = new OpenSCProductAdapter.OpenSCTokenProxy(callback,
                password -> keyConnection);
        try {
            proxy.getKeys();
            new OpenSCProductAdapter().publishPinStatus(proxy, key);
            org.mockito.Mockito.verify(callback, org.mockito.Mockito.timeout(2000)).setPinStatus(state);
            org.mockito.Mockito.verify(callback, org.mockito.Mockito.never()).getPassword();
        } finally { proxy.close(); }
    }

	@Test
	public void refreshesDeviceStateBeforePinAndAfterFailedSignature() throws Exception {
		org.esupportail.esupdssclient.api.EsupDSSClientPasswordInputCallback callback =
				mock(org.esupportail.esupdssclient.api.EsupDSSClientPasswordInputCallback.class);
		java.util.concurrent.CountDownLatch statusPublished = new java.util.concurrent.CountDownLatch(1);
		org.mockito.Mockito.doAnswer(invocation -> { statusPublished.countDown(); return null; })
				.when(callback).setPinStatus(org.mockito.ArgumentMatchers.any());
		org.mockito.Mockito.when(callback.getPassword()).thenAnswer(invocation -> {
			org.junit.Assert.assertTrue(statusPublished.await(2, java.util.concurrent.TimeUnit.SECONDS));
			return "1234".toCharArray();
		});
		OpenSCSignatureToken keyConnection = mock(OpenSCSignatureToken.class);
		SignatureTokenConnection authenticated = mock(SignatureTokenConnection.class);
		DSSPrivateKeyEntry key = mock(DSSPrivateKeyEntry.class);
		org.esupportail.esupdssclient.api.PinStatus before = new org.esupportail.esupdssclient.api.PinStatus(3,
				org.esupportail.esupdssclient.api.PinStatus.State.UNKNOWN);
		org.esupportail.esupdssclient.api.PinStatus after = new org.esupportail.esupdssclient.api.PinStatus(2,
				org.esupportail.esupdssclient.api.PinStatus.State.COUNT_LOW);
		org.mockito.Mockito.when(keyConnection.readPinStatus(key)).thenReturn(before, after);
		ToBeSigned value = new ToBeSigned(new byte[] { 1 });
		org.mockito.Mockito.when(authenticated.sign(value, DigestAlgorithm.SHA256, key))
				.thenThrow(new DSSException("CKR_PIN_INCORRECT"));
		OpenSCProductAdapter.OpenSCTokenProxy proxy = new OpenSCProductAdapter.OpenSCTokenProxy(callback, password -> {
			if (password == null) {
				return keyConnection;
			}
			return authenticated;
		});
		proxy.getKeys();
		assertThrows(DSSException.class, () -> proxy.sign(value, DigestAlgorithm.SHA256, key));
		org.mockito.Mockito.verify(callback, org.mockito.Mockito.timeout(2000)).setPinStatus(after);
		org.mockito.InOrder order = org.mockito.Mockito.inOrder(callback);
		order.verify(callback).setPinStatus(before);
		org.mockito.Mockito.verify(callback).getPassword();
		order.verify(callback).setPinStatus(after);
		proxy.close();
	}

	@Test
	public void slowStatusReadDoesNotBlockPinOrSignature() throws Exception {
		org.esupportail.esupdssclient.api.EsupDSSClientPasswordInputCallback callback =
				mock(org.esupportail.esupdssclient.api.EsupDSSClientPasswordInputCallback.class);
		java.util.concurrent.CountDownLatch reading = new java.util.concurrent.CountDownLatch(1);
		java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
		OpenSCSignatureToken token = mock(OpenSCSignatureToken.class);
		org.mockito.Mockito.when(token.readPinStatus(org.mockito.ArgumentMatchers.any())).thenAnswer(invocation -> {
			reading.countDown();
			while (release.getCount() > 0) {
				try { release.await(); } catch (InterruptedException ignored) { }
			}
			return new org.esupportail.esupdssclient.api.PinStatus(3,
					org.esupportail.esupdssclient.api.PinStatus.State.UNKNOWN);
		});
		org.mockito.Mockito.when(callback.getPassword()).thenAnswer(invocation -> {
			org.junit.Assert.assertTrue(reading.await(2, java.util.concurrent.TimeUnit.SECONDS));
			return "1234".toCharArray();
		});
		SignatureTokenConnection authenticated = mock(SignatureTokenConnection.class);
		OpenSCProductAdapter.OpenSCTokenProxy proxy = new OpenSCProductAdapter.OpenSCTokenProxy(callback, password -> {
			if (password == null) { return token; }
			return authenticated;
		});
		try {
			proxy.getKeys();
			java.util.concurrent.CompletableFuture<Void> signing = java.util.concurrent.CompletableFuture.runAsync(() ->
					proxy.sign(new ToBeSigned(new byte[] { 1 }), DigestAlgorithm.SHA256, mock(DSSPrivateKeyEntry.class)));
			signing.get(2, java.util.concurrent.TimeUnit.SECONDS);
			org.junit.Assert.assertEquals(1, release.getCount());
			org.mockito.Mockito.verify(callback, org.mockito.Mockito.never()).setPinStatus(org.mockito.ArgumentMatchers.any());
		} finally {
			proxy.close();
			release.countDown();
		}
	}

	@Test
	public void requestsPinOnceAndReusesAuthenticatedConnectionUntilClose() {
		AtomicInteger pinRequests = new AtomicInteger();
		PasswordInputCallback callback = () -> {
			pinRequests.incrementAndGet();
			return "1234".toCharArray();
		};
		FakeToken keyConnection = new FakeToken();
		FakeToken authenticatedConnection = new FakeToken();
		AtomicReference<KeyStore.PasswordProtection> passwordProtection = new AtomicReference<>();
		AtomicInteger keyConnectionsCreated = new AtomicInteger();
		AtomicInteger authenticatedConnectionsCreated = new AtomicInteger();
		OpenSCProductAdapter.OpenSCTokenProxy proxy = new OpenSCProductAdapter.OpenSCTokenProxy(callback, password -> {
			if (password == null) {
				keyConnectionsCreated.incrementAndGet();
				return keyConnection;
			}
			authenticatedConnectionsCreated.incrementAndGet();
			passwordProtection.set(password);
			return authenticatedConnection;
		});
		DSSPrivateKeyEntry key = mock(DSSPrivateKeyEntry.class);

		proxy.getKeys();
		proxy.sign(new ToBeSigned(new byte[] { 1 }), DigestAlgorithm.SHA256, key);
		proxy.sign(new ToBeSigned(new byte[] { 2 }), DigestAlgorithm.SHA256, key);

		assertEquals(1, pinRequests.get());
		assertEquals(1, keyConnection.getKeysCalls);
		assertEquals(2, authenticatedConnection.signCalls);
		assertEquals(1, keyConnectionsCreated.get());
		assertEquals(1, authenticatedConnectionsCreated.get());

		KeyStore.PasswordProtection firstPasswordProtection = passwordProtection.get();
		proxy.close();

		assertEquals(1, keyConnection.closeCalls);
		assertEquals(1, authenticatedConnection.closeCalls);
		assertThrows(IllegalStateException.class, firstPasswordProtection::getPassword);

		proxy.getKeys();
		proxy.sign(new ToBeSigned(new byte[] { 3 }), DigestAlgorithm.SHA256, key);

		assertEquals(2, pinRequests.get());
		assertEquals(2, keyConnectionsCreated.get());
		assertEquals(2, authenticatedConnectionsCreated.get());
		proxy.close();
	}

	private static class FakeToken implements SignatureTokenConnection {

		private int getKeysCalls;
		private int signCalls;
		private int closeCalls;

		@Override
		public void close() {
			closeCalls++;
		}

		@Override
		public List<DSSPrivateKeyEntry> getKeys() throws DSSException {
			getKeysCalls++;
			return Collections.emptyList();
		}

		@Override
		public SignatureValue sign(ToBeSigned toBeSigned, DigestAlgorithm digestAlgorithm,
				DSSPrivateKeyEntry keyEntry) throws DSSException {
			signCalls++;
			return new SignatureValue(SignatureAlgorithm.RSA_SHA256, toBeSigned.getBytes());
		}

		@Override
		public SignatureValue sign(ToBeSigned toBeSigned, SignatureAlgorithm signatureAlgorithm,
				DSSPrivateKeyEntry keyEntry) throws DSSException {
			signCalls++;
			return new SignatureValue(signatureAlgorithm, toBeSigned.getBytes());
		}

		@Override
		public SignatureValue signDigest(Digest digest, DSSPrivateKeyEntry keyEntry) throws DSSException {
			throw new UnsupportedOperationException();
		}

		@Override
		public SignatureValue signDigest(Digest digest, SignatureAlgorithm signatureAlgorithm,
				DSSPrivateKeyEntry keyEntry) throws DSSException {
			throw new UnsupportedOperationException();
		}
	}
}
