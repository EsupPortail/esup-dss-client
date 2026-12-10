package org.esupportail.esupdssclient.dssclient;

import org.esupportail.esupdssclient.UserPreferences;
import org.esupportail.esupdssclient.api.EsupDSSClientAPI;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;
import static org.mockito.Mockito.*;

public class DssClientConnectionManagerTest {
	@Test
	@SuppressWarnings("unchecked")
	public void trayIsConnectedOnlyWhileAtLeastOneAssociationIsAuthenticated() throws Exception {
		DssClientConnectionManager manager = new DssClientConnectionManager(null, mock(UserPreferences.class), null);
		Field field = DssClientConnectionManager.class.getDeclaredField("statuses");
		field.setAccessible(true);
		Map<String, DssClientConnectionManager.ConnectionStatus> statuses =
				(Map<String, DssClientConnectionManager.ConnectionStatus>) field.get(manager);
		assertFalse(manager.hasConnectedAssociation());
		for (DssClientConnectionManager.ConnectionStatus status : DssClientConnectionManager.ConnectionStatus.values()) {
			statuses.put("first", status);
			assertEquals(status == DssClientConnectionManager.ConnectionStatus.CONNECTED, manager.hasConnectedAssociation());
		}
		statuses.put("second", DssClientConnectionManager.ConnectionStatus.CONNECTED);
		assertTrue(manager.hasConnectedAssociation());
		statuses.remove("second");
		assertFalse(manager.hasConnectedAssociation());
		statuses.put("first", DssClientConnectionManager.ConnectionStatus.CONNECTED);
		manager.stop();
		assertFalse(manager.hasConnectedAssociation());
	}

	private final DssClientAssociation association = new DssClientAssociation(
			"https://signature.example.org", "device", "secret", "wss://signature.example.org/dss-client/ws");

	@Test
	public void forgetRequiresFailedRevocation() {
		UserPreferences preferences = mock(UserPreferences.class);
		DssClientConnectionManager manager = new DssClientConnectionManager(null, preferences, null);

		manager.forgetAssociation(association);

		verify(preferences, never()).removeDssClientAssociation(anyString());
	}

	@Test
	public void failedRevocationCanBeForgottenLocallyWithoutAnotherServerRequest() throws Exception {
		UserPreferences preferences = mock(UserPreferences.class);
		EsupDSSClientAPI api = mock(EsupDSSClientAPI.class);
		when(api.getAppConfig()).thenThrow(new IllegalStateException("Revocation unavailable"));
		DssClientConnectionManager manager = new DssClientConnectionManager(api, preferences, null);
		CountDownLatch failed = new CountDownLatch(1);
		manager.addListener(() -> {
			if (manager.getStatus(association.getDeviceId()) == DssClientConnectionManager.ConnectionStatus.REVOCATION_FAILED) {
				failed.countDown();
			}
		});
		manager.revokeAssociation(association);
		assertTrue("Revocation should fail", failed.await(5, TimeUnit.SECONDS));
		verify(preferences, never()).removeDssClientAssociation(anyString());
		Runnable listener = mock(Runnable.class);
		manager.addListener(listener);

		manager.forgetAssociation(association);

		verify(preferences).removeDssClientAssociation(association.getDeviceId());
		verify(api).getAppConfig();
		verify(listener).run();
		assertEquals(DssClientConnectionManager.ConnectionStatus.DISCONNECTED,
				manager.getStatus(association.getDeviceId()));
	}
}
