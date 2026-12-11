package org.esupportail.esupdssclient.dssclient;

import org.esupportail.esupdssclient.i18n.I18n;
import org.esupportail.esupdssclient.StandaloneUIDisplay;
import org.esupportail.esupdssclient.UserPreferences;
import org.esupportail.esupdssclient.api.EsupDSSClientAPI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

public class DssClientConnectionManager {

	private static final Logger logger = LoggerFactory.getLogger(DssClientConnectionManager.class);

	public enum ConnectionStatus {
		CONNECTING("association.status.connecting"),
		WAITING_APPROVAL("association.status.waiting_approval"),
		CONNECTED("association.status.connected"),
		DISCONNECTED("association.status.disconnected"),
		WEBSOCKET_CONFIGURATION_ERROR("association.status.websocket_configuration_error"),
		WEBSOCKET_REFUSED("association.status.websocket_refused"),
		REVOKING("association.status.revoking"),
		REVOCATION_FAILED("association.status.revocation_failed");

		private final String label;

		ConnectionStatus(String label) {
			this.label = label;
		}

		public String getLabel() {
			return I18n.text(label);
		}

		public String getHelp() {
			return switch (this) {
			case WEBSOCKET_CONFIGURATION_ERROR -> I18n.text("association.status.websocket_configuration_error.help");
			case WEBSOCKET_REFUSED -> I18n.text("association.status.websocket_refused.help");
			default -> "";
			};
		}
	}

	private final EsupDSSClientAPI api;
	private final UserPreferences preferences;
	private final StandaloneUIDisplay uiDisplay;
	private final DssClientSigningCoordinator signingCoordinator = new DssClientSigningCoordinator();
	private final Map<String, DssClientWebSocketService> services = new ConcurrentHashMap<>();
	private final Map<String, ConnectionStatus> statuses = new ConcurrentHashMap<>();
	private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

	public DssClientConnectionManager(EsupDSSClientAPI api, UserPreferences preferences, StandaloneUIDisplay uiDisplay) {
		this.api = api;
		this.preferences = preferences;
		this.uiDisplay = uiDisplay;
	}

	public synchronized void startIfConfigured() {
		refreshConnections();
	}

	public synchronized void refreshConnections() {
		List<DssClientAssociation> associations = preferences.getDssClientAssociations();
		services.entrySet().removeIf(entry -> {
			boolean removed = associations.stream().noneMatch(association -> association.getDeviceId().equals(entry.getKey()));
			if (removed) {
				entry.getValue().stop();
				statuses.remove(entry.getKey());
			}
			return removed;
		});

		for (DssClientAssociation association : associations) {
			services.computeIfAbsent(association.getDeviceId(), ignored -> createService(association)).connect();
		}
		notifyListeners();
	}

	public void revokeAssociation(DssClientAssociation association) {
		synchronized (this) {
			if (statuses.get(association.getDeviceId()) == ConnectionStatus.REVOKING) {
				return;
			}
			statuses.put(association.getDeviceId(), ConnectionStatus.REVOKING);
			notifyListeners();
		}
		java.util.concurrent.CompletableFuture.runAsync(() -> {
			try {
				new DssClientPairingService(preferences, api.getAppConfig().getApplicationVersion()).revoke(association);
				removeAssociationLocally(association.getDeviceId());
			} catch (Exception e) {
				logger.warn("Unable to revoke DSS client association at {}; local association retained",
						association.getAssociatedUrl(), e);
				if (e instanceof InterruptedException) {
					Thread.currentThread().interrupt();
				}
				statuses.put(association.getDeviceId(), ConnectionStatus.REVOCATION_FAILED);
				notifyListeners();
			}
		});
	}

	public synchronized void forgetAssociation(DssClientAssociation association) {
		if (statuses.get(association.getDeviceId()) != ConnectionStatus.REVOCATION_FAILED) {
			return;
		}
		removeAssociationLocally(association.getDeviceId());
		logger.info("DSS client association forgotten locally at {}", association.getAssociatedUrl());
	}

	private synchronized void removeAssociationLocally(String deviceId) {
		DssClientWebSocketService service = services.remove(deviceId);
		if (service != null) {
			service.stop();
		}
		statuses.remove(deviceId);
		preferences.removeDssClientAssociation(deviceId);
		notifyListeners();
	}

	public ConnectionStatus getStatus(String deviceId) {
		return statuses.getOrDefault(deviceId, ConnectionStatus.DISCONNECTED);
	}

	/** Whether at least one association has an authenticated connection. */
	public synchronized boolean hasConnectedAssociation() {
		return statuses.containsValue(ConnectionStatus.CONNECTED);
	}

	public void addListener(Runnable listener) {
		listeners.add(listener);
	}

	public void removeListener(Runnable listener) {
		listeners.remove(listener);
	}

	public synchronized void stop() {
		services.values().forEach(DssClientWebSocketService::stop);
		services.clear();
		statuses.clear();
		notifyListeners();
	}

	private DssClientWebSocketService createService(DssClientAssociation association) {
		return new DssClientWebSocketService(api, association, uiDisplay, signingCoordinator,
				status -> updateStatus(association.getDeviceId(), status),
				() -> removeAssociationLocally(association.getDeviceId()));
	}

	private synchronized void updateStatus(String deviceId, ConnectionStatus status) {
		if (!services.containsKey(deviceId)) {
			return;
		}
		if (statuses.get(deviceId) == ConnectionStatus.REVOKING
				|| statuses.get(deviceId) == ConnectionStatus.REVOCATION_FAILED) {
			return;
		}
		statuses.put(deviceId, status);
		notifyListeners();
	}

	private void notifyListeners() {
		listeners.forEach(Runnable::run);
	}
}
