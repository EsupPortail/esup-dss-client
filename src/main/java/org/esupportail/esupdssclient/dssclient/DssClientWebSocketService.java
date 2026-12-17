package org.esupportail.esupdssclient.dssclient;

import org.esupportail.esupdssclient.i18n.I18n;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import eu.europa.esig.dss.enumerations.DigestAlgorithm;
import eu.europa.esig.dss.model.ToBeSigned;
import eu.europa.esig.dss.token.SignatureTokenConnection;
import eu.europa.esig.dss.model.x509.CertificateToken;
import org.esupportail.esupdssclient.StandaloneUIDisplay;
import org.esupportail.esupdssclient.api.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.function.Consumer;

public class DssClientWebSocketService implements WebSocket.Listener {

	private static final Logger logger = LoggerFactory.getLogger(DssClientWebSocketService.class);
	static final int MAX_MESSAGE_CHARS = 2 * 1024 * 1024;
	static final int MAX_BATCH_ITEMS = 100;
	static final int MAX_DATA_TO_SIGN_BYTES = 64 * 1024;
	static final int MAX_BATCH_BYTES = 1024 * 1024;
	private static final long MAX_RECONNECT_DELAY_SECONDS = 300;
    static final Duration CONNECTION_TIMEOUT = Duration.ofSeconds(20);
    static final long AUTHENTICATION_TIMEOUT_SECONDS = 15;
    static final long SEND_TIMEOUT_SECONDS = 30;
    static final long PONG_TIMEOUT_SECONDS = 15;

	private final EsupDSSClientAPI api;
	private final DssClientAssociation association;
	private final StandaloneUIDisplay uiDisplay;
	private final DssClientSigningCoordinator signingCoordinator;
	private final Consumer<DssClientConnectionManager.ConnectionStatus> statusListener;
	private final Runnable revokedListener;
	private final Gson gson = new Gson();
	private final SecureRandom secureRandom = new SecureRandom();
	private final DssClientPromptWindow promptWindow = new DssClientPromptWindow();
	private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread thread = new Thread(r, "dss-client-wss-heartbeat");
		thread.setDaemon(true);
		return thread;
	});

	private final java.util.concurrent.ExecutorService signingExecutor = Executors.newSingleThreadExecutor(r -> {
		Thread thread = new Thread(r, "dss-client-wss-signing");
		thread.setDaemon(true);
		return thread;
	});

	private volatile WebSocket webSocket;
    private volatile boolean openingKeystores;
    private CompletableFuture<WebSocket> sending = CompletableFuture.completedFuture(null);
	private volatile ScheduledFuture<?> heartbeat;
    private ScheduledFuture<?> authenticationTimeout;
    private ScheduledFuture<?> pongTimeout;
    private byte[] pendingPing;
	private volatile ScheduledFuture<?> reconnect;
	private final StringBuilder incomingText = new StringBuilder();
    private int incomingBytes;
    private boolean incomingHighSurrogate;
	private volatile SigningSession activeSession;
    private final LocalSigningProtocol localSigningProtocol = new LocalSigningProtocol();
    private volatile boolean localSigningNegotiated;
    private volatile long authenticatedNanos;
    private volatile String addingPkcs12;
    private volatile ScheduledFuture<?> addingTimeout;
    private volatile boolean negotiationClosed;
    private volatile boolean cleaningSession;
    private final Map<String, Integer> uncertainResults = new LinkedHashMap<>();
    private final Map<String, Long> uncertainResultTimes = new LinkedHashMap<>();

	private volatile boolean stopped;
	private volatile boolean connecting;
	private volatile boolean pendingApproval;
	private volatile boolean authenticated;
	private volatile int reconnectAttempt;
	private volatile DssClientConnectionManager.ConnectionStatus connectionFailureStatus;

	DssClientWebSocketService(EsupDSSClientAPI api, DssClientAssociation association, StandaloneUIDisplay uiDisplay,
			DssClientSigningCoordinator signingCoordinator,
			Consumer<DssClientConnectionManager.ConnectionStatus> statusListener, Runnable revokedListener) {
		this.api = api;
		this.association = association;
		this.uiDisplay = uiDisplay;
		this.signingCoordinator = signingCoordinator;
		this.statusListener = statusListener;
		this.revokedListener = revokedListener;
	}

	public synchronized void connect() {
		if (stopped) {
			return;
		}
		if (connecting || webSocket != null && !webSocket.isOutputClosed() && !webSocket.isInputClosed()) {
			return;
		}
		logger.info("Connecting to esup-signature DSS client WebSocket {} with device {}",
				association.getWebsocketUrl(), maskDeviceId(association.getDeviceId()));
		statusListener.accept(connectionFailureStatus != null ? connectionFailureStatus : pendingApproval
				? DssClientConnectionManager.ConnectionStatus.WAITING_APPROVAL
				: DssClientConnectionManager.ConnectionStatus.CONNECTING);
		connecting = true;
		URI websocketUri = URI.create(association.getWebsocketUrl());
		if ("ws".equalsIgnoreCase(websocketUri.getScheme()) && !DssClientPairingService.isInsecureHttpAllowed()) {
			connecting = false;
			logger.error("Refusing insecure DSS client WebSocket {}. Use -D{}=true only for development.",
					association.getWebsocketUrl(), DssClientPairingService.ALLOW_INSECURE_HTTP_PROPERTY);
			statusListener.accept(DssClientConnectionManager.ConnectionStatus.DISCONNECTED);
			return;
		}
		try {
            newWebSocketBuilder()
                    .connectTimeout(CONNECTION_TIMEOUT)
                    .header("Origin", originFor(websocketUri))
                    .header("User-Agent", "Esup-DSS-Client/" + api.getAppConfig().getApplicationVersion())
                    .buildAsync(websocketUri, this)
                    .whenComplete((socket, error) -> {
                        synchronized (this) {
                            connecting = false;
                            if (stopped) {
                                if (socket != null) { socket.abort(); }
                            } else if (error != null) {
                                handleConnectionFailure(error);
                            } else {
                                logger.info("DSS client WebSocket build completed for device {}", maskDeviceId(association.getDeviceId()));
                            }
                        }
                    });
        } catch (RuntimeException exception) {
            handleConnectionFailure(exception);
        }
	}

    WebSocket.Builder newWebSocketBuilder() {
        return HttpClient.newBuilder().connectTimeout(CONNECTION_TIMEOUT).build().newWebSocketBuilder();
    }

	private String originFor(URI websocketUri) {
		String scheme = "wss".equalsIgnoreCase(websocketUri.getScheme()) ? "https" : "http";
		StringBuilder origin = new StringBuilder(scheme).append("://").append(websocketUri.getHost());
		if (websocketUri.getPort() > 0) {
			origin.append(':').append(websocketUri.getPort());
		}
		return origin.toString();
	}

	synchronized void handleConnectionFailure(Throwable error) {
		if (stopped) {
			return;
		}
		connectionFailureStatus = logConnectionFailure(error);
        handleDisconnection(webSocket);
		// Connection failures stay silent; diagnostics are available in the association dialog and logs.

	}

	DssClientConnectionManager.ConnectionStatus logConnectionFailure(Throwable error) {
		Throwable current = error;
		while (current != null) {
			if (current instanceof WebSocketHandshakeException handshakeException) {
				HttpResponse<?> response = handshakeException.getResponse();
				if (response != null) {
					logger.warn("DSS client WebSocket connection refused: HTTP {} at {} for device {}",
							response.statusCode(), response.uri(), maskDeviceId(association.getDeviceId()));
					logger.debug("DSS client WebSocket handshake response metadata: server={}, content-type={}",
							response.headers().firstValue("Server").orElse(""),
							response.headers().firstValue("Content-Type").orElse(""));
					if (response.statusCode() == 400 || response.statusCode() == 426) {
						logger.warn("WebSocket Upgrade refused (HTTP {}); check reverse proxy WebSocket forwarding for {}. "
								+ "Expected HTTP 101 Switching Protocols; proxy misconfiguration is a possible cause.",
								response.statusCode(), response.uri());
						return DssClientConnectionManager.ConnectionStatus.WEBSOCKET_CONFIGURATION_ERROR;
					}
					return DssClientConnectionManager.ConnectionStatus.WEBSOCKET_REFUSED;
				}
				return DssClientConnectionManager.ConnectionStatus.DISCONNECTED;
			}
			current = current.getCause();
		}
		logger.warn("Unable to connect DSS client WebSocket {} for device {}: {}",
				association.getWebsocketUrl(), maskDeviceId(association.getDeviceId()), error.getMessage(), error);
		return DssClientConnectionManager.ConnectionStatus.DISCONNECTED;
	}

	public synchronized void stop() {
		stopped = true;
		connecting = false;
        cancelAuthenticationTimeout();
        cancelPing();
		if (heartbeat != null) {
			heartbeat.cancel(true);
			heartbeat = null;
		}
		if (reconnect != null) {
			reconnect.cancel(true);
			reconnect = null;
		}
		WebSocket socket = webSocket;
		webSocket = null;
		clearIncomingText();
		if (socket != null) {
			socket.abort();
		}
		abortActiveSession();
		scheduler.shutdownNow();
		// Let queued token cleanup finish after any running signing operation.
		signingExecutor.shutdown();
		statusListener.accept(DssClientConnectionManager.ConnectionStatus.DISCONNECTED);
	}

	@Override
	public synchronized void onOpen(WebSocket webSocket) {
		if (stopped) {
			webSocket.abort();
			return;
		}
		this.webSocket = webSocket;
        sending = CompletableFuture.completedFuture(null);
		connectionFailureStatus = null;
		clearIncomingText();
		authenticated = false;
        localSigningNegotiated = false;
		logger.info("DSS client WebSocket opened for device {}", maskDeviceId(association.getDeviceId()));
		statusListener.accept(pendingApproval
				? DssClientConnectionManager.ConnectionStatus.WAITING_APPROVAL
				: DssClientConnectionManager.ConnectionStatus.CONNECTING);
        cancelAuthenticationTimeout();
        cancelPing();
        authenticationTimeout = scheduler.schedule(() -> {
            synchronized (this) {
                if (this.webSocket == webSocket && authenticationTimeout != null && !authenticated) {
                    onError(webSocket, new TimeoutException("DSS client authentication timed out"));
                }
            }
        }, AUTHENTICATION_TIMEOUT_SECONDS, TimeUnit.SECONDS);
		sendHello();
        if (this.webSocket == webSocket) { startHeartbeat(); }
		WebSocket.Listener.super.onOpen(webSocket);
	}

	@Override
	public synchronized CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
		if (this.webSocket != webSocket) {
			webSocket.request(1);
			return CompletableFuture.completedFuture(null);
		}
		try {
            if (!appendIncomingText(data)) {
                clearIncomingText();
                webSocket.sendClose(1009, "message too large");
                return CompletableFuture.completedFuture(null);
            }
			if (last) {
				String payload = incomingText.toString();
                clearIncomingText();
                JsonObject message = LocalSigningProtocol.parse(payload);
				handleMessage(message);
			}
		} catch (Exception e) {
			logger.warn("Invalid DSS client WebSocket message");
            sendError(null, "protocol.invalid");
		} finally {
			webSocket.request(1);
		}
		return CompletableFuture.completedFuture(null);
	}

    private void clearIncomingText() {
        incomingText.setLength(0);
        incomingBytes = 0;
        incomingHighSurrogate = false;
    }

    private boolean appendIncomingText(CharSequence data) {
        if (data.length() > MAX_MESSAGE_CHARS - incomingText.length()) { return false; }
        for (int index = 0; index < data.length(); index++) {
            char character = data.charAt(index);
            if (incomingHighSurrogate && Character.isLowSurrogate(character)) {
                incomingBytes += 3; // Replace the provisional one-byte high surrogate with a four-byte pair.
                incomingHighSurrogate = false;
            } else {
                incomingHighSurrogate = Character.isHighSurrogate(character);
                if (Character.isSurrogate(character) || character <= 0x7f) { incomingBytes++; }
                else if (character <= 0x7ff) { incomingBytes += 2; }
                else { incomingBytes += 3; }
            }
            if (incomingBytes > LocalSigningProtocol.MAX_BYTES) { return false; }
        }
        incomingText.append(data);
        return true;
    }

	@Override
	public synchronized CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
		logger.warn("DSS client WebSocket closed for device {}: status={} reason={}",
				maskDeviceId(association.getDeviceId()), statusCode, reason);
		handleDisconnection(webSocket);
		return CompletableFuture.completedFuture(null);
	}

	@Override
	public synchronized void onError(WebSocket webSocket, Throwable error) {
		logger.warn("DSS client WebSocket error for device {}: {}",
				maskDeviceId(association.getDeviceId()), error.getMessage(), error);
		handleDisconnection(webSocket);
	}

	private void handleDisconnection(WebSocket webSocket) {
		if (this.webSocket != webSocket) {
			return;
		}
		this.webSocket = null;
        connecting = false;
        cancelAuthenticationTimeout();
		clearIncomingText();
		authenticated = false;
		localSigningNegotiated = false;
		statusListener.accept(connectionFailureStatus != null ? connectionFailureStatus : pendingApproval
				? DssClientConnectionManager.ConnectionStatus.WAITING_APPROVAL
				: DssClientConnectionManager.ConnectionStatus.DISCONNECTED);
        if (webSocket != null) { webSocket.abort(); }
		abortActiveSession();
		if (heartbeat != null) {
			heartbeat.cancel(true);
			heartbeat = null;
		}
		if (!stopped) {
			scheduleReconnect();
		}
	}

    private void cancelAuthenticationTimeout() {
        if (authenticationTimeout != null) {
            authenticationTimeout.cancel(false);
            authenticationTimeout = null;
        }
    }

	private void sendHello() {
		String timestamp = Instant.now().toString();
		String nonce = nonce();
		String deviceId = association.getDeviceId();
		Map<String, String> hello = new LinkedHashMap<>();
		hello.put("type", "hello");
		hello.put("deviceId", deviceId);
		hello.put("timestamp", timestamp);
		hello.put("nonce", nonce);
		hello.put("signature", helloSignature(association.getSecret(), deviceId, timestamp, nonce));
		logger.info("Sending DSS client hello for device {} at {}", maskDeviceId(deviceId), timestamp);
		send(hello).whenComplete((ignored, error) -> {
			if (error != null) {
				logger.warn("Unable to send DSS client hello for device {}: {}", maskDeviceId(deviceId), error.getMessage(), error);
			} else {
				logger.info("DSS client hello sent for device {}", maskDeviceId(deviceId));
			}
		});
	}

	private void startHeartbeat() {
		if (heartbeat != null) {
			heartbeat.cancel(true);
		}
		heartbeat = scheduler.scheduleAtFixedRate(this::heartbeatTick, 30, 30, TimeUnit.SECONDS);
		logger.debug("DSS client heartbeat scheduled.");
	}

    private synchronized void heartbeatTick() {
        WebSocket socket = webSocket;
        if (stopped || socket == null || pendingPing != null) { return; }
        send(Map.of("type", "heartbeat"));
        if (webSocket != socket) { return; }
        byte[] challenge = new byte[16];
        secureRandom.nextBytes(challenge);
        pendingPing = challenge;
        pongTimeout = scheduler.schedule(() -> {
            synchronized (this) {
                if (webSocket == socket && pendingPing == challenge) {
                    onError(socket, new TimeoutException("DSS client WebSocket pong timed out"));
                }
            }
        }, PONG_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        try {
            socket.sendPing(ByteBuffer.wrap(challenge)).whenComplete((ignored, failure) -> {
                if (failure != null) { onError(socket, failure); }
            });
        } catch (RuntimeException exception) { onError(socket, exception); }
    }

    @Override
    public synchronized CompletionStage<?> onPong(WebSocket socket, ByteBuffer message) {
        if (webSocket == socket && pendingPing != null && message.remaining() == pendingPing.length) {
            byte[] reply = new byte[message.remaining()];
            message.duplicate().get(reply);
            if (Arrays.equals(pendingPing, reply)) { cancelPing(); }
        }
        socket.request(1);
        return CompletableFuture.completedFuture(null);
    }

    private void cancelPing() {
        pendingPing = null;
        if (pongTimeout != null) {
            pongTimeout.cancel(false);
            pongTimeout = null;
        }
    }

	private synchronized void scheduleReconnect() {
		if (stopped || scheduler.isShutdown() || reconnect != null && !reconnect.isDone()) {
			return;
		}
		long delaySeconds = nextReconnectDelaySeconds(reconnectAttempt++, pendingApproval,
				ThreadLocalRandom.current().nextDouble(0.5, 1.5));
		logger.info("Scheduling DSS client WebSocket reconnect in {} seconds for device {}",
				delaySeconds, maskDeviceId(association.getDeviceId()));
		reconnect = scheduler.schedule(() -> {
			reconnect = null;
			connect();
		}, delaySeconds, TimeUnit.SECONDS);
	}

	static long nextReconnectDelaySeconds(int attempt, boolean pendingApproval, double jitter) {
		long base = pendingApproval ? 10 : Math.min(MAX_RECONNECT_DELAY_SECONDS,
				2L << Math.min(Math.max(attempt, 0), 7));
		return Math.max(1, Math.min(MAX_RECONNECT_DELAY_SECONDS, Math.round(base * jitter)));
	}

    private void sendExecutionError(SigningSession session, Execution<?> execution) {
        if ("user.cancel".equals(execution.getError())) {
            send(Map.of("type", "user_cancel", "sessionId", session.sessionId, "correlationId", session.correlationId));
        } else {
            sendError(session.correlationId, execution.getError(), execution.getFailedIndex(), session.sessionId);
        }
    }

    private void progress(SigningSession session, String phase) {
        if (activeSession == session) {
            send(Map.of("type", "workflow_progress", "sessionId", session.sessionId,
                    "correlationId", session.correlationId, "phase", phase));
        }
    }

    private boolean handleLocalSigningMessage(JsonObject message, String type) {
        if ("protocol_capabilities_request".equals(type)) {
            if (!requireAuthenticated(message)) { return true; }
            String correlationId = LocalSigningProtocol.requiredString(message, "correlationId");
            if (activeSession != null || addingPkcs12 != null
                    || System.nanoTime() - authenticatedNanos > TimeUnit.SECONDS.toNanos(5)) { return true; }
            LocalSigningProtocol.Command previous = localSigningProtocol.find(correlationId);
            if (previous != null) {
                JsonObject cachedResponse = previous.response();
                if (!previous.matches(message)) {
                    sendError(correlationId, "command.replay_conflict");
                } else if (cachedResponse != null) {
                    com.google.gson.JsonArray accepted = cachedResponse.getAsJsonArray("extensions");
                    if (accepted != null) {
                        localSigningNegotiated = accepted.contains(new com.google.gson.JsonPrimitive(LocalSigningProtocol.EXTENSION));
                        negotiationClosed = true;
                    }
                    send(cachedResponse);
                }
                return true;
            }
            if (negotiationClosed) { return true; }
            if (!localSigningProtocol.begin(correlationId, message)) {
                sendError(correlationId, "client.busy");
                return true;
            }
            com.google.gson.JsonArray extensions = message.getAsJsonArray("supportedExtensions");
            if (extensions == null) { throw new IllegalArgumentException("Missing supportedExtensions"); }
            for (JsonElement extension : extensions) {
                if (!extension.isJsonPrimitive() || !extension.getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException("Invalid supportedExtensions");
                }
            }
            localSigningNegotiated = extensions.contains(new com.google.gson.JsonPrimitive(LocalSigningProtocol.EXTENSION));
            negotiationClosed = true;
            List<String> accepted = new ArrayList<>();
            if (localSigningNegotiated) { accepted.add(LocalSigningProtocol.EXTENSION); }
            send(Map.of("type", "protocol_capabilities_response", "correlationId", correlationId, "extensions", accepted));
            return true;
        }
        boolean newCommand = List.of("local_modes_request", "local_keystores_manage_request", "local_pkcs12_add_request", "local_pkcs12_add_cancel", "session_result",
                "certificate_request", "sign_request", "cancel_session").contains(type);
        if (!newCommand) { return false; }
        if (!requireAuthenticated(message)) { return true; }
        if (!localSigningNegotiated) {
            sendError(getString(message, "correlationId"), "protocol.unsupported");
            return true;
        }
        if ("cancel_session".equals(type)) { return false; }
        String correlationId = LocalSigningProtocol.requiredString(message, "correlationId");
        String sessionId = getString(message, "sessionId");
        LocalSigningProtocol.Command previous = localSigningProtocol.find(correlationId);
        if (previous != null) {
            JsonObject cachedResponse = previous.response();
            if (!previous.matches(message)) {
                sendError(correlationId, "command.replay_conflict", null, sessionId);
            } else if (previous.abandoned && !"session_result".equals(type)) {
                sendError(correlationId, "session.invalid", null, sessionId);
            } else if (cachedResponse != null) { send(cachedResponse); }
            return true;
        }
        if (sessionId != null && localSigningProtocol.terminated(sessionId)
                && !("session_result".equals(type) && uncertainResults.containsKey(sessionId))) {
            sendError(correlationId, "session.invalid", null, sessionId);
            return true;
        }
        if (List.of("certificate_request", "sign_request", "local_pkcs12_add_request").contains(type)) {
            requireTimestamp(message, "serverTimeEpochMs");
            requireTimestamp(message, "deadlineEpochMs");
        }
        if (List.of("certificate_request", "sign_request", "session_result").contains(type)) {
            LocalSigningProtocol.requiredString(message, "sessionId");
        }
        if (!localSigningProtocol.begin(correlationId, message)) {
            sendError(correlationId, "client.busy", null, sessionId);
            return true;
        }
        switch (type) {
        case "local_modes_request":
            signingExecutor.execute(() -> {
                try { send(new LocalSigningModes(api, association).inventory(correlationId)); }
                catch (Exception exception) { sendError(correlationId, "mode.unavailable"); }
            });
            return true;
        case "local_keystores_manage_request":
            openLocalKeystores(correlationId);
            return true;
        case "local_pkcs12_add_request":
            startPkcs12Add(message, correlationId);
            return true;
        case "local_pkcs12_add_cancel":
            if (LocalSigningProtocol.requiredString(message, "targetCorrelationId").equals(addingPkcs12)) { cancelPkcs12Add(); }
            send(Map.of("type", "local_pkcs12_add_cancel_ack", "correlationId", correlationId,
                    "targetCorrelationId", message.get("targetCorrelationId").getAsString()));
            return true;
        case "session_result":
            receiveSessionResult(message);
            return true;
        default: return false;
        }
    }

    private static long requireTimestamp(JsonObject message, String field) {
        JsonElement value = message.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException("Invalid timestamp");
        }
        return value.getAsBigDecimal().longValueExact();
    }

    static long requestDurationMillis(JsonObject message, boolean allowZero) {
        long duration = Math.subtractExact(requireTimestamp(message, "deadlineEpochMs"),
                requireTimestamp(message, "serverTimeEpochMs"));
        if (duration < 0 || !allowZero && duration == 0 || duration > TimeUnit.MINUTES.toMillis(5)) {
            throw new IllegalArgumentException("Invalid deadline");
        }
        return duration;
    }

    private void rememberResponse(String json) {
        JsonObject response = JsonParser.parseString(json).getAsJsonObject();
        String type = getString(response, "type");
        if (type == null) { return; }
        if (List.of("protocol_capabilities_response", "certificate_response", "sign_response", "local_modes_response", "local_pkcs12_add_response",
                "local_keystores_manage_response", "local_pkcs12_add_cancel_ack", "session_result_ack", "error", "user_cancel", "session_expired").contains(type)
                && !"command.replay_conflict".equals(getString(response, "errorCode"))) {
            localSigningProtocol.complete(getString(response, "correlationId"), response);
            if ("error".equals(type) && response.has("sessionId")) {
                String sessionId = response.get("sessionId").getAsString();
                if (activeSession == null || !activeSession.sessionId.equals(sessionId)) {
                    localSigningProtocol.terminate(sessionId, false);
                }
            }
        }
    }

    private void openLocalKeystores(String correlationId) {
        if (openingKeystores || addingPkcs12 != null || activeSession != null || cleaningSession
                || !signingCoordinator.acquire(this)) {
            sendError(correlationId, "client.busy");
            return;
        }
        openingKeystores = true;
        signingExecutor.execute(() -> {
            try {
                uiDisplay.manageLocalKeystores(api);
                send(Map.of("type", "local_keystores_manage_response", "correlationId", correlationId));
            } catch (RuntimeException exception) {
                sendError(correlationId, "mode.unavailable");
            } finally {
                synchronized (this) {
                    openingKeystores = false;
                    signingCoordinator.release(this);
                }
            }
        });
    }

    private void startPkcs12Add(JsonObject message, String correlationId) {
        if (openingKeystores || addingPkcs12 != null || activeSession != null || cleaningSession || !signingCoordinator.acquire(this)) {
            sendError(correlationId, "client.busy");
            return;
        }
        try {
            long duration = requestDurationMillis(message, false);
            addingPkcs12 = correlationId;
            addingTimeout = scheduler.schedule(() -> expirePkcs12Add(correlationId), duration, TimeUnit.MILLISECONDS);
            signingExecutor.execute(() -> {
                if (!correlationId.equals(addingPkcs12)) { return; }
                uiDisplay.setDssClientCancellation(() -> !correlationId.equals(addingPkcs12));
                try {
                    Product product = uiDisplay.addLocalPkcs12(api, association.getAssociatedUrl(),
                            () -> correlationId.equals(addingPkcs12));
                    synchronized (this) {
                        if (!correlationId.equals(addingPkcs12)) { return; }
                        if (product == null) { send(Map.of("type", "user_cancel", "correlationId", correlationId)); }
                        else {
                            saveLocalPkcs12(product);
                            send(Map.of("type", "local_pkcs12_add_response", "correlationId", correlationId,
                                    "modeId", new LocalSigningModes(api, association).id(product)));
                        }
                        finishPkcs12Add();
                    }
                } catch (Exception exception) {
                    synchronized (this) {
                        if (correlationId.equals(addingPkcs12)) {
                            sendError(correlationId, "mode.unavailable");
                            finishPkcs12Add();
                        }
                    }
                } finally { uiDisplay.setDssClientCancellation(null); }
            });
        } catch (Exception exception) {
            signingCoordinator.release(this);
            sendError(correlationId, "protocol.invalid");
        }
    }

    private void saveLocalPkcs12(Product product) {
        if (!(product instanceof ConfiguredKeystore) || ((ConfiguredKeystore) product).getType() != KeystoreType.PKCS12) {
            throw new IllegalArgumentException("Expected local PKCS12 configuration");
        }
        for (Match match : api.matchingProductAdapters(product)) {
            if (match.getAdapter() instanceof org.esupportail.esupdssclient.keystore.KeystoreProductAdapter) {
                org.esupportail.esupdssclient.keystore.KeystoreProductAdapter keystoreProductAdapter =
                        (org.esupportail.esupdssclient.keystore.KeystoreProductAdapter) match.getAdapter();
                keystoreProductAdapter.saveKeystore((ConfiguredKeystore) product);
                ((ConfiguredKeystore) product).setToBeSaved(false);
                return;
            }
        }
        throw new IllegalStateException("No local keystore adapter");
    }

    private synchronized void expirePkcs12Add(String correlationId) {
        if (!correlationId.equals(addingPkcs12)) { return; }
        send(Map.of("type", "session_expired", "correlationId", correlationId));
        finishPkcs12Add();
    }

    private synchronized void cancelPkcs12Add() {
        if (addingPkcs12 != null) {
            send(Map.of("type", "user_cancel", "correlationId", addingPkcs12));
            finishPkcs12Add();
        }
    }

    private void finishPkcs12Add() {
        if (addingPkcs12 == null) { return; }
        addingPkcs12 = null;
        cleaningSession = true;
        if (addingTimeout != null) {
            addingTimeout.cancel(false);
            addingTimeout = null;
        }
        releaseAfterCleanup(uiDisplay.finishDssClientSigningSession(), () -> { });
    }

    private synchronized void receiveSessionResult(JsonObject message) {
        SigningSession session = activeSession;
        String correlationId = LocalSigningProtocol.requiredString(message, "correlationId");
        String sessionId = LocalSigningProtocol.requiredString(message, "sessionId");
        Long uncertainTime = uncertainResultTimes.get(sessionId);
        if (uncertainTime != null && System.nanoTime() - uncertainTime >= TimeUnit.MINUTES.toNanos(15)) {
            uncertainResultTimes.remove(sessionId);
            uncertainResults.remove(sessionId);
        }
        Integer uncertainCount = uncertainResults.get(sessionId);
        if (uncertainCount != null && validResult(message, uncertainCount)) {
            send(Map.of("type", "session_result_ack", "sessionId", sessionId, "correlationId", correlationId));
            uncertainResults.remove(sessionId);
            uncertainResultTimes.remove(sessionId);
            return;
        }
        if (session == null || !session.awaitingResult || !session.sessionId.equals(sessionId)) {
            sendError(correlationId, "session.invalid", null, getString(message, "sessionId"));
            return;
        }
        if (!validResult(message, session.signatureCount)) {
            sendError(correlationId, "protocol.invalid", null, session.sessionId);
            resultUnknown(session);
            return;
        }
        logger.info("WSS server result accepted service={} sessionId={} correlationId={} status={} signatureCount={}",
                System.identityHashCode(this), session.sessionId, correlationId, getString(message, "status"), session.signatureCount);
        send(Map.of("type", "session_result_ack", "sessionId", session.sessionId, "correlationId", correlationId));
        logger.info("WSS result ACK queued service={} sessionId={} correlationId={}",
                System.identityHashCode(this), session.sessionId, correlationId);
        finishWssUiFlow(session);
    }

    static boolean validResult(JsonObject message, int count) {
        try {
            String status = LocalSigningProtocol.requiredString(message, "status");
            com.google.gson.JsonArray indexes = message.getAsJsonArray("finalizedIndexes");
            int previous = -1;
            for (JsonElement index : indexes) {
                if (!index.isJsonPrimitive() || !index.getAsJsonPrimitive().isNumber()) { return false; }
                int value = index.getAsBigDecimal().intValueExact();
                if (value <= previous || value >= count) { return false; }
                previous = value;
            }
            switch (status) {
            case "SUCCEEDED": return indexes.size() == count;
            case "PARTIALLY_SUCCEEDED": return !indexes.isEmpty() && indexes.size() < count;
            case "FAILED":
            case "CANCELLED": return indexes.isEmpty();
            default: return false;
            }
        } catch (Exception exception) { return false; }
    }

    private synchronized void resultUnknown(SigningSession session) {
        if (activeSession != session) { return; }
        session.abandoned = true;
        if (session.awaitingResult) {
            long now = System.nanoTime();
            uncertainResultTimes.entrySet().removeIf(entry -> {
                if (now - entry.getValue() < TimeUnit.MINUTES.toNanos(15)) { return false; }
                uncertainResults.remove(entry.getKey());
                return true;
            });
            uncertainResults.put(session.sessionId, session.signatureCount);
            uncertainResultTimes.put(session.sessionId, now);
        }
        session.outcomeKey = "signing.local.unknown";
        finishWssUiFlow(session);
    }

    private void handleMessage(JsonObject message) {
        try { processMessage(message); }
        catch (RuntimeException exception) {
            logger.error("Unable to dispatch WSS command service={} type={}", System.identityHashCode(this), getString(message, "type"), exception);
            String correlationId = null;
            String sessionId = null;
            try {
                correlationId = LocalSigningProtocol.requiredString(message, "correlationId");
                if (message.has("sessionId")) { sessionId = LocalSigningProtocol.requiredString(message, "sessionId"); }
            } catch (RuntimeException ignored) { /* Malformed identifiers must not be echoed. */ }
            sendError(correlationId, "protocol.invalid", null, sessionId);
        }
    }

	private void processMessage(JsonObject message) {
		String type = LocalSigningProtocol.requiredString(message, "type");
        if (handleLocalSigningMessage(message, type)) { return; }
        logger.info("DSS client WebSocket message received: type={} correlationId={}", type, getString(message, "correlationId"));
		switch (type) {
		case "device_revoked":
			logger.warn("DSS client device has been revoked by esup-signature: {}.", association.getAssociatedUrl());
			revokedListener.run();
			showInformation(I18n.text("association.revoked.title"), I18n.text("association.revoked.message", association.getAssociatedUrl()));
			break;
		case "authentication_failed":
			pendingApproval = false;
			logger.info("DSS client authentication refused for {} (association pending or credentials invalid).",
					association.getAssociatedUrl());
            handleDisconnection(webSocket);
			break;
		case "association_pending":
            cancelAuthenticationTimeout();
			pendingApproval = true;
			statusListener.accept(DssClientConnectionManager.ConnectionStatus.WAITING_APPROVAL);
			logger.info("DSS client association is waiting for approval on {}.", association.getAssociatedUrl());
			break;
		case "authenticated":
            cancelAuthenticationTimeout();
			pendingApproval = false;
			authenticated = true;
            authenticatedNanos = System.nanoTime();
            negotiationClosed = false;
			reconnectAttempt = 0;
			statusListener.accept(DssClientConnectionManager.ConnectionStatus.CONNECTED);
			logger.info("DSS client authenticated on {}.", association.getAssociatedUrl());
			break;
		case "cancel_session":
			if (!requireAuthenticated(message)) {
				break;
			}
			handleCancelSession(message);
			break;
		case "certificate_request":
			if (!requireAuthenticated(message)) {
				break;
			}
			handleCertificateRequest(message);
			break;
		case "sign_request":
			if (!requireAuthenticated(message)) {
				break;
			}
			SigningSession session = activeSession;
            long receivedSignNanos = System.nanoTime();
			if (session == null) {
				handleSignRequest(message);
				break;
			}
			signingExecutor.execute(() -> {
				if (session != null && activeSession == session) {
					runSession(session, () -> handleSignRequest(message, receivedSignNanos));
				}
			});
			break;
		default:
			logger.warn("Unknown DSS client WebSocket message type {}", type);
			break;
		}
	}

	private boolean requireAuthenticated(JsonObject message) {
		if (authenticated) {
			return true;
		}
		String correlationId = getString(message, "correlationId");
		logger.warn("Rejecting DSS client request before server authentication: type={} correlationId={}",
				getString(message, "type"), correlationId);
		sendError(correlationId, "client.not_authenticated");
		return false;
	}

	private void handleCertificateRequest(JsonObject message) {
        negotiationClosed = true;
		String correlationId = getString(message, "correlationId");
		String sessionId = getString(message, "sessionId");
		if (sessionId == null || sessionId.isBlank()) {
			sendError(correlationId, "session.invalid");
			return;
		}
		if (openingKeystores || activeSession != null || addingPkcs12 != null || cleaningSession) {
			sendError(correlationId, "client.busy", null, sessionId);
			return;
		}
		if (!signingCoordinator.acquire(this)) {
			sendError(correlationId, "client.busy", null, sessionId);
			return;
		}
		SigningSession session = new SigningSession(sessionId, correlationId, documentContext(message));

        try {
            JsonObject selectedMode = message.getAsJsonObject("selectedMode");
            LocalSigningProtocol.requiredString(selectedMode, "inventoryId");
            String modeId = LocalSigningProtocol.requiredString(selectedMode, "modeId");
            session.modeId = modeId;
        } catch (Exception exception) {
            sendError(correlationId, "protocol.invalid", null, sessionId);
            localSigningProtocol.terminate(sessionId, true);
            signingCoordinator.release(this);
            return;
        }

		activeSession = session;
		signingExecutor.execute(() -> runSession(session, () -> processCertificateRequest(message, session)));
	}

	private void runSession(SigningSession session, Runnable action) {
		uiDisplay.setDssClientCancellation(() -> activeSession != session);
        uiDisplay.setDssClientPasswordRequested(() -> progress(session, "unlocking"));
		try {
			action.run();
		} finally {
			uiDisplay.setDssClientCancellation(null);
            uiDisplay.setDssClientPasswordRequested(null);
			if (activeSession != session) {
				closeSessionToken(session);
			}
		}
	}

	private synchronized void notifySecretRequested(SigningSession session, String correlationId) {
		if (activeSession != session || session.secretRequested || session.certificate != null
				|| !correlationId.equals(session.correlationId) || !requestActive(session)) {
			return;
		}
		session.secretRequested = true;
		send(Map.of("type", "workflow_progress", "sessionId", session.sessionId,
				"correlationId", correlationId, "phase", "unlocking"));
	}

	private void processCertificateRequest(JsonObject message, SigningSession session) {
		if (activeSession != session) {
			return;
		}
		String sessionId = session.sessionId;
		String correlationId = session.correlationId;
		uiDisplay.startDssClientSigningSession();
        uiDisplay.useLocalSigningPresentation(association.getAssociatedUrl());

        uiDisplay.setLocalSigningCancel(() -> {
            synchronized (this) {
                if (activeSession != session || session.awaitingResult) { return; }
                send(Map.of("type", "user_cancel", "sessionId", session.sessionId, "correlationId", session.correlationId));
                session.abandoned = true;
                finishWssUiFlow(session);
            }
        });

        progress(session, "documents_review");
		try {
			logger.info("Processing certificate_request correlationId={}", correlationId);
			JsonElement documents = message.get("documents");
			int count = 0;
			if (documents != null && documents.isJsonArray()) {
				count = documents.getAsJsonArray().size();
			}
			session.documents = DssClientDocument.parse(message, count);
			startRequestDeadline(session, message, session.receivedNanos);
            uiDisplay.beginLocalSigning(session.documents, session.documentContext.origin());

            session.selectedProduct = new LocalSigningModes(api, association).resolve(session.modeId);
            if (!requestActive(session)) { return; }
            if (session.selectedProduct == null || !session.selectedProduct.isEnabled()) {
                String code = "mode.unknown";
                if (session.selectedProduct != null) { code = "mode.unavailable"; }
                sendError(correlationId, code, null, sessionId);
                finishWssUiFlow(session);
                return;
            }
            uiDisplay.setLocalSigningMode(session.selectedProduct);

			if (!requestActive(session)) {
				return;
			}
			uiDisplay.setDssClientSigningStep(StandaloneUIDisplay.DssClientSigningStep.CERTIFICATE);
			send(Map.of("type", "workflow_progress", "sessionId", sessionId,
					"correlationId", correlationId, "phase", "certificate_selection"));
			GetCertificateRequest request = new GetCertificateRequest();
            request.setSelectedProduct(session.selectedProduct);
            request.setLocalSigning(true);
			request.setCloseToken(false);
			Execution<GetCertificateResponse> execution;
			uiDisplay.setDssClientPasswordRequested(() -> notifySecretRequested(session, correlationId));
			try {
				execution = api.getCertificate(request);
			} finally {
				uiDisplay.setDssClientPasswordRequested(null);
			}
			if (execution.isSuccess()) {
				session.certificate = execution.getResponse();
			}
			if (activeSession != session) {
				return;
			}
			if (!execution.isSuccess()) {
				logger.warn("Certificate request failed with operation error: {}", execution.getError());
				sendExecutionError(session, execution);
				finishWssUiFlow(session);
				return;
			}
			if (!requestActive(session)) {
				return;
			}
            if (!uiDisplay.confirmLocalSigning()) {
                if (activeSession == session) {
                    send(Map.of("type", "user_cancel", "sessionId", sessionId, "correlationId", correlationId));
                    session.abandoned = true;
                    finishWssUiFlow(session);
                }
                return;
            }
            if (!requestActive(session)) { return; }
			GetCertificateResponse certificate = execution.getResponse();
			logger.info("Certificate selected for correlationId={}, tokenId={}, keyId={}, encryptionAlgorithm={}",
					correlationId,
					certificate.getTokenId() != null ? certificate.getTokenId().getId() : null,
					certificate.getKeyId(),
					certificate.getEncryptionAlgorithm());
			Map<String, Object> response = new LinkedHashMap<>();
			response.put("type", "certificate_response");
			response.put("sessionId", sessionId);
			response.put("correlationId", correlationId);
			response.put("certificate", encodeCertificate(certificate.getCertificate()));
			response.put("certificateChain", encodeCertificateChain(certificate.getCertificateChain()));
			response.put("encryptionAlgorithm", certificate.getEncryptionAlgorithm().getName());
            synchronized (this) {
                if (!requestActive(session)) { return; }
                session.timeout.cancel(false);
                uiDisplay.clearDssClientDeadline();

                progress(session, "ready_to_sign");
                uiDisplay.showDssClientWaiting("signing.local.preparing");
                session.deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(300);
                session.timeout = scheduler.schedule(() -> expireSession(session), 300, TimeUnit.SECONDS);

                send(response);
            }
		} catch (Exception e) {
			if (activeSession != session) {
				return;
			}
			logger.warn("Certificate request failed");
			sendError(correlationId, "client.exception", null, sessionId);
			finishWssUiFlow(session);
		}
	}

	void handleSignRequest(JsonObject message) {
        handleSignRequest(message, System.nanoTime());
    }

    private void handleSignRequest(JsonObject message, long receivedNanos) {
		String correlationId = getString(message, "correlationId");
		String sessionId = getString(message, "sessionId");
		SigningSession session = activeSession;
		if (sessionId == null || session == null || !session.sessionId.equals(sessionId)) {
			sendError(correlationId, "session.invalid", null, sessionId);
			return;
		}
		if (session.signingStarted) {
            sendError(correlationId, "session.invalid", null, sessionId);
            return;
        }
        session.signingStarted = true;
        session.correlationId = correlationId;
		DocumentContext documentContext = session.documentContext;
		try {
			boolean batchRequest = message.has("dataToSign") && message.get("dataToSign").isJsonArray();
			List<ToBeSigned> valuesToSign = parseDataToSign(message);
            session.signatureCount = valuesToSign.size();
			List<List<DssClientDocument>> documents = DssClientDocument.parse(message, valuesToSign.size());
			logger.info("Processing sign_request correlationId={}, documentName={}, origin={}, signatureCount={}",
					correlationId, documentContext.documentName(), documentContext.origin(), valuesToSign.size());
			if (!documents.equals(session.documents)) {
				sendError(correlationId, "documents.mismatch", null, sessionId);
                finishWssUiFlow(session);
                return;
			}
			startRequestDeadline(session, message, receivedNanos);
			if (!requestActive(session)) {
				return;
			}
			if (session.certificate == null) {
				throw new IllegalStateException("Aucun certificat n'a ete selectionne");
			}
			uiDisplay.setDssClientSigningStep(StandaloneUIDisplay.DssClientSigningStep.SIGNATURE);
			progress(session, "signing");
            Map<String, Object> signatureResponse;
            DigestAlgorithm digestAlgorithm = DigestAlgorithm.forName(LocalSigningProtocol.requiredString(message, "digestAlgo"));
            if (digestAlgorithm == null) { throw new IllegalArgumentException("Unsupported digest"); }

			if (batchRequest) {
				SignatureBatchRequest request = new SignatureBatchRequest();
                request.setLocalSigning(true);
				request.setTokenId(session.certificate.getTokenId());
				request.setKeyId(session.certificate.getKeyId());
				request.setValuesToSign(valuesToSign);
				request.setDigestAlgorithm(digestAlgorithm);
				request.setCancellationRequested(() -> activeSession != session || System.nanoTime() >= session.deadlineNanos);
				request.setProgressListener((completed, total) -> {
					if (activeSession == session) {
						uiDisplay.updateDssClientSignatureProgress(completed, total);
						send(Map.of(
						"type", "sign_progress",
						"sessionId", sessionId,
						"correlationId", correlationId,
						"completed", completed,
						"total", total
						));
					}
				});

				Execution<SignatureBatchResponse> execution = api.signBatch(request);
				if (activeSession != session) {
					return;
				}
				if (!execution.isSuccess()) {
					logger.warn("Batch signature request failed at index={} with operation error: {}",
							execution.getFailedIndex(), execution.getError());
					sendExecutionError(session, execution);
					finishWssUiFlow(session);
					return;
				}
				if (!requestActive(session)) {
					return;
				}
				List<String> signatureValues = execution.getResponse().getSignatureValues().stream()
						.map(value -> Base64.getEncoder().encodeToString(value.getValue()))
						.toList();
				logger.info("Batch signature request completed correlationId={}, signatureCount={}",
						correlationId, signatureValues.size());
                signatureResponse = Map.of(
						"type", "sign_response",
						"sessionId", sessionId,
						"correlationId", correlationId,
						"signatureValues", signatureValues
                );
			} else {
				SignatureRequest request = new SignatureRequest();
                request.setLocalSigning(true);
				request.setCancellationRequested(() -> activeSession != session || System.nanoTime() >= session.deadlineNanos);
				request.setTokenId(session.certificate.getTokenId());
				request.setKeyId(session.certificate.getKeyId());
				request.setToBeSigned(valuesToSign.get(0));
				request.setDigestAlgorithm(digestAlgorithm);

				Execution<SignatureResponse> execution = api.sign(request);
				if (activeSession != session) {
					return;
				}
				if (!execution.isSuccess()) {
					logger.warn("Signature request failed with operation error: {}", execution.getError());
					sendExecutionError(session, execution);
					finishWssUiFlow(session);
					return;
				}
				if (!requestActive(session)) {
					return;
				}
				uiDisplay.updateDssClientSignatureProgress(1, 1);
				String signatureValue = Base64.getEncoder().encodeToString(execution.getResponse().getSignatureValue());
				logger.info("Signature request completed correlationId={}, signatureLength={}",
						correlationId, execution.getResponse().getSignatureValue().length);
                signatureResponse = Map.of(
                        "type", "sign_response", "sessionId", sessionId, "correlationId", correlationId,
                        "signatureValue", signatureValue);
			}
            closeSessionToken(session);
            synchronized (this) {
                if (!requestActive(session)) { return; }
                session.awaitingResult = true;
                session.timeout.cancel(false);
                uiDisplay.clearDssClientDeadline();
                session.windowClosed = new CompletableFuture<>();
                session.timeout = scheduler.schedule(() -> resultUnknown(session), 300, TimeUnit.SECONDS);
                send(signatureResponse).whenComplete((ignored, failure) -> closeAfterSignResponse(session, failure));
            }
		} catch (Exception e) {
			if (activeSession != session) {
				return;
			}
			logger.warn("Signature request failed");
			sendError(correlationId, "client.exception", null, sessionId);
			finishWssUiFlow(session);
		}
	}

    private synchronized void closeAfterSignResponse(SigningSession session, Throwable failure) {
        if (session.sendAbandoned) { return; }
        if (failure != null) {
            session.windowClosed.completeExceptionally(failure);
            return;
        }
        session.background = true;
        logger.info("WSS sign_response sent; closing local window service={} sessionId={}",
                System.identityHashCode(this), session.sessionId);
        CompletableFuture<Void> closed = uiDisplay.finishDssClientSigningSession();
        if (closed == null) { closed = CompletableFuture.completedFuture(null); }
        closed.whenComplete((ignored, closeFailure) -> {
            if (closeFailure == null) { session.windowClosed.complete(null); }
            else { session.windowClosed.completeExceptionally(closeFailure); }
        });
    }

	private void startRequestDeadline(SigningSession session, JsonObject message, long receivedNanos) {
		long duration = requestDurationMillis(message, true);
		if (session.timeout != null) {
			session.timeout.cancel(false);
		}
		session.deadlineNanos = receivedNanos + TimeUnit.MILLISECONDS.toNanos(duration);
		uiDisplay.setDssClientDeadline(session.deadlineNanos);
		long remaining = Math.max(0, session.deadlineNanos - System.nanoTime());
		session.timeout = scheduler.schedule(() -> expireSession(session), remaining, TimeUnit.NANOSECONDS);
	}

	private boolean requestActive(SigningSession session) {
		if (activeSession != session) {
			return false;
		}
		if (System.nanoTime() >= session.deadlineNanos) {
			expireSession(session);
			return false;
		}
		return true;
	}

	private synchronized void finishWssUiFlow(SigningSession expected) {
		if (activeSession == expected) {
			finishWssUiFlow();
		}
	}

    private synchronized void finishWssUiFlow() {
        SigningSession session = activeSession;
        if (session == null) { return; }
        activeSession = null;
        logger.info("WSS finishing session service={} sessionId={}", System.identityHashCode(this), session.sessionId);
        localSigningProtocol.terminate(session.sessionId, session.abandoned);
        cleaningSession = true;
        if (session.timeout != null) { session.timeout.cancel(false); }
        CompletableFuture<Void> windowClosed;
        if (!session.background && "signing.local.unknown".equals(session.outcomeKey)) {
            session.sendAbandoned = true;
            windowClosed = uiDisplay.finishLocalSigningWithOutcome(session.outcomeKey);
        } else if (session.windowClosed != null) {
            windowClosed = session.windowClosed;
        } else {
            windowClosed = uiDisplay.finishDssClientSigningSession();
        }
        releaseAfterCleanup(windowClosed, () -> closeSessionToken(session));
    }

    // Queue behind the current operation, including its finally blocks and token cleanup.
    private void releaseAfterCleanup(CompletableFuture<Void> windowClosed, Runnable cleanup) {
        if (windowClosed == null) { windowClosed = CompletableFuture.completedFuture(null); }
        CompletableFuture<Void> completion = windowClosed;
        signingExecutor.execute(() -> {
            try { cleanup.run(); }
            finally {
                completion.whenComplete((ignored, failure) -> {
                    if (failure != null) {
                        logger.error("WSS window cleanup completed with failure service={}",
                                System.identityHashCode(this), failure);
                    }
                    synchronized (this) {
                        signingCoordinator.release(this);
                        cleaningSession = false;
                    }
                    logger.info("WSS cleanup released service={}", System.identityHashCode(this));
                });
            }
        });
    }

	// Runs on signingExecutor so cancellation cannot close a token while it is in use.
	private void closeSessionToken(SigningSession session) {
		GetCertificateResponse certificate = session.certificate;
		session.certificate = null;
		if (certificate != null && certificate.getTokenId() != null) {
			SignatureTokenConnection signatureTokenConnection =
					api.getTokenConnection(certificate.getTokenId());
			if (signatureTokenConnection != null) {
				try {
					signatureTokenConnection.close();
				} catch (Exception e) {
					logger.warn("Unable to close signing session token", e);
				}
			}
		}
	}

	private synchronized void abortActiveSession() {
        cancelPkcs12Add();
        if (cleaningSession) {
            logger.info("WSS connection ended while JavaFX cleanup is pending service={}", System.identityHashCode(this));
            return;
        }
        if (activeSession != null) {
            resultUnknown(activeSession);
            return;
        }
		if (signingCoordinator.release(this)) {
			uiDisplay.finishDssClientSigningSession();
		}
	}

	private synchronized void expireSession(SigningSession expected) {
		synchronized (this) {
			if (activeSession != expected) {
				return;
			}
		}
		Map<String, Object> response = new LinkedHashMap<>();
		response.put("type", "session_expired");
		response.put("sessionId", expected.sessionId);
		if (expected.correlationId != null) {
			response.put("correlationId", expected.correlationId);
		}
		send(response);
        expected.abandoned = true;
        expected.outcomeKey = "signing.local.expired";
		finishWssUiFlow();
	}

	private void handleCancelSession(JsonObject message) {
		String sessionId = getString(message, "sessionId");
		SigningSession session = activeSession;
		if (session != null && session.sessionId.equals(sessionId)) {
            if (session.awaitingResult) { return; }
            session.abandoned = true;
			finishWssUiFlow(session);
		}
	}

	void showInformation(String title, String message) {
		promptWindow.showInformation(title, message);
	}

	private DocumentContext documentContext(JsonObject message) {
		String documentName = getString(message, "documentName");
		if (documentName == null) {
			documentName = getString(message, "documentTitle");
		}
		SigningSession session = activeSession;
		if (session != null && session.documentContext != null) {
			if (documentName == null) {
				documentName = session.documentContext.documentName();
			}
		}
		// The provenance shown to the user is the locally stored association.
		// A network message must not be able to replace this trusted display value.
		return new DocumentContext(documentName, association.getAssociatedUrl());
	}

	private void sendError(String correlationId, String errorCode) {
		sendError(correlationId, errorCode, null);
	}

	private void sendError(String correlationId, String errorCode, Integer failedIndex) {
		sendError(correlationId, errorCode, failedIndex, null);
	}

	private void sendError(String correlationId, String errorCode, Integer failedIndex, String sessionId) {
		logger.warn("Sending DSS client error correlationId={}, code={}", correlationId, errorCode);
		Map<String, Object> response = new LinkedHashMap<>();
		response.put("type", "error");
		if (sessionId != null) {
			response.put("sessionId", sessionId);
		}
		if (correlationId != null) {
			response.put("correlationId", correlationId);
		}
		if (errorCode != null && !errorCode.isBlank()) {
			response.put("errorCode", errorCode);
		}
		if (failedIndex != null) {
			response.put("failedIndex", failedIndex);
		}

		send(response);
	}

	private synchronized CompletableFuture<Void> send(Object message) {
        String json = gson.toJson(message);
        WebSocket socket = webSocket;
        if (json.getBytes(StandardCharsets.UTF_8).length > LocalSigningProtocol.MAX_BYTES) {
            logger.warn("DSS client outgoing message exceeds limit");
            if (socket != null) { socket.sendClose(1009, "message too large"); }
            abortActiveSession();
            return CompletableFuture.failedFuture(new IllegalArgumentException("Outgoing message exceeds limit"));
        }
        rememberResponse(json);
        if (socket != null && !socket.isOutputClosed()) {
            CompletableFuture<WebSocket> operation = sending.thenCompose(ignored -> {
                if (webSocket != socket || socket.isOutputClosed()) {
                    return CompletableFuture.failedFuture(new IllegalStateException("WebSocket changed before sending"));
                }
                return socket.sendText(json, true);
            });
            sending = withSendTimeout(operation);
            CompletableFuture<Void> completed = sending.thenApply(ignored -> null);
            completed.whenComplete((ignored, error) -> {
                if (error != null) { onError(socket, error); }
            });
            return completed;
		} else {
			logger.warn("Cannot send DSS client WebSocket message because socket is not open");
            return CompletableFuture.failedFuture(new IllegalStateException("WebSocket is not open"));
		}
	}

    // The deadline includes time spent waiting behind another send.
    private CompletableFuture<WebSocket> withSendTimeout(CompletableFuture<WebSocket> operation) {
        CompletableFuture<WebSocket> completion = new CompletableFuture<>();
        ScheduledFuture<?> timeout = scheduler.schedule(() -> {
            completion.completeExceptionally(new TimeoutException("DSS client WebSocket send timed out"));
        }, SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        completion.whenComplete((ignored, failure) -> timeout.cancel(false));
        operation.whenComplete((socket, failure) -> {
            if (failure == null) { completion.complete(socket); }
            else { completion.completeExceptionally(failure); }
        });
        return completion;
    }

	private String maskDeviceId(String deviceId) {
		if (deviceId == null || deviceId.length() < 8) {
			return String.valueOf(deviceId);
		}
		return deviceId.substring(0, 8) + "...";
	}

	private String encodeCertificate(CertificateToken certificate) {
		return Base64.getEncoder().encodeToString(certificate.getEncoded());
	}

	private String[] encodeCertificateChain(CertificateToken[] chain) {
		if (chain == null) {
			return new String[0];
		}
		String[] result = new String[chain.length];
		for (int i = 0; i < chain.length; i++) {
			result[i] = encodeCertificate(chain[i]);
		}
		return result;
	}

	private String nonce() {
		byte[] bytes = new byte[16];
		secureRandom.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	static String helloSignature(String secret, String deviceId, String timestamp, String nonce) {
		String data = "dss-client:v2|hello|" + deviceId + "|" + timestamp + "|" + nonce;
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
		} catch (Exception e) {
			throw new IllegalStateException("Impossible de calculer la signature HMAC", e);
		}
	}

	private String getString(JsonObject object, String field) {
		return object.has(field) && !object.get(field).isJsonNull() ? object.get(field).getAsString() : null;
	}

	static List<ToBeSigned> parseDataToSign(JsonObject message) {
		JsonElement dataToSign = message.get("dataToSign");
		if (dataToSign == null || dataToSign.isJsonNull()) {
			throw new IllegalArgumentException("dataToSign est obligatoire");
		}

		List<JsonElement> encodedValues = new ArrayList<>();
		if (dataToSign.isJsonArray()) {
			dataToSign.getAsJsonArray().forEach(encodedValues::add);
		} else {
			encodedValues.add(dataToSign);
		}
		if (encodedValues.isEmpty()) {
			throw new IllegalArgumentException("dataToSign ne peut pas etre une liste vide");
		}
		if (encodedValues.size() > MAX_BATCH_ITEMS) {
			throw new IllegalArgumentException("Le lot dépasse la limite de " + MAX_BATCH_ITEMS + " signatures");
		}

		List<ToBeSigned> valuesToSign = new ArrayList<>(encodedValues.size());
		long batchBytes = 0;
		for (JsonElement encodedValue : encodedValues) {
			if (encodedValue == null || !encodedValue.isJsonPrimitive() || !encodedValue.getAsJsonPrimitive().isString()) {
				throw new IllegalArgumentException("Chaque dataToSign doit etre une chaine Base64");
			}
			byte[] decoded = Base64.getDecoder().decode(encodedValue.getAsString());
			if (decoded.length > MAX_DATA_TO_SIGN_BYTES) {
				throw new IllegalArgumentException("Une donnée à signer dépasse la limite de " + MAX_DATA_TO_SIGN_BYTES + " octets");
			}
			batchBytes += decoded.length;
			if (batchBytes > MAX_BATCH_BYTES) {
				throw new IllegalArgumentException("Le lot dépasse la limite totale de " + MAX_BATCH_BYTES + " octets");
			}
			ToBeSigned toBeSigned = new ToBeSigned();
			toBeSigned.setBytes(decoded);
			valuesToSign.add(toBeSigned);
		}
		return valuesToSign;
	}

	private record DocumentContext(String documentName, String origin) {}

	private static final class SigningSession {
		private final String sessionId;
		private final long receivedNanos = System.nanoTime();
		private final DocumentContext documentContext;
		private volatile String correlationId;
		private volatile GetCertificateResponse certificate;
		private boolean secretRequested;
        private Product selectedProduct;
        private String modeId;
        private String outcomeKey;
        private boolean abandoned;
        private boolean signingStarted;
        private boolean awaitingResult;
        private boolean background;
        private boolean sendAbandoned;
        private CompletableFuture<Void> windowClosed;
        private int signatureCount;
		private List<List<DssClientDocument>> documents;
		private volatile long deadlineNanos;
		private volatile ScheduledFuture<?> timeout;

		private SigningSession(String sessionId, String correlationId, DocumentContext documentContext) {
			this.sessionId = sessionId;
			this.correlationId = correlationId;
			this.documentContext = documentContext;
		}
	}
}
