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
	public void closesOnlyAuthenticatedAssociationAndOnlyOnce() throws Exception {
		DssClientConnectionManager manager = new DssClientConnectionManager(null, mock(UserPreferences.class), null);
		services(manager).put("device", mock(DssClientWebSocketService.class));
		services(manager).put("other", mock(DssClientWebSocketService.class));
		DssClientPromptWindow first = mock(DssClientPromptWindow.class);
		DssClientPromptWindow other = mock(DssClientPromptWindow.class);
		manager.watchApprovalWindow("device", first);
		manager.watchApprovalWindow("other", other);
		updateStatus(manager, "device", DssClientConnectionManager.ConnectionStatus.CONNECTED);
		updateStatus(manager, "device", DssClientConnectionManager.ConnectionStatus.CONNECTED);
		verify(first, times(1)).closeApprovalCode();
		verify(other, never()).closeApprovalCode();
	}

	@Test
	public void ignoresWindowAlreadyHidden() throws Exception {
		DssClientConnectionManager manager = new DssClientConnectionManager(null, mock(UserPreferences.class), null);
		services(manager).put("device", mock(DssClientWebSocketService.class));
		DssClientPromptWindow window = mock(DssClientPromptWindow.class);
		org.mockito.ArgumentCaptor<Runnable> hidden = org.mockito.ArgumentCaptor.forClass(Runnable.class);
		manager.watchApprovalWindow("device", window);
		verify(window).setOnApprovalHidden(hidden.capture());
		hidden.getValue().run();
		updateStatus(manager, "device", DssClientConnectionManager.ConnectionStatus.CONNECTED);
		verify(window, never()).closeApprovalCode();
	}

	@Test
	public void closesAfterReconnectionAndHandlesAuthenticationBeforeRegistration() throws Exception {
		DssClientConnectionManager manager = new DssClientConnectionManager(null, mock(UserPreferences.class), null);
		services(manager).put("device", mock(DssClientWebSocketService.class));
		DssClientPromptWindow window = mock(DssClientPromptWindow.class);
		manager.watchApprovalWindow("device", window);
		updateStatus(manager, "device", DssClientConnectionManager.ConnectionStatus.WAITING_APPROVAL);
		updateStatus(manager, "device", DssClientConnectionManager.ConnectionStatus.DISCONNECTED);
		updateStatus(manager, "device", DssClientConnectionManager.ConnectionStatus.CONNECTING);
		verify(window, never()).closeApprovalCode();
		updateStatus(manager, "device", DssClientConnectionManager.ConnectionStatus.CONNECTED);
		verify(window).closeApprovalCode();
		DssClientPromptWindow lateWindow = mock(DssClientPromptWindow.class);
		manager.watchApprovalWindow("device", lateWindow);
		verify(lateWindow).closeApprovalCode();
	}

	private void updateStatus(DssClientConnectionManager manager, String deviceId,
			DssClientConnectionManager.ConnectionStatus status) throws Exception {
		java.lang.reflect.Method method = DssClientConnectionManager.class.getDeclaredMethod(
				"updateStatus", String.class, DssClientConnectionManager.ConnectionStatus.class);
		method.setAccessible(true);
		method.invoke(manager, deviceId, status);
	}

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

	@Test
	public void refreshAndStopCallServicesAndListenersOutsideManagerLock() throws Exception {
		UserPreferences preferences = mock(UserPreferences.class);
		DssClientConnectionManager manager = new DssClientConnectionManager(null, preferences, null);
		DssClientWebSocketService service = mock(DssClientWebSocketService.class);
		services(manager).put(association.getDeviceId(), service);
		when(preferences.getDssClientAssociations()).thenReturn(java.util.List.of(association));
		doAnswer(invocation -> {
			assertFalse("connect must not hold the manager lock", Thread.holdsLock(manager));
			return null;
		}).when(service).connect();
		doAnswer(invocation -> {
			assertFalse("stop must not hold the manager lock", Thread.holdsLock(manager));
			assertTrue(services(manager).isEmpty());
			return null;
		}).when(service).stop();
		manager.addListener(() -> assertFalse("listener must not hold the manager lock", Thread.holdsLock(manager)));

		manager.startIfConfigured();
		manager.stop();

		verify(service).connect();
		verify(service).stop();
	}

	@Test
	public void refreshStopsRemovedServiceOutsideManagerLock() throws Exception {
		UserPreferences preferences = mock(UserPreferences.class);
		DssClientConnectionManager manager = new DssClientConnectionManager(null, preferences, null);
		DssClientWebSocketService service = mock(DssClientWebSocketService.class);
		services(manager).put(association.getDeviceId(), service);
		when(preferences.getDssClientAssociations()).thenReturn(java.util.List.of());
		doAnswer(invocation -> {
			assertFalse(Thread.holdsLock(manager));
			assertTrue(services(manager).isEmpty());
			return null;
		}).when(service).stop();

		manager.refreshConnections();

		verify(service).stop();
		verify(service, never()).connect();
	}

	@Test
	public void statusCallbackNotifiesOutsideManagerLock() throws Exception {
		DssClientConnectionManager manager = new DssClientConnectionManager(null, mock(UserPreferences.class), null);
		services(manager).put(association.getDeviceId(), mock(DssClientWebSocketService.class));
		Runnable listener = mock(Runnable.class);
		doAnswer(invocation -> {
			assertFalse(Thread.holdsLock(manager));
			assertTrue(manager.hasConnectedAssociation());
			return null;
		}).when(listener).run();
		manager.addListener(listener);
		java.lang.reflect.Method method = DssClientConnectionManager.class.getDeclaredMethod(
				"updateStatus", String.class, DssClientConnectionManager.ConnectionStatus.class);
		method.setAccessible(true);

		method.invoke(manager, association.getDeviceId(), DssClientConnectionManager.ConnectionStatus.CONNECTED);

		verify(listener).run();
	}

	@SuppressWarnings("unchecked")
	private Map<String, DssClientWebSocketService> services(DssClientConnectionManager manager) throws Exception {
		Field field = DssClientConnectionManager.class.getDeclaredField("services");
		field.setAccessible(true);
		return (Map<String, DssClientWebSocketService>) field.get(manager);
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
			assertFalse(Thread.holdsLock(manager));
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
