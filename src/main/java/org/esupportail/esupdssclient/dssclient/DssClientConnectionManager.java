package org.esupportail.esupdssclient.dssclient;

import org.esupportail.esupdssclient.i18n.I18n;
import org.esupportail.esupdssclient.StandaloneUIDisplay;
import org.esupportail.esupdssclient.UserPreferences;
import org.esupportail.esupdssclient.api.EsupDSSClientAPI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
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

	public void startIfConfigured() {
		refreshConnections();
	}

	public void refreshConnections() {
		List<DssClientWebSocketService> removedServices = new ArrayList<>();
		List<DssClientWebSocketService> configuredServices = new ArrayList<>();
		synchronized (this) {
			List<DssClientAssociation> associations = preferences.getDssClientAssociations();
			services.entrySet().removeIf(entry -> {
				boolean removed = associations.stream().noneMatch(association -> association.getDeviceId().equals(entry.getKey()));
				if (removed) {
					removedServices.add(entry.getValue());
					statuses.remove(entry.getKey());
				}
				return removed;
			});
			for (DssClientAssociation association : associations) {
				configuredServices.add(services.computeIfAbsent(association.getDeviceId(), ignored -> createService(association)));
			}
		}
		removedServices.forEach(DssClientWebSocketService::stop);
		configuredServices.forEach(DssClientWebSocketService::connect);
		notifyListeners();
	}

	public void revokeAssociation(DssClientAssociation association) {
		synchronized (this) {
			if (statuses.get(association.getDeviceId()) == ConnectionStatus.REVOKING) {
				return;
			}
			statuses.put(association.getDeviceId(), ConnectionStatus.REVOKING);
		}
		notifyListeners();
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

	public void forgetAssociation(DssClientAssociation association) {
		DssClientWebSocketService service;
		synchronized (this) {
			if (statuses.get(association.getDeviceId()) != ConnectionStatus.REVOCATION_FAILED) {
				return;
			}
			service = detachAssociation(association.getDeviceId());
		}
		stopRemovedService(service);
		logger.info("DSS client association forgotten locally at {}", association.getAssociatedUrl());
	}

	private void removeAssociationLocally(String deviceId) {
		DssClientWebSocketService service;
		synchronized (this) {
			service = detachAssociation(deviceId);
		}
		stopRemovedService(service);
	}

	// Called with the manager lock held; service callbacks must run after releasing it.
	private DssClientWebSocketService detachAssociation(String deviceId) {
		DssClientWebSocketService service = services.remove(deviceId);
		statuses.remove(deviceId);
		preferences.removeDssClientAssociation(deviceId);
		return service;
	}

	private void stopRemovedService(DssClientWebSocketService service) {
		if (service != null) {
			service.stop();
		}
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

	/** Observe only this device until its approval window is hidden. */
	public void watchApprovalWindow(String deviceId, DssClientPromptWindow dssClientPromptWindow) {
		Runnable listener = new Runnable() {
			@Override
			public void run() {
				if (getStatus(deviceId) == ConnectionStatus.CONNECTED && listeners.remove(this)) {
					dssClientPromptWindow.closeApprovalCode();
				}
			}
		};
		dssClientPromptWindow.setOnApprovalHidden(() -> removeListener(listener));
		addListener(listener);
		listener.run();
	}

	public void stop() {
		List<DssClientWebSocketService> stoppedServices;
		synchronized (this) {
			stoppedServices = new ArrayList<>(services.values());
			services.clear();
			statuses.clear();
		}
		stoppedServices.forEach(DssClientWebSocketService::stop);
		notifyListeners();
	}

	private DssClientWebSocketService createService(DssClientAssociation association) {
		return new DssClientWebSocketService(api, association, uiDisplay, signingCoordinator,
				status -> updateStatus(association.getDeviceId(), status),
				() -> removeAssociationLocally(association.getDeviceId()));
	}

	private void updateStatus(String deviceId, ConnectionStatus status) {
		synchronized (this) {
			if (!services.containsKey(deviceId)) {
				return;
			}
			if (statuses.get(deviceId) == ConnectionStatus.REVOKING
					|| statuses.get(deviceId) == ConnectionStatus.REVOCATION_FAILED) {
				return;
			}
			statuses.put(deviceId, status);
		}
		notifyListeners();
	}

	private void notifyListeners() {
		listeners.forEach(Runnable::run);
	}
}
