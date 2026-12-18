package org.esupportail.esupdssclient.dssclient;

import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import eu.europa.esig.dss.enumerations.SignatureAlgorithm;
import eu.europa.esig.dss.enumerations.EncryptionAlgorithm;
import eu.europa.esig.dss.model.SignatureValue;
import eu.europa.esig.dss.model.ToBeSigned;
import eu.europa.esig.dss.model.x509.CertificateToken;
import eu.europa.esig.dss.token.SignatureTokenConnection;
import org.esupportail.esupdssclient.StandaloneUIDisplay;
import org.esupportail.esupdssclient.api.*;
import org.esupportail.esupdssclient.api.flow.BasicOperationStatus;
import org.esupportail.esupdssclient.flow.operation.CoreOperationStatus;
import org.junit.Test;

import java.lang.reflect.Field;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.*;

public class DssClientWebSocketServiceTest {

	@Test
	public void sendsHelloWithV2Signature() throws Exception {
		WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "device-id");
		try {
			context.service.onOpen(context.webSocket);
			JsonObject hello = lastSentMessage(context.webSocket);
			assertEquals("hello", hello.get("type").getAsString());
			assertEquals("device-id", hello.get("deviceId").getAsString());
			assertEquals(DssClientWebSocketService.helloSignature("secret", "device-id",
					hello.get("timestamp").getAsString(), hello.get("nonce").getAsString()),
					hello.get("signature").getAsString());
		} finally {
			context.service.stop();
		}
	}

	@Test
	public void repeatedUpgradeRefusalsStaySilentAndRecoverOnOpen() throws Exception {
		WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "device-id");
		DssClientWebSocketService service = spy(context.service);
		doNothing().when(service).showInformation(anyString(), anyString());
		java.net.http.HttpResponse<?> response = mock(java.net.http.HttpResponse.class);
		when(response.statusCode()).thenReturn(400);
		when(response.uri()).thenReturn(java.net.URI.create("https://signature.example.org/ws"));
		when(response.headers()).thenReturn(java.net.http.HttpHeaders.of(java.util.Map.of(), (name, value) -> true));
		Throwable failure = new java.util.concurrent.CompletionException(
				new java.net.http.WebSocketHandshakeException(response));
		try {
			service.handleConnectionFailure(failure);
			service.handleConnectionFailure(failure);
			assertEquals(DssClientConnectionManager.ConnectionStatus.WEBSOCKET_CONFIGURATION_ERROR,
					context.statuses.get(context.statuses.size() - 1));
			verify(service, never()).showInformation(anyString(), anyString());
			service.onOpen(context.webSocket);
			assertEquals(DssClientConnectionManager.ConnectionStatus.CONNECTING,
					context.statuses.get(context.statuses.size() - 1));
		} finally {
			service.stop();
		}
	}

	@Test
	public void distinguishesServerRefusalFromTransportFailure() throws Exception {
		WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "device-id");
		java.net.http.HttpResponse<?> response = mock(java.net.http.HttpResponse.class);
		when(response.statusCode()).thenReturn(503);
		when(response.uri()).thenReturn(java.net.URI.create("https://signature.example.org/ws"));
		when(response.headers()).thenReturn(java.net.http.HttpHeaders.of(java.util.Map.of(), (name, value) -> true));
		try {
			assertEquals(DssClientConnectionManager.ConnectionStatus.WEBSOCKET_REFUSED,
					context.service.logConnectionFailure(new java.net.http.WebSocketHandshakeException(response)));
			assertEquals(DssClientConnectionManager.ConnectionStatus.DISCONNECTED,
					context.service.logConnectionFailure(new java.io.IOException("Connection refused")));
			when(response.statusCode()).thenReturn(426);
			assertEquals(DssClientConnectionManager.ConnectionStatus.WEBSOCKET_CONFIGURATION_ERROR,
					context.service.logConnectionFailure(new java.net.http.WebSocketHandshakeException(response)));
		} finally {
			context.service.stop();
		}
	}

	@Test
	public void logsHandshakeRefusalWithoutStackTrace() throws Exception {
		WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "device-id");
		ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
				org.slf4j.LoggerFactory.getLogger(DssClientWebSocketService.class);
		ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
				new ch.qos.logback.core.read.ListAppender<>();
		appender.start();
		logger.addAppender(appender);
		try {
			java.net.http.HttpResponse<?> response = mock(java.net.http.HttpResponse.class);
			when(response.statusCode()).thenReturn(401);
			when(response.uri()).thenReturn(java.net.URI.create("https://signature.example.org/ws"));
			when(response.headers()).thenReturn(java.net.http.HttpHeaders.of(java.util.Map.of(), (name, value) -> true));
			context.service.logConnectionFailure(new java.util.concurrent.CompletionException(
					new java.net.http.WebSocketHandshakeException(response)));

			List<ch.qos.logback.classic.spi.ILoggingEvent> warnings = appender.list.stream()
					.filter(event -> event.getLevel() == ch.qos.logback.classic.Level.WARN).toList();
			assertEquals(1, warnings.size());
			assertTrue(warnings.get(0).getFormattedMessage().contains("HTTP 401"));
			org.junit.Assert.assertNull(warnings.get(0).getThrowableProxy());
		} finally {
			logger.detachAppender(appender);
			appender.stop();
			context.service.stop();
		}
	}

	@Test
	public void parsesSingleDataToSign() {
		JsonObject message = JsonParser.parseString("{\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"digestAlgo\":\"SHA256\",\"dataToSign\":\"cHJlbWllcg==\"}").getAsJsonObject();

		List<ToBeSigned> values = DssClientWebSocketService.parseDataToSign(message);

		assertEquals(1, values.size());
		assertArrayEquals("premier".getBytes(StandardCharsets.UTF_8), values.get(0).getBytes());
	}

	@Test
	public void parsesDataToSignListInOrder() {
		JsonObject message = JsonParser.parseString(
				"{\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"digestAlgo\":\"SHA256\",\"dataToSign\":[\"cHJlbWllcg==\",\"ZGV1eGllbWU=\"]}").getAsJsonObject();

		List<ToBeSigned> values = DssClientWebSocketService.parseDataToSign(message);

		assertEquals(2, values.size());
		assertArrayEquals("premier".getBytes(StandardCharsets.UTF_8), values.get(0).getBytes());
		assertArrayEquals("deuxieme".getBytes(StandardCharsets.UTF_8), values.get(1).getBytes());
	}

	@Test(expected = IllegalArgumentException.class)
	public void rejectsEmptyDataToSignList() {
		JsonObject message = JsonParser.parseString("{\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"digestAlgo\":\"SHA256\",\"dataToSign\":[]}").getAsJsonObject();

		DssClientWebSocketService.parseDataToSign(message);
	}

	@Test(expected = IllegalArgumentException.class)
	public void rejectsNonStringDataToSignItem() {
		JsonObject message = JsonParser.parseString("{\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"digestAlgo\":\"SHA256\",\"dataToSign\":[123]}").getAsJsonObject();

		DssClientWebSocketService.parseDataToSign(message);
	}

	@Test(expected = IllegalArgumentException.class)
	public void rejectsTooManyBatchItems() {
		JsonArray items = new JsonArray();
		for (int i = 0; i <= DssClientWebSocketService.MAX_BATCH_ITEMS; i++) {
			items.add("dW4=");
		}
		JsonObject message = new JsonObject();
		message.add("dataToSign", items);
		DssClientWebSocketService.parseDataToSign(message);
	}

	@Test(expected = IllegalArgumentException.class)
	public void rejectsOversizedDataToSign() {
		byte[] bytes = new byte[DssClientWebSocketService.MAX_DATA_TO_SIGN_BYTES + 1];
		JsonObject message = new JsonObject();
		message.addProperty("dataToSign", java.util.Base64.getEncoder().encodeToString(bytes));
		DssClientWebSocketService.parseDataToSign(message);
	}

	@Test(expected = IllegalArgumentException.class)
	public void rejectsOversizedBatch() {
		JsonArray items = new JsonArray();
		byte[] bytes = new byte[DssClientWebSocketService.MAX_DATA_TO_SIGN_BYTES];
		String encoded = java.util.Base64.getEncoder().encodeToString(bytes);
		for (int i = 0; i <= DssClientWebSocketService.MAX_BATCH_BYTES / bytes.length; i++) {
			items.add(encoded);
		}
		JsonObject message = new JsonObject();
		message.add("dataToSign", items);
		DssClientWebSocketService.parseDataToSign(message);
	}

	@Test
	public void reassemblesTextFragments() throws Exception {
		WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "fragmented");
		setField(context.service, "authenticated", false);
		context.statuses.clear();

		receive(context, "{\"type\":\"auth", false);
		assertFalse(context.statuses.contains(DssClientConnectionManager.ConnectionStatus.CONNECTED));

		receive(context, "enticated\"}", true);
		awaitSigning(context.service);
		assertTrue(context.statuses.contains(DssClientConnectionManager.ConnectionStatus.CONNECTED));
	}

	@Test
	public void staleSocketCannotCloseCurrentSocket() throws Exception {
		WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "current");
		WebSocket replacement = mock(WebSocket.class);
		setField(context.service, "webSocket", replacement);

		context.service.onClose(context.webSocket, 1000, "old socket");
		context.service.onError(context.webSocket, new java.io.IOException("old socket"));

		Field field = DssClientWebSocketService.class.getDeclaredField("webSocket");
		field.setAccessible(true);
		assertSame(replacement, field.get(context.service));
	}

	@Test
	public void errorThenCloseDisconnectsOnlyOnceAndSchedulesReconnect() throws Exception {
		WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "error");
		java.util.concurrent.ScheduledFuture<?> heartbeat = mock(java.util.concurrent.ScheduledFuture.class);
		setField(context.service, "heartbeat", heartbeat);
		try {
			context.statuses.clear();
			context.service.onError(context.webSocket, new java.io.IOException("connection lost"));
			context.service.onClose(context.webSocket, 1006, "connection lost");

			assertEquals(List.of(DssClientConnectionManager.ConnectionStatus.DISCONNECTED), context.statuses);
			verify(heartbeat).cancel(true);
			for (String name : List.of("authenticated", "localSigningNegotiated")) {
				Field field = DssClientWebSocketService.class.getDeclaredField(name);
				field.setAccessible(true);
				assertEquals(false, field.get(context.service));
			}
			Field field = DssClientWebSocketService.class.getDeclaredField("reconnect");
			field.setAccessible(true);
			assertTrue(field.get(context.service) instanceof java.util.concurrent.ScheduledFuture<?>);
		} finally {
			context.service.stop();
		}
	}

    @Test
    public void connectionTimeoutUsesCommonDisconnectionAndReconnect() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "connection");
        DssClientWebSocketService service = spy(context.service);
        WebSocket.Builder builder = mock(WebSocket.Builder.class, RETURNS_SELF);
        when(context.api.getAppConfig()).thenReturn(mock(AppConfig.class));
        when(builder.buildAsync(any(), any())).thenReturn(CompletableFuture.failedFuture(
                new java.net.http.HttpTimeoutException("handshake timed out")));
        doReturn(builder).when(service).newWebSocketBuilder();
        setField(service, "webSocket", null);
        try {
            service.connect();
            verify(builder).connectTimeout(DssClientWebSocketService.CONNECTION_TIMEOUT);
            assertEquals(DssClientConnectionManager.ConnectionStatus.DISCONNECTED,
                    context.statuses.get(context.statuses.size() - 1));
            assertEquals(false, fieldValue(service, "connecting"));
            assertEquals(false, fieldValue(service, "authenticated"));
            assertTrue(fieldValue(service, "reconnect") instanceof java.util.concurrent.ScheduledFuture<?>);
        } finally { service.stop(); }
    }

    @Test
    public void connectionCompletingAfterStopIsAborted() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "connection");
        DssClientWebSocketService service = spy(context.service);
        WebSocket.Builder builder = mock(WebSocket.Builder.class, RETURNS_SELF);
        CompletableFuture<WebSocket> connection = new CompletableFuture<>();
        when(context.api.getAppConfig()).thenReturn(mock(AppConfig.class));
        when(builder.buildAsync(any(), any())).thenReturn(connection);
        doReturn(builder).when(service).newWebSocketBuilder();
        setField(service, "webSocket", null);
        service.connect();
        service.stop();
        connection.complete(context.webSocket);
        verify(context.webSocket).abort();
        assertEquals(null, fieldValue(service, "webSocket"));
        assertEquals(null, fieldValue(service, "reconnect"));
    }

    @Test
    public void silentAuthenticationAbortsSocketAndSchedulesReconnect() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "silent");
        java.util.concurrent.ScheduledExecutorService scheduler = timeoutScheduler(context.service);
        try {
            context.service.onOpen(context.webSocket);
            Runnable timeout = scheduledTask(scheduler, DssClientWebSocketService.AUTHENTICATION_TIMEOUT_SECONDS);
            timeout.run();
            verify(context.webSocket).abort();
            assertEquals(null, fieldValue(context.service, "webSocket"));
            assertEquals(false, fieldValue(context.service, "authenticated"));
            assertTrue(fieldValue(context.service, "reconnect") instanceof java.util.concurrent.ScheduledFuture<?>);
        } finally { context.service.stop(); }
    }

    @Test
    public void authenticationResponsesCancelDeadlineAndLateTimersAreIgnored() throws Exception {
        for (String type : List.of("authenticated", "association_pending")) {
            WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), type);
            java.util.concurrent.ScheduledExecutorService scheduler = timeoutScheduler(context.service);
            try {
                context.service.onOpen(context.webSocket);
                Runnable timeout = scheduledTask(scheduler, DssClientWebSocketService.AUTHENTICATION_TIMEOUT_SECONDS);
                java.util.concurrent.ScheduledFuture<?> deadline = (java.util.concurrent.ScheduledFuture<?>) fieldValue(context.service, "authenticationTimeout");
                receive(context, "{\"type\":\"" + type + "\"}", true);
                verify(deadline).cancel(false);
                timeout.run();
                assertSame(context.webSocket, fieldValue(context.service, "webSocket"));
                // A cancelled timer may already have started: changing sockets must still protect the new connection.
                WebSocket replacement = mock(WebSocket.class);
                setField(context.service, "webSocket", replacement);
                timeout.run();
                assertSame(replacement, fieldValue(context.service, "webSocket"));
                verify(context.webSocket, never()).abort();
            } finally { context.service.stop(); }
        }
    }

    @Test
    public void authenticationRefusalDisconnectsWithoutWaitingForServerClose() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "refused");
        timeoutScheduler(context.service);
        try {
            context.service.onOpen(context.webSocket);
            receive(context, "{\"type\":\"authentication_failed\"}", true);
            verify(context.webSocket).abort();
            assertEquals(null, fieldValue(context.service, "authenticationTimeout"));
            assertEquals(null, fieldValue(context.service, "webSocket"));
        } finally { context.service.stop(); }
    }

    @Test
    public void blockedHelloUsesSendDeadlineAndDisconnects() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "hello");
        java.util.concurrent.ScheduledExecutorService scheduler = timeoutScheduler(context.service);
        CompletableFuture<WebSocket> blocked = new CompletableFuture<>();
        when(context.webSocket.sendText(any(), anyBoolean())).thenReturn(blocked);
        try {
            context.service.onOpen(context.webSocket);
            scheduledTask(scheduler, DssClientWebSocketService.SEND_TIMEOUT_SECONDS).run();
            verify(context.webSocket).abort();
            assertEquals(null, fieldValue(context.service, "webSocket"));
            assertEquals(null, fieldValue(context.service, "authenticationTimeout"));
            blocked.complete(context.webSocket);
            assertEquals(null, fieldValue(context.service, "webSocket"));
        } finally { context.service.stop(); }
    }

    @Test
    public void sendTimeoutRejectsQueuedMessagesAndIgnoresLateCompletion() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "send");
        java.util.concurrent.ScheduledExecutorService scheduler = timeoutScheduler(context.service);
        CompletableFuture<WebSocket> blocked = new CompletableFuture<>();
        when(context.webSocket.sendText(any(), anyBoolean())).thenReturn(blocked);
        try {
            receive(context, "{\"type\":\"local_pkcs12_add_cancel\",\"correlationId\":\"first\",\"targetCorrelationId\":\"none\"}", true);
            receive(context, "{\"type\":\"local_pkcs12_add_cancel\",\"correlationId\":\"second\",\"targetCorrelationId\":\"none\"}", true);
            org.mockito.ArgumentCaptor<Runnable> tasks = org.mockito.ArgumentCaptor.forClass(Runnable.class);
            verify(scheduler, times(2)).schedule(tasks.capture(), eq(DssClientWebSocketService.SEND_TIMEOUT_SECONDS), eq(java.util.concurrent.TimeUnit.SECONDS));
            tasks.getAllValues().get(0).run();
            verify(context.webSocket, times(1)).sendText(any(), anyBoolean());
            verify(context.webSocket, times(1)).abort();
            assertEquals(null, fieldValue(context.service, "webSocket"));
            WebSocket replacement = mock(WebSocket.class);
            setField(context.service, "webSocket", replacement);
            tasks.getAllValues().get(1).run();
            blocked.complete(context.webSocket);
            assertSame(replacement, fieldValue(context.service, "webSocket"));
            verify(replacement, never()).abort();
        } finally { context.service.stop(); }
    }

    @Test
    public void completedSendCancelsDeadlineAndStopCancelsAuthentication() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "stop");
        java.util.concurrent.ScheduledExecutorService scheduler = timeoutScheduler(context.service);
        java.util.concurrent.ScheduledFuture<?> sendDeadline = mock(java.util.concurrent.ScheduledFuture.class);
        doReturn(sendDeadline).when(scheduler).schedule(any(Runnable.class),
                eq(DssClientWebSocketService.SEND_TIMEOUT_SECONDS), eq(java.util.concurrent.TimeUnit.SECONDS));
        try {
            context.service.onOpen(context.webSocket);
            Runnable sendTimeout = scheduledTask(scheduler, DssClientWebSocketService.SEND_TIMEOUT_SECONDS);
            Runnable authenticationTimeout = scheduledTask(scheduler, DssClientWebSocketService.AUTHENTICATION_TIMEOUT_SECONDS);
            java.util.concurrent.ScheduledFuture<?> authenticationDeadline = (java.util.concurrent.ScheduledFuture<?>) fieldValue(context.service, "authenticationTimeout");
            verify(authenticationDeadline, never()).cancel(false);
            verify(sendDeadline).cancel(false);
            sendTimeout.run();
            assertSame(context.webSocket, fieldValue(context.service, "webSocket"));
            context.service.stop();
            verify(authenticationDeadline).cancel(false);
            authenticationTimeout.run();
            verify(context.webSocket, times(1)).abort();
            assertEquals(null, fieldValue(context.service, "reconnect"));
        } finally { context.service.stop(); }
    }

    @Test
    public void utf8CounterMatchesEncodingAcrossEverySurrogateBoundary() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "unicode");
        try {
            String payload = "{\"text\":\"aé€😀\ud800x\udc00\"}";
            for (int index = 0; index < payload.length(); index++) {
                receive(context, payload.substring(index, index + 1), false);
                assertEquals(payload.substring(0, index + 1).getBytes(StandardCharsets.UTF_8).length,
                        fieldValue(context.service, "incomingBytes"));
            }
            receive(context, "", true);
            assertEquals(0, fieldValue(context.service, "incomingBytes"));
            assertEquals(false, fieldValue(context.service, "incomingHighSurrogate"));
        } finally { context.service.stop(); }
    }

    @Test
    public void journalSaturationRejectsBeforeOpeningLocalUi() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "budget");
        LocalSigningProtocol protocol = new LocalSigningProtocol(0);
        setField(context.service, "localSigningProtocol", protocol);
        try {
            receive(context, "{\"type\":\"local_keystores_manage_request\",\"correlationId\":\"full\"}", true);
            assertEquals("client.busy", lastSentMessage(context.webSocket).get("errorCode").getAsString());
            verify(context.uiDisplay, never()).manageLocalKeystores(any());
            assertEquals(null, protocol.find("full"));
        } finally { context.service.stop(); }
    }

    @Test
    public void missingPongDisconnectsButMatchingPongCancelsDeadline() throws Exception {
        for (boolean answer : List.of(false, true)) {
            WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "ping");
            java.util.concurrent.ScheduledExecutorService scheduler = timeoutScheduler(context.service);
            try {
                context.service.onOpen(context.webSocket);
                receive(context, "{\"type\":\"authenticated\"}", true);
                heartbeatTask(scheduler).run();
                org.mockito.ArgumentCaptor<java.nio.ByteBuffer> ping = org.mockito.ArgumentCaptor.forClass(java.nio.ByteBuffer.class);
                verify(context.webSocket).sendPing(ping.capture());
                org.mockito.ArgumentCaptor<Runnable> timers = org.mockito.ArgumentCaptor.forClass(Runnable.class);
                verify(scheduler, times(2)).schedule(timers.capture(), eq(DssClientWebSocketService.PONG_TIMEOUT_SECONDS), eq(java.util.concurrent.TimeUnit.SECONDS));
                Runnable deadline = timers.getAllValues().get(1);
                if (answer) {
                    java.util.concurrent.ScheduledFuture<?> pongDeadline = (java.util.concurrent.ScheduledFuture<?>) fieldValue(context.service, "pongTimeout");
                    context.service.onPong(context.webSocket, ping.getValue());
                    verify(pongDeadline).cancel(false);
                    deadline.run();
                    assertSame(context.webSocket, fieldValue(context.service, "webSocket"));
                    heartbeatTask(scheduler).run();
                    verify(context.webSocket, times(2)).sendPing(any());
                } else {
                    context.service.onPong(context.webSocket, java.nio.ByteBuffer.wrap(new byte[16]));
                    deadline.run();
                    verify(context.webSocket).abort();
                    assertEquals(null, fieldValue(context.service, "webSocket"));
                    assertTrue(fieldValue(context.service, "reconnect") instanceof java.util.concurrent.ScheduledFuture<?>);
                }
            } finally { context.service.stop(); }
        }
    }

    @Test
    public void oldPongAndOldTimerCannotValidateOrDisconnectNewConnection() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "old-ping");
        java.util.concurrent.ScheduledExecutorService scheduler = timeoutScheduler(context.service);
        try {
            context.service.onOpen(context.webSocket);
            heartbeatTask(scheduler).run();
            org.mockito.ArgumentCaptor<java.nio.ByteBuffer> ping = org.mockito.ArgumentCaptor.forClass(java.nio.ByteBuffer.class);
            verify(context.webSocket).sendPing(ping.capture());
            org.mockito.ArgumentCaptor<Runnable> timers = org.mockito.ArgumentCaptor.forClass(Runnable.class);
            verify(scheduler, times(2)).schedule(timers.capture(), eq(DssClientWebSocketService.PONG_TIMEOUT_SECONDS), eq(java.util.concurrent.TimeUnit.SECONDS));
            WebSocket replacement = mock(WebSocket.class);
            setField(context.service, "webSocket", replacement);
            context.service.onPong(context.webSocket, ping.getValue());
            timers.getAllValues().get(1).run();
            assertSame(replacement, fieldValue(context.service, "webSocket"));
            verify(replacement, never()).abort();
        } finally { context.service.stop(); }
    }

    private Runnable heartbeatTask(java.util.concurrent.ScheduledExecutorService scheduler) {
        org.mockito.ArgumentCaptor<Runnable> task = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).scheduleAtFixedRate(task.capture(), eq(30L), eq(30L), eq(java.util.concurrent.TimeUnit.SECONDS));
        return task.getValue();
    }

    private java.util.concurrent.ScheduledExecutorService timeoutScheduler(DssClientWebSocketService service) throws Exception {
        java.util.concurrent.ScheduledExecutorService scheduler = mock(java.util.concurrent.ScheduledExecutorService.class);
        when(scheduler.schedule(any(Runnable.class), anyLong(), any(java.util.concurrent.TimeUnit.class)))
                .thenAnswer(invocation -> mock(java.util.concurrent.ScheduledFuture.class));
        when(scheduler.scheduleAtFixedRate(any(Runnable.class), anyLong(), anyLong(), any(java.util.concurrent.TimeUnit.class)))
                .thenReturn(mock(java.util.concurrent.ScheduledFuture.class));
        setField(service, "scheduler", scheduler);
        return scheduler;
    }

    private Runnable scheduledTask(java.util.concurrent.ScheduledExecutorService scheduler, long seconds) {
        org.mockito.ArgumentCaptor<Runnable> task = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler).schedule(task.capture(), eq(seconds), eq(java.util.concurrent.TimeUnit.SECONDS));
        return task.getValue();
    }

    private Object fieldValue(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

	@Test
	public void reconnectBackoffIsBounded() {
		assertEquals(2, DssClientWebSocketService.nextReconnectDelaySeconds(0, false, 1.0));
		assertEquals(32, DssClientWebSocketService.nextReconnectDelaySeconds(4, false, 1.0));
		assertEquals(300, DssClientWebSocketService.nextReconnectDelaySeconds(20, false, 1.5));
		assertEquals(10, DssClientWebSocketService.nextReconnectDelaySeconds(20, true, 1.0));
	}

	@Test
	public void invalidDocumentMetadataNeverReachesConfirmationOrKey() throws Exception {
		for (String metadata : List.of("", ",\"documents\":[]",
				",\"documents\":[[{\"name\":\"contract.pdf\",\"sha256\":\"invalid\"}]]")) {
			WebSocketContext context = context();
			try {
				context.service.handleSignRequest(JsonParser.parseString(
						"{\"sessionId\":\"session-1\",\"correlationId\":\"invalid-documents\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"digestAlgo\":\"SHA256\",\"dataToSign\":\"dW4=\""
								+ metadata + "}").getAsJsonObject());
				verify(context.uiDisplay, times(1)).beginLocalSigning(any(), any());
				verify(context.api, never()).sign(any(SignatureRequest.class));
				verify(context.api, never()).signBatch(any(SignatureBatchRequest.class));
				assertEquals("error", lastSentMessage(context.webSocket).get("type").getAsString());
			} finally {
				context.service.stop();
			}
		}
	}

	@Test
	public void rejectsSignRequestForAnotherSession() throws Exception {
		WebSocketContext context = context();

		context.service.handleSignRequest(JsonParser.parseString(
				"{\"type\":\"sign_request\",\"sessionId\":\"other\",\"correlationId\":\"wrong\","
						+ "\"documents\":[[{\"name\":\"document.pdf\",\"sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}]],\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"dataToSign\":\"dW4=\",\"digestAlgo\":\"SHA256\"}").getAsJsonObject());

		assertEquals("session.invalid", lastSentMessage(context.webSocket).get("errorCode").getAsString());
		verify(context.api, never()).sign(any(SignatureRequest.class));
	}

	@Test
	public void arrayUsesOneBatchApiCallAndReturnsSignatureValuesInOrder() throws Exception {
		WebSocketContext context = context(new DssClientSigningCoordinator(), "device-id", "[[{\"name\":\"first.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"}],[{\"name\":\"second.pdf\",\"sha256\":\"" + "b".repeat(64) + "\"}]]");
		SignatureValue first = new SignatureValue(SignatureAlgorithm.RSA_SHA256, "sig-un".getBytes(StandardCharsets.UTF_8));
		SignatureValue second = new SignatureValue(SignatureAlgorithm.RSA_SHA256, "sig-deux".getBytes(StandardCharsets.UTF_8));
		when(context.api.signBatch(any(SignatureBatchRequest.class))).thenAnswer(invocation -> {
			SignatureBatchRequest request = invocation.getArgument(0);
			request.notifyProgress(1, 2);
			request.notifyProgress(2, 2);
			return new Execution<>(new SignatureBatchResponse(List.of(first, second), null, null));
		});

		context.service.handleSignRequest(JsonParser.parseString(
				"{\"type\":\"sign_request\",\"sessionId\":\"session-1\",\"correlationId\":\"batch-1\","
						+ "\"documents\":[[{\"name\":\"first.pdf\",\"sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}],[{\"name\":\"second.pdf\",\"sha256\":\"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\"}]],\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"dataToSign\":[\"dW4=\",\"ZGV1eA==\"],\"digestAlgo\":\"SHA256\"}").getAsJsonObject());

		org.mockito.ArgumentCaptor<List<List<DssClientDocument>>> documents = org.mockito.ArgumentCaptor.forClass(List.class);
		verify(context.uiDisplay).beginLocalSigning(documents.capture(), eq("https://signature.example.org"));
		assertEquals(2, documents.getValue().size());
		assertEquals("first.pdf", documents.getValue().get(0).get(0).getName());
		assertEquals("a".repeat(64), documents.getValue().get(0).get(0).getSha256());
		assertEquals("second.pdf", documents.getValue().get(1).get(0).getName());
		assertEquals("b".repeat(64), documents.getValue().get(1).get(0).getSha256());
		verify(context.api, times(1)).signBatch(any(SignatureBatchRequest.class));
		verify(context.api, never()).sign(any(SignatureRequest.class));
		JsonObject response = lastSentMessage(context.webSocket);
		assertEquals("sign_response", response.get("type").getAsString());
		assertEquals("c2lnLXVu", response.getAsJsonArray("signatureValues").get(0).getAsString());
		assertEquals("c2lnLWRldXg=", response.getAsJsonArray("signatureValues").get(1).getAsString());
		org.mockito.ArgumentCaptor<CharSequence> payload = org.mockito.ArgumentCaptor.forClass(CharSequence.class);
		verify(context.webSocket, times(4)).sendText(payload.capture(), anyBoolean());
		JsonObject firstProgress = JsonParser.parseString(payload.getAllValues().get(1).toString()).getAsJsonObject();
		JsonObject secondProgress = JsonParser.parseString(payload.getAllValues().get(2).toString()).getAsJsonObject();
		assertEquals("sign_progress", firstProgress.get("type").getAsString());
		assertEquals(1, firstProgress.get("completed").getAsInt());
		assertEquals(2, secondProgress.get("completed").getAsInt());
	}

	@Test
	public void scalarUsesSingleSignatureApiAndResponseFormat() throws Exception {
		WebSocketContext context = context();
		SignatureValue signature = new SignatureValue(SignatureAlgorithm.RSA_SHA256,
				"scalar-signature".getBytes(StandardCharsets.UTF_8));
		when(context.api.sign(any(SignatureRequest.class))).thenReturn(
				new Execution<>(new SignatureResponse(signature, null, null)));

		context.service.handleSignRequest(JsonParser.parseString(
				"{\"type\":\"sign_request\",\"sessionId\":\"session-1\",\"correlationId\":\"scalar-1\","
						+ "\"documents\":[[{\"name\":\"document.pdf\",\"sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}]],\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"dataToSign\":\"dW4=\",\"digestAlgo\":\"SHA256\"}").getAsJsonObject());

		verify(context.uiDisplay, times(2)).setDssClientDeadline(anyLong());
		verify(context.api, times(1)).sign(any(SignatureRequest.class));
		verify(context.api, never()).signBatch(any(SignatureBatchRequest.class));
		JsonObject response = lastSentMessage(context.webSocket);
		assertEquals("sign_response", response.get("type").getAsString());
		assertEquals("c2NhbGFyLXNpZ25hdHVyZQ==", response.get("signatureValue").getAsString());
		assertFalse(response.has("signatureValues"));
		org.mockito.ArgumentCaptor<List<List<DssClientDocument>>> documents = org.mockito.ArgumentCaptor.forClass(List.class);
		verify(context.uiDisplay).beginLocalSigning(documents.capture(), eq("https://signature.example.org"));
		assertEquals(1, documents.getValue().size());
		assertEquals("document.pdf", documents.getValue().get(0).get(0).getName());
		assertEquals("a".repeat(64), documents.getValue().get(0).get(0).getSha256());
	}

	@Test
	public void groupedDocumentsUseOneSignatureAndReachConfirmationInOrder() throws Exception {
		WebSocketContext context = context(new DssClientSigningCoordinator(), "device-id", "[[{\"name\":\"convention.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"},{\"name\":\"annexe.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"}]]");
		SignatureValue signature = new SignatureValue(SignatureAlgorithm.RSA_SHA256,
				"container-signature".getBytes(StandardCharsets.UTF_8));
		when(context.api.sign(any(SignatureRequest.class))).thenReturn(
				new Execution<>(new SignatureResponse(signature, null, null)));
		JsonObject message = new JsonObject();
		message.addProperty("sessionId", "session-1");
		message.addProperty("correlationId", "container");
		message.addProperty("dataToSign", "dW4=");
        message.addProperty("digestAlgo", "SHA256");
		JsonArray files = new JsonArray();
		for (String name : List.of("convention.pdf", "annexe.pdf")) {
			JsonObject file = new JsonObject();
			file.addProperty("name", name);
			file.addProperty("sha256", "a".repeat(64));
			files.add(file);
		}
		JsonArray groups = new JsonArray();
		groups.add(files);
		message.add("documents", groups);
		message.addProperty("serverTimeEpochMs", 1000);
		message.addProperty("deadlineEpochMs", 301000);
		try {
			context.service.handleSignRequest(message);
			verify(context.api).sign(any(SignatureRequest.class));
			verify(context.api, never()).signBatch(any(SignatureBatchRequest.class));
			org.mockito.ArgumentCaptor<List<List<DssClientDocument>>> documents = org.mockito.ArgumentCaptor.forClass(List.class);
			verify(context.uiDisplay).beginLocalSigning(documents.capture(), eq("https://signature.example.org"));
			assertEquals(1, documents.getValue().size());
			assertEquals(2, documents.getValue().get(0).size());
			assertEquals("convention.pdf", documents.getValue().get(0).get(0).getName());
			assertEquals("annexe.pdf", documents.getValue().get(0).get(1).getName());
			assertEquals("sign_response", lastSentMessage(context.webSocket).get("type").getAsString());
		} finally {
			context.service.stop();
		}
	}

	@Test
	public void ignoresMessageOriginWhenConfirmingSignature() throws Exception {
		WebSocketContext context = context();
		SignatureValue signature = new SignatureValue(SignatureAlgorithm.RSA_SHA256,
				"signature".getBytes(StandardCharsets.UTF_8));
		when(context.api.sign(any(SignatureRequest.class))).thenReturn(
				new Execution<>(new SignatureResponse(signature, null, null)));

		context.service.handleSignRequest(JsonParser.parseString(
				"{\"type\":\"sign_request\",\"sessionId\":\"session-1\",\"correlationId\":\"origin\","
						+ "\"documents\":[[{\"name\":\"document.pdf\",\"sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}]],\"origin\":\"https://attacker.example\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"dataToSign\":\"dW4=\",\"digestAlgo\":\"SHA256\"}")
				.getAsJsonObject());

		org.mockito.ArgumentCaptor<List<List<DssClientDocument>>> documents = org.mockito.ArgumentCaptor.forClass(List.class);
		verify(context.uiDisplay).beginLocalSigning(documents.capture(), eq("https://signature.example.org"));
		assertEquals(1, documents.getValue().size());
		assertEquals("document.pdf", documents.getValue().get(0).get(0).getName());
		assertEquals("a".repeat(64), documents.getValue().get(0).get(0).getSha256());
	}

	@Test
	public void connectionStatusRequiresServerAuthenticationAcknowledgement() throws Exception {
		WebSocketContext context = context();

		receive(context, "{\"type\":\"association_pending\"}", true);
		awaitSigning(context.service);
		assertEquals(DssClientConnectionManager.ConnectionStatus.WAITING_APPROVAL,
				context.statuses.get(context.statuses.size() - 1));

		receive(context, "{\"type\":\"authenticated\"}", true);
		awaitSigning(context.service);
		assertEquals(DssClientConnectionManager.ConnectionStatus.CONNECTED,
				context.statuses.get(context.statuses.size() - 1));
	}

	@Test
	public void rejectsSignRequestBeforeServerAuthentication() throws Exception {
		WebSocketContext context = context();
		setField(context.service, "authenticated", false);

		receive(context,
				"{\"type\":\"sign_request\",\"correlationId\":\"unauthenticated\","
						+ "\"documents\":[[{\"name\":\"document.pdf\",\"sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}]],\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"dataToSign\":\"dW4=\",\"digestAlgo\":\"SHA256\"}", true);
		awaitSigning(context.service);

		verify(context.api, never()).sign(any(SignatureRequest.class));
		JsonObject response = lastSentMessage(context.webSocket);
		assertEquals("error", response.get("type").getAsString());
		assertEquals("client.not_authenticated", response.get("errorCode").getAsString());
	}

	@Test
	public void rejectsARequestWhileAnotherAssociationIsSigning() throws Exception {
		DssClientSigningCoordinator coordinator = new DssClientSigningCoordinator();
		WebSocketContext first = context(coordinator, "first");
		WebSocketContext second = contextWithoutSession(coordinator, "second");

		receive(second,
				"{\"type\":\"certificate_request\",\"sessionId\":\"session-2\",\"correlationId\":\"busy\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000}", true);
		awaitSigning(second.service);

		JsonObject response = lastSentMessage(second.webSocket);
		assertEquals("error", response.get("type").getAsString());
		assertEquals("client.busy", response.get("errorCode").getAsString());
		verify(second.api, never()).sign(any(SignatureRequest.class));
		coordinator.release(first.service);
	}

	@Test
	public void batchErrorReturnsFailedIndex() throws Exception {
		WebSocketContext context = context(new DssClientSigningCoordinator(), "device-id", "[[{\"name\":\"first.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"}],[{\"name\":\"second.pdf\",\"sha256\":\"" + "b".repeat(64) + "\"}]]");
		Execution<SignatureBatchResponse> failure = new Execution<>(CoreOperationStatus.NO_KEY);
		failure.setFailedIndex(1);
		when(context.api.signBatch(any(SignatureBatchRequest.class))).thenReturn(failure);

		context.service.handleSignRequest(JsonParser.parseString(
				"{\"type\":\"sign_request\",\"sessionId\":\"session-1\",\"correlationId\":\"batch-error\","
						+ "\"documents\":[[{\"name\":\"first.pdf\",\"sha256\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}],[{\"name\":\"second.pdf\",\"sha256\":\"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\"}]],\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"dataToSign\":[\"dW4=\",\"ZGV1eA==\"],\"digestAlgo\":\"SHA256\"}").getAsJsonObject());

		JsonObject response = lastSentMessage(context.webSocket);
		assertEquals("error", response.get("type").getAsString());
		assertEquals(1, response.get("failedIndex").getAsInt());
	}

	@Test
	public void rejectsChangedDocumentsWithoutSigning() throws Exception {
		WebSocketContext context = context();
		try {
			context.service.handleSignRequest(JsonParser.parseString("{\"sessionId\":\"session-1\",\"correlationId\":\"changed\",\"digestAlgo\":\"SHA256\",\"dataToSign\":\"dW4=\",\"documents\":[[{\"name\":\"changed.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"}]]}").getAsJsonObject());
			assertEquals("error", lastSentMessage(context.webSocket).get("type").getAsString());
			verify(context.api, never()).sign(any(SignatureRequest.class));
		} finally {
			context.service.stop();
		}
	}

	@Test
	public void persistentViewPrecedesCertificateAndConsentFollowsSelection() throws Exception {
		WebSocketContext context = context();
		try {
			org.mockito.InOrder order = inOrder(context.uiDisplay);
			order.verify(context.uiDisplay).startDssClientSigningSession();
			order.verify(context.uiDisplay).setDssClientDeadline(anyLong());
			order.verify(context.uiDisplay).beginLocalSigning(any(), any());
			order.verify(context.uiDisplay).setDssClientSigningStep(StandaloneUIDisplay.DssClientSigningStep.CERTIFICATE);
            order.verify(context.uiDisplay).confirmLocalSigning();
			verify(context.uiDisplay, times(1)).setDssClientDeadline(anyLong());
		} finally {
			context.service.stop();
		}
	}

	@Test
	public void cancelledConsentNeverSendsCertificateToServer() throws Exception {
        WebSocketContext context = context();
        try {
            receive(context, "{\"type\":\"cancel_session\",\"sessionId\":\"session-1\"}", true);
            awaitSigning(context.service);
            when(context.uiDisplay.confirmLocalSigning()).thenReturn(false);
            sendCertificateRequest(context);
            verify(context.api).getCertificate(any());
            assertEquals("user_cancel", lastSentMessage(context.webSocket).get("type").getAsString());
        } finally { context.service.stop(); }
    }

	@Test
	public void cancellationReleasesSessionAndAllowsRetry() throws Exception {
		WebSocketContext context = context();
		try {
			receive(context, "{\"type\":\"cancel_session\",\"sessionId\":\"other\"}", true);
		awaitSigning(context.service);
			verify(context.uiDisplay, never()).finishDssClientSigningSession();
			receive(context, "{\"type\":\"cancel_session\",\"sessionId\":\"session-1\"}", true);
		awaitSigning(context.service);
			verify(context.uiDisplay).finishDssClientSigningSession();
			sendCertificateRequest(context);
			assertEquals("certificate_response", lastSentMessage(context.webSocket).get("type").getAsString());
		} finally {
			context.service.stop();
		}
	}

	@Test
	public void expirationUsesCurrentCorrelationAndAllowsRetry() throws Exception {
		WebSocketContext context = context();
		try {
			Field field = DssClientWebSocketService.class.getDeclaredField("activeSession");
			field.setAccessible(true);
			Object session = field.get(context.service);
			java.lang.reflect.Method expire = DssClientWebSocketService.class.getDeclaredMethod("expireSession", session.getClass());
			expire.setAccessible(true);
			expire.invoke(context.service, session);
			JsonObject response = lastSentMessage(context.webSocket);
			assertEquals("session_expired", response.get("type").getAsString());
			assertEquals("certificate-1", response.get("correlationId").getAsString());
			awaitSigning(context.service);
			sendCertificateRequest(context);
			assertEquals("certificate_response", lastSentMessage(context.webSocket).get("type").getAsString());
		} finally {
			context.service.stop();
		}
	}

	private void sendCertificateRequest(WebSocketContext context) throws Exception {
        int number = context.certificateRequests.incrementAndGet();
		receive(context, "{\"type\":\"certificate_request\",\"sessionId\":\"session-" + number + "\",\"correlationId\":\"certificate-" + number + "\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"documents\":[[{\"name\":\"document.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"}]]}", true);
		awaitSigning(context.service);
	}

	@Test
	public void serverCancellationIsReceivedWhileReviewIsBlockedAndLateResponseIsDiscarded() throws Exception {
		WebSocketContext context = context();
		java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
		java.util.concurrent.CountDownLatch released = new java.util.concurrent.CountDownLatch(1);
		try {
			receive(context, "{\"type\":\"cancel_session\",\"sessionId\":\"session-1\"}", true);
            awaitSigning(context.service);
			clearInvocations(context.webSocket, context.api, context.uiDisplay);
			doAnswer(invocation -> {
				entered.countDown();
				released.await(5, java.util.concurrent.TimeUnit.SECONDS);
				return null;
			}).when(context.uiDisplay).beginLocalSigning(any(), any());
			CompletableFuture<Void> request = CompletableFuture.runAsync(() -> {
				try { sendCertificateRequest(context); } catch (Exception error) { throw new RuntimeException(error); }
			});
			assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
			receive(context, "{\"type\":\"cancel_session\",\"sessionId\":\"session-2\"}", true);
			receive(context, "{\"type\":\"cancel_session\",\"sessionId\":\"session-2\"}", true);
			verify(context.uiDisplay, times(1)).finishDssClientSigningSession();
			released.countDown();
			request.get(5, java.util.concurrent.TimeUnit.SECONDS);
			// Cancellation queues cleanup behind the blocked request and its existing barrier.
			awaitSigning(context.service);
			verify(context.api, never()).getCertificate(any());
			when(context.uiDisplay.confirmLocalSigning()).thenReturn(true);
			sendCertificateRequest(context);
			clearInvocations(context.uiDisplay);
			receive(context, "{\"type\":\"cancel_session\",\"sessionId\":\"old-session\"}", true);
			verify(context.uiDisplay, never()).finishDssClientSigningSession();
			assertEquals("certificate_response", lastSentMessage(context.webSocket).get("type").getAsString());
		} finally {
			released.countDown();
			context.service.stop();
		}
	}

	@Test
	public void lateDeviceResponseAfterServerCancellationIsNeverSent() throws Exception {
		WebSocketContext context = context();
		java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
		java.util.concurrent.CountDownLatch released = new java.util.concurrent.CountDownLatch(1);
		when(context.api.sign(any())).thenAnswer(invocation -> {
			entered.countDown();
			released.await(5, java.util.concurrent.TimeUnit.SECONDS);
			return new Execution<>(new SignatureResponse(new SignatureValue(SignatureAlgorithm.RSA_SHA256, new byte[]{1}), null, null));
		});
		try {
			receive(context, "{\"type\":\"sign_request\",\"sessionId\":\"session-1\",\"correlationId\":\"sign-1\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"digestAlgo\":\"SHA256\",\"dataToSign\":\"dW4=\",\"documents\":[[{\"name\":\"document.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"}]]}", true);
			assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
			receive(context, "{\"type\":\"cancel_session\",\"sessionId\":\"session-1\"}", true);
			released.countDown();
			awaitSigning(context.service);
			verify(context.webSocket, never()).sendText(contains("sign_response"), anyBoolean());
			sendCertificateRequest(context);
			assertEquals("certificate_response", lastSentMessage(context.webSocket).get("type").getAsString());
		} finally {
			released.countDown();
			context.service.stop();
		}
	}

	private void awaitSigning(DssClientWebSocketService service) throws Exception {
		Field field = DssClientWebSocketService.class.getDeclaredField("signingExecutor");
		field.setAccessible(true);
		java.util.concurrent.ExecutorService executor = (java.util.concurrent.ExecutorService) field.get(service);
		executor.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
	}

	@Test
	public void passwordRequestNotifiesServerBeforeCertificateResponseOnlyOnce() throws Exception {
		checkSecretRequested(false);
	}

	@Test
	public void cancelledCertificateRequestDoesNotNotifySecretRequested() throws Exception {
		checkSecretRequested(true);
	}

	private void checkSecretRequested(boolean cancelDuringSelection) throws Exception {
		WebSocketContext context = context();
		Execution<GetCertificateResponse> execution = context.api.getCertificate(new GetCertificateRequest());
		String cancellation = "{\"type\":\"cancel_session\",\"sessionId\":\"session-1\"}";
		receive(context, cancellation, true);
		awaitSigning(context.service);
		clearInvocations(context.webSocket, context.uiDisplay);
		java.util.concurrent.atomic.AtomicReference<Runnable> listener = new java.util.concurrent.atomic.AtomicReference<>();
		java.util.concurrent.atomic.AtomicReference<Runnable> savedListener = new java.util.concurrent.atomic.AtomicReference<>();
		doAnswer(invocation -> {
			listener.set(invocation.getArgument(0));
			return null;
		}).when(context.uiDisplay).setDssClientPasswordRequested(any());
		when(context.api.getCertificate(any(GetCertificateRequest.class))).thenAnswer(invocation -> {
			Runnable passwordRequested = listener.get();
			assertTrue(passwordRequested != null);
			savedListener.set(passwordRequested);
			if (cancelDuringSelection) {
				receive(context, cancellation.replace("session-1", "session-2"), true);
			}
			passwordRequested.run();
			passwordRequested.run();
			if (!cancelDuringSelection) {
				JsonObject progress = lastSentMessage(context.webSocket);
				assertEquals("workflow_progress", progress.get("type").getAsString());
				assertEquals("unlocking", progress.get("phase").getAsString());
				assertEquals("session-2", progress.get("sessionId").getAsString());
				assertEquals("certificate-2", progress.get("correlationId").getAsString());
			}
			return execution;
		});
		try {
			sendCertificateRequest(context);
			assertTrue(listener.get() == null);
			// A delayed callback after certificate_response must also be ignored.
			savedListener.get().run();
			org.mockito.ArgumentCaptor<CharSequence> payload = org.mockito.ArgumentCaptor.forClass(CharSequence.class);
			verify(context.webSocket, atLeastOnce()).sendText(payload.capture(), anyBoolean());
			long notifications = payload.getAllValues().stream()
					.map(value -> JsonParser.parseString(value.toString()).getAsJsonObject())
					.filter(message -> message.has("phase") && "unlocking".equals(message.get("phase").getAsString()))
					.count();
			if (cancelDuringSelection) {
				assertEquals(0, notifications);
			} else {
				assertEquals(1, notifications);
				assertEquals("certificate_response", lastSentMessage(context.webSocket).get("type").getAsString());
			}
		} finally {
			context.service.stop();
		}
	}

	@Test
	public void cancellationClosesRetainedCertificateConnection() throws Exception {
		WebSocketContext context = context();
		SignatureTokenConnection signatureTokenConnection =
				mock(SignatureTokenConnection.class);
		when(context.api.getTokenConnection(any(TokenId.class))).thenReturn(signatureTokenConnection);
		try {
			receive(context,
					"{\"type\":\"cancel_session\",\"sessionId\":\"session-1\"}", true);
			awaitSigning(context.service);
			verify(signatureTokenConnection).close();
		} finally {
			context.service.stop();
		}
	}

	@Test
	public void cancellationDuringCertificateSelectionClosesLateConnection() throws Exception {
		WebSocketContext context = context();
		Execution<GetCertificateResponse> execution = context.api.getCertificate(new GetCertificateRequest());
		String cancellation = "{\"type\":\"cancel_session\",\"sessionId\":\"session-1\"}";
		receive(context, cancellation, true);
		awaitSigning(context.service);
		SignatureTokenConnection signatureTokenConnection =
				mock(SignatureTokenConnection.class);
		when(context.api.getTokenConnection(any(TokenId.class))).thenReturn(signatureTokenConnection);
		when(context.api.getCertificate(any(GetCertificateRequest.class))).thenAnswer(invocation -> {
			receive(context, cancellation.replace("session-1", "session-2"), true);
			return execution;
		});
		try {
			sendCertificateRequest(context);
			verify(signatureTokenConnection).close();
		} finally {
			context.service.stop();
		}
	}

	@Test
	public void stopClosesRetainedCertificateConnection() throws Exception {
		WebSocketContext context = context();
		SignatureTokenConnection signatureTokenConnection =
				mock(SignatureTokenConnection.class);
		when(context.api.getTokenConnection(any(TokenId.class))).thenReturn(signatureTokenConnection);
		context.service.stop();
		verify(signatureTokenConnection, org.mockito.Mockito.timeout(5000)).close();
	}

    @Test
    public void negotiatesExtensionOnlyInAuthenticatedWindow() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "device");
        try {
            receive(context, "{\"type\":\"authenticated\"}", true);
            receive(context, "{\"type\":\"protocol_capabilities_request\",\"correlationId\":\"neg\",\"supportedExtensions\":[\"local-signing-v1\"]}", true);
            assertEquals("local-signing-v1", lastSentMessage(context.webSocket).getAsJsonArray("extensions").get(0).getAsString());
            when(context.api.detectProducts()).thenReturn(List.of(new OpenSC("1", true)));
            receive(context, "{\"type\":\"local_modes_request\",\"correlationId\":\"modes\"}", true);
            awaitSigning(context.service);
            JsonObject inventory = lastSentMessage(context.webSocket);
            assertEquals("local_modes_response", inventory.get("type").getAsString());
            assertEquals("OPENSC", inventory.getAsJsonArray("modes").get(0).getAsJsonObject().get("kind").getAsString());
            verify(context.uiDisplay, never()).startDssClientSigningSession();
        } finally { context.service.stop(); }
    }

    @Test
    public void rejectsExtensionCommandsWithoutNegotiation() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "device");
        try {
            setField(context.service, "localSigningNegotiated", false);
            receive(context, "{\"type\":\"local_modes_request\",\"correlationId\":\"m\"}", true);
            assertEquals("protocol.unsupported", lastSentMessage(context.webSocket).get("errorCode").getAsString());
            verify(context.api, never()).detectProducts();
        } finally { context.service.stop(); }
    }

    @Test
    public void negotiatedModeIsImposedAndUnknownModeNeverFallsBack() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "device");
        try {
            setField(context.service, "localSigningNegotiated", true);
            when(context.api.detectProducts()).thenReturn(List.of(new OpenSC("1", true)));
            String request = "{\"type\":\"certificate_request\",\"sessionId\":\"s\",\"correlationId\":\"c\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"selectedMode\":{\"inventoryId\":\"old\",\"modeId\":\"unknown\"},\"documents\":[[{\"name\":\"doc\",\"sha256\":\"" + "a".repeat(64) + "\"}]]}";
            receive(context, request, true);
            awaitSigning(context.service);
            assertEquals("mode.unknown", lastSentMessage(context.webSocket).get("errorCode").getAsString());
            verify(context.api, never()).getCertificate(any());
        } finally { context.service.stop(); }
    }

    @Test
    public void closesWindowAfterSignResponseAndProcessesResultInBackground() throws Exception {
        WebSocketContext context = context();
        try {
            setField(context.service, "localSigningNegotiated", true);
            Field sessionField = DssClientWebSocketService.class.getDeclaredField("activeSession");
            sessionField.setAccessible(true);
            Object session = sessionField.get(context.service);
            SignatureTokenConnection token = mock(SignatureTokenConnection.class);
            when(context.api.getTokenConnection(any())).thenReturn(token);
            SignatureValue value = new SignatureValue();
            value.setValue(new byte[] {1});
            SignatureResponse signature = new SignatureResponse(value, null, null);
            when(context.api.sign(any())).thenReturn(new Execution<>(signature));
            String request = "{\"type\":\"sign_request\",\"sessionId\":\"session-1\",\"correlationId\":\"sign-new\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"digestAlgo\":\"SHA256\",\"dataToSign\":\"dW4=\",\"documents\":[[{\"name\":\"document.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"}]]}";
            receive(context, request, true);
            awaitSigning(context.service);
            assertEquals("sign_response", lastSentMessage(context.webSocket).get("type").getAsString());
            verify(token).close();
            verify(context.uiDisplay, times(1)).finishDssClientSigningSession();
            receive(context, request, true);
            verify(context.api, times(1)).sign(any());
            String result = "{\"type\":\"session_result\",\"sessionId\":\"session-1\",\"correlationId\":\"r\",\"status\":\"SUCCEEDED\",\"finalizedIndexes\":[0]}";
            receive(context, result, true);
            awaitSigning(context.service);
            assertEquals("session_result_ack", lastSentMessage(context.webSocket).get("type").getAsString());
            verify(context.uiDisplay, times(1)).finishDssClientSigningSession();
            receive(context, result, true);
            verify(context.uiDisplay, times(1)).finishDssClientSigningSession();
            assertEquals("session_result_ack", lastSentMessage(context.webSocket).get("type").getAsString());
        } finally { context.service.stop(); }
    }

    @Test
    public void replayConflictDoesNotCancelOriginalSession() throws Exception {
        WebSocketContext context = context();
        try {
            setField(context.service, "localSigningNegotiated", true);
            when(context.api.detectProducts()).thenReturn(List.of());
            receive(context, "{\"type\":\"local_modes_request\",\"correlationId\":\"same\"}", true);
            awaitSigning(context.service);
            receive(context, "{\"type\":\"local_modes_request\",\"correlationId\":\"same\",\"extra\":1}", true);
            assertEquals("command.replay_conflict", lastSentMessage(context.webSocket).get("errorCode").getAsString());
            verify(context.uiDisplay, never()).finishDssClientSigningSession();
        } finally { context.service.stop(); }
    }

    @Test
    public void selectedModeSurvivesInventoryChangesAndIsPassedToCertificateFlow() throws Exception {
        WebSocketContext context = context();
        try {
            receive(context, "{\"type\":\"cancel_session\",\"sessionId\":\"session-1\"}", true);
            awaitSigning(context.service);
            setField(context.service, "localSigningNegotiated", true);
            OpenSC product = new OpenSC("1", true);
            when(context.api.detectProducts()).thenReturn(List.of(product));
            String id = new LocalSigningModes(context.api, new DssClientAssociation("https://signature.example.org", "device-id", "secret", "wss://signature.example.org/ws")).id(product);
            String request = "{\"type\":\"certificate_request\",\"sessionId\":\"new-session\",\"correlationId\":\"new-certificate\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"selectedMode\":{\"inventoryId\":\"old-inventory\",\"modeId\":\"" + id + "\"},\"documents\":[[{\"name\":\"document.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"}]]}";
            receive(context, request, true);
            awaitSigning(context.service);
            org.mockito.ArgumentCaptor<GetCertificateRequest> capture = org.mockito.ArgumentCaptor.forClass(GetCertificateRequest.class);
            verify(context.api).getCertificate(capture.capture());
            assertSame(product, capture.getValue().getSelectedProduct());
            assertTrue(capture.getValue().isLocalSigning());
            assertEquals("certificate_response", lastSentMessage(context.webSocket).get("type").getAsString());
        } finally { context.service.stop(); }
    }

    @Test
    public void disconnectedFinalizationAcceptsLateResultWithoutResumingSigning() throws Exception {
        WebSocketContext context = context();
        try {
            setField(context.service, "localSigningNegotiated", true);
            Field field = DssClientWebSocketService.class.getDeclaredField("activeSession");
            field.setAccessible(true);
            Object session = field.get(context.service);
            setField(session, "awaitingResult", true);
            setField(session, "signatureCount", 1);
            context.service.onClose(context.webSocket, 1006, "lost");
            awaitSigning(context.service);
            verify(context.uiDisplay).finishLocalSigningWithOutcome("signing.local.unknown");
            setField(context.service, "webSocket", context.webSocket);
            setField(context.service, "authenticated", true);
            setField(context.service, "localSigningNegotiated", true);
            receive(context, "{\"type\":\"sign_request\",\"sessionId\":\"session-1\",\"correlationId\":\"late-sign\"}", true);
            assertEquals("session.invalid", lastSentMessage(context.webSocket).get("errorCode").getAsString());
            receive(context, "{\"type\":\"session_result\",\"sessionId\":\"session-1\",\"correlationId\":\"late-result\",\"status\":\"SUCCEEDED\",\"finalizedIndexes\":[0]}", true);
            assertEquals("session_result_ack", lastSentMessage(context.webSocket).get("type").getAsString());
            verify(context.api, never()).sign(any());
        } finally { context.service.stop(); }
    }

    @Test
    public void pkcs12CancellationHasOwnAcknowledgementAndDoesNotDeleteAnything() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "device");
        try {
            setField(context.service, "localSigningNegotiated", true);
            String cancel = "{\"type\":\"local_pkcs12_add_cancel\",\"correlationId\":\"cancel\",\"targetCorrelationId\":\"finished-or-unknown\"}";
            receive(context, cancel, true);
            receive(context, cancel, true);
            assertEquals("local_pkcs12_add_cancel_ack", lastSentMessage(context.webSocket).get("type").getAsString());
            verify(context.api, never()).matchingProductAdapters(any());
            verify(context.uiDisplay, never()).addLocalPkcs12(any(), any(), any());
        } finally { context.service.stop(); }
    }

    @Test
    public void fragmentedUnicodeMessageEnforcesByteLimitAndRejectsDuplicateProperties() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "device");
        try {
            receive(context, "{\"type\":\"local_modes_request\",\"type\":\"sign_request\"}", true);
            verify(context.api, never()).sign(any());
            String fragment = "é".repeat(600000);
            receive(context, fragment, false);
            receive(context, fragment, false);
            verify(context.webSocket).sendClose(1009, "message too large");
        } finally { context.service.stop(); }
    }

    @Test
    public void opensKeystoreManagementOnceAndReplaysResponse() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "device");
        try {
            String request = "{\"type\":\"local_keystores_manage_request\",\"correlationId\":\"manage\"}";
            receive(context, request, true);
            awaitSigning(context.service);
            JsonObject response = lastSentMessage(context.webSocket);
            assertEquals("local_keystores_manage_response", response.get("type").getAsString());
            assertEquals("manage", response.get("correlationId").getAsString());
            assertEquals(2, response.size());
            receive(context, request, true);
            verify(context.uiDisplay, times(1)).manageLocalKeystores(context.api);
            assertEquals(response, lastSentMessage(context.webSocket));
            receive(context, "{\"type\":\"local_keystores_manage_request\",\"correlationId\":\"manage\",\"extra\":1}", true);
            assertEquals("command.replay_conflict", lastSentMessage(context.webSocket).get("errorCode").getAsString());
            verify(context.api, never()).sign(any());
        } finally { context.service.stop(); }
    }

    @Test
    public void keystoreOpeningExcludesConcurrentRequestsAcrossAssociations() throws Exception {
        DssClientSigningCoordinator coordinator = new DssClientSigningCoordinator();
        WebSocketContext first = contextWithoutSession(coordinator, "first");
        WebSocketContext second = contextWithoutSession(coordinator, "second");
        java.util.concurrent.CountDownLatch opening = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        try {
            doAnswer(invocation -> {
                opening.countDown();
                assertTrue(release.await(5, java.util.concurrent.TimeUnit.SECONDS));
                return null;
            }).when(first.uiDisplay).manageLocalKeystores(first.api);
            receive(first, "{\"type\":\"local_keystores_manage_request\",\"correlationId\":\"open\"}", true);
            assertTrue(opening.await(5, java.util.concurrent.TimeUnit.SECONDS));
            String request = "{\"type\":\"local_keystores_manage_request\",\"correlationId\":\"busy\"}";
            receive(first, request, true);
            assertEquals("client.busy", lastSentMessage(first.webSocket).get("errorCode").getAsString());
            receive(second, request, true);
            assertEquals("client.busy", lastSentMessage(second.webSocket).get("errorCode").getAsString());
            verify(second.uiDisplay, never()).manageLocalKeystores(any());
            release.countDown();
            awaitSigning(first.service);
            receive(second, "{\"type\":\"local_keystores_manage_request\",\"correlationId\":\"available\"}", true);
            awaitSigning(second.service);
            assertEquals("local_keystores_manage_response", lastSentMessage(second.webSocket).get("type").getAsString());
        } finally {
            release.countDown();
            first.service.stop();
            second.service.stop();
        }
    }

    @Test
    public void keystoreManagementRequiresAuthenticationAndNegotiation() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "device");
        try {
            String request = "{\"type\":\"local_keystores_manage_request\",\"correlationId\":\"manage\"}";
            setField(context.service, "authenticated", false);
            receive(context, request, true);
            assertEquals("client.not_authenticated", lastSentMessage(context.webSocket).get("errorCode").getAsString());
            setField(context.service, "authenticated", true);
            setField(context.service, "localSigningNegotiated", false);
            receive(context, request, true);
            assertEquals("protocol.unsupported", lastSentMessage(context.webSocket).get("errorCode").getAsString());
            verify(context.uiDisplay, never()).manageLocalKeystores(any());
        } finally { context.service.stop(); }
    }

    @Test
    public void keystoreManagementRefusesBusyClientAndReportsOpeningFailure() throws Exception {
        WebSocketContext context = context();
        try {
            receive(context, "{\"type\":\"local_keystores_manage_request\",\"correlationId\":\"busy\"}", true);
            assertEquals("client.busy", lastSentMessage(context.webSocket).get("errorCode").getAsString());
            verify(context.uiDisplay, never()).manageLocalKeystores(any());
        } finally { context.service.stop(); }
        WebSocketContext idle = contextWithoutSession(new DssClientSigningCoordinator(), "idle");
        try {
            doThrow(new IllegalStateException("local failure")).doNothing().when(idle.uiDisplay).manageLocalKeystores(idle.api);
            receive(idle, "{\"type\":\"local_keystores_manage_request\",\"correlationId\":\"failure\"}", true);
            awaitSigning(idle.service);
            assertEquals("mode.unavailable", lastSentMessage(idle.webSocket).get("errorCode").getAsString());
            receive(idle, "{\"type\":\"local_keystores_manage_request\",\"correlationId\":\"retry\"}", true);
            awaitSigning(idle.service);
            assertEquals("local_keystores_manage_response", lastSentMessage(idle.webSocket).get("type").getAsString());
        } finally { idle.service.stop(); }
    }

    @Test
    public void pkcs12AddPersistsOnceAndCanBeDiscoveredWithoutPath() throws Exception {
        DssClientSigningCoordinator coordinator = spy(new DssClientSigningCoordinator());
        WebSocketContext context = contextWithoutSession(coordinator, "device");
        DssClientWebSocketService contender = mock(DssClientWebSocketService.class);
        CompletableFuture<Void> windowClosed = new CompletableFuture<>();
        when(context.uiDisplay.finishDssClientSigningSession()).thenReturn(windowClosed);
        try {
            setField(context.service, "localSigningNegotiated", true);
            ConfiguredKeystore product = new ConfiguredKeystore();
            product.setType(KeystoreType.PKCS12);
            product.setUrl("file:/private/user/new.p12");
            product.setToBeSaved(true);
            org.esupportail.esupdssclient.keystore.KeystoreProductAdapter adapter = mock(org.esupportail.esupdssclient.keystore.KeystoreProductAdapter.class);
            when(context.uiDisplay.addLocalPkcs12(any(), any(), any())).thenReturn(product);
            when(context.api.matchingProductAdapters(product)).thenReturn(List.of(new Match(adapter, product)));
            String request = "{\"type\":\"local_pkcs12_add_request\",\"correlationId\":\"add\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000}";
            receive(context, request, true);
            awaitSigning(context.service);
            assertEquals("local_pkcs12_add_response", lastSentMessage(context.webSocket).get("type").getAsString());
            assertFalse(lastSentMessage(context.webSocket).toString().contains("private"));
            assertFalse(product.isToBeSaved());
            receive(context, request, true);
            verify(adapter, times(1)).saveKeystore(product);
            verify(context.uiDisplay, times(1)).addLocalPkcs12(any(), any(), any());
            verify(context.api, never()).sign(any());
            assertFalse(coordinator.acquire(contender));
            windowClosed.complete(null);
            awaitSigning(context.service);
            verify(coordinator, times(1)).release(context.service);
            assertTrue(coordinator.acquire(contender));
            coordinator.release(contender);
        } finally { windowClosed.complete(null); context.service.stop(); }
    }

    @Test
    public void cancelledPkcs12AddNeverPersistsLateLocalResult() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "device");
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch released = new java.util.concurrent.CountDownLatch(1);
        try {
            setField(context.service, "localSigningNegotiated", true);
            ConfiguredKeystore product = new ConfiguredKeystore();
            product.setType(KeystoreType.PKCS12);
            when(context.uiDisplay.addLocalPkcs12(any(), any(), any())).thenAnswer(invocation -> {
                started.countDown();
                assertTrue(released.await(5, java.util.concurrent.TimeUnit.SECONDS));
                return product;
            });
            receive(context, "{\"type\":\"local_pkcs12_add_request\",\"correlationId\":\"add\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000}", true);
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
            receive(context, "{\"type\":\"local_pkcs12_add_cancel\",\"correlationId\":\"cancel\",\"targetCorrelationId\":\"add\"}", true);
            released.countDown();
            awaitSigning(context.service);
            verify(context.api, never()).matchingProductAdapters(any());
            assertEquals("local_pkcs12_add_cancel_ack", lastSentMessage(context.webSocket).get("type").getAsString());
        } finally { released.countDown(); context.service.stop(); }
    }

    @Test
    public void pkcs12CancellationWaitsForWorkerThenWindowBeforeReleasing() throws Exception {
        checkPkcs12Cleanup(false);
    }

    @Test
    public void pkcs12CancellationWaitsForWindowThenWorkerBeforeReleasing() throws Exception {
        checkPkcs12Cleanup(true);
    }

    private void checkPkcs12Cleanup(boolean closeFirst) throws Exception {
        DssClientSigningCoordinator coordinator = spy(new DssClientSigningCoordinator());
        WebSocketContext first = contextWithoutSession(coordinator, "first");
        WebSocketContext second = contextWithoutSession(coordinator, "second");
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch finishWorker = new java.util.concurrent.CountDownLatch(1);
        CompletableFuture<Void> windowClosed = new CompletableFuture<>();
        when(first.uiDisplay.finishDssClientSigningSession()).thenReturn(windowClosed);
        when(first.uiDisplay.addLocalPkcs12(any(), any(), any())).thenAnswer(invocation -> {
            started.countDown();
            assertTrue(finishWorker.await(5, java.util.concurrent.TimeUnit.SECONDS));
            return null;
        });
        try {
            receive(first, "{\"type\":\"local_pkcs12_add_request\",\"correlationId\":\"add\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000}", true);
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
            receive(first, "{\"type\":\"local_pkcs12_add_cancel\",\"correlationId\":\"cancel\",\"targetCorrelationId\":\"add\"}", true);
            assertFalse(coordinator.acquire(second.service));
            if (closeFirst) {
                windowClosed.complete(null);
                assertFalse(coordinator.acquire(second.service));
                finishWorker.countDown();
                awaitSigning(first.service);
            } else {
                finishWorker.countDown();
                awaitSigning(first.service);
                assertFalse(coordinator.acquire(second.service));
                receive(first, "{\"type\":\"local_keystores_manage_request\",\"correlationId\":\"busy\"}", true);
                assertEquals("client.busy", lastSentMessage(first.webSocket).get("errorCode").getAsString());
                first.service.onClose(first.webSocket, 1006, "cleanup pending");
                windowClosed.complete(null);
            }
            verify(first.uiDisplay, times(1)).finishDssClientSigningSession();
            verify(first.uiDisplay).setDssClientCancellation(null);
            verify(coordinator, times(1)).release(first.service);
            assertTrue(coordinator.acquire(second.service));
            coordinator.release(second.service);
        } finally {
            finishWorker.countDown();
            windowClosed.complete(null);
            first.service.stop();
            second.service.stop();
        }
    }

    @Test
    public void lateResultDoesNotCloseWindowOwnedByAnotherAssociation() throws Exception {
        DssClientSigningCoordinator coordinator = new DssClientSigningCoordinator();
        WebSocketContext first = context(coordinator, "first");
        WebSocketContext second = null;
        try {
            setField(first.service, "localSigningNegotiated", true);
            Field field = DssClientWebSocketService.class.getDeclaredField("activeSession");
            field.setAccessible(true);
            Object session = field.get(first.service);
            setField(session, "awaitingResult", true);
            setField(session, "signatureCount", 1);
            first.service.onClose(first.webSocket, 1006, "lost");
            awaitSigning(first.service);
            second = context(coordinator, "second");
            setField(first.service, "webSocket", first.webSocket);
            setField(first.service, "authenticated", true);
            setField(first.service, "localSigningNegotiated", true);
            first.service.onText(first.webSocket, "{\"type\":\"session_result\",\"sessionId\":\"session-1\",\"correlationId\":\"late\",\"status\":\"SUCCEEDED\",\"finalizedIndexes\":[0]}", true);
            assertEquals("session_result_ack", lastSentMessage(first.webSocket).get("type").getAsString());
            verify(first.uiDisplay, never()).finishDssClientSigningSession();
        } finally {
            first.service.stop();
            if (second != null) { second.service.stop(); }
        }
    }

    @Test
    public void serializesTextSendsUntilPreviousSendCompletes() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "device");
        try {
            CompletableFuture<WebSocket> pending = new CompletableFuture<>();
            when(context.webSocket.sendText(any(), anyBoolean())).thenReturn(pending)
                    .thenReturn(CompletableFuture.completedFuture(context.webSocket));
            receive(context, "{\"type\":\"local_modes_request\",\"correlationId\":\"a\"}", true);
            receive(context, "{\"type\":\"local_modes_request\",\"correlationId\":\"b\"}", true);
            awaitSigning(context.service);
            verify(context.webSocket, times(1)).sendText(any(), anyBoolean());
            pending.complete(context.webSocket);
            verify(context.webSocket, times(2)).sendText(any(), anyBoolean());
        } finally { context.service.stop(); }
    }

    @Test
    public void signingRequiresNegotiatedContractAndNeverOpensHistoricalFlow() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "device");
        try {
            setField(context.service, "localSigningNegotiated", false);
            for (String type : List.of("certificate_request", "sign_request")) {
                context.service.onText(context.webSocket, "{\"type\":\"" + type + "\",\"sessionId\":\"s\",\"correlationId\":\"" + type + "\"}", true);
                assertEquals("protocol.unsupported", lastSentMessage(context.webSocket).get("errorCode").getAsString());
            }
            verify(context.uiDisplay, never()).startDssClientSigningSession();
            verify(context.api, never()).getCertificate(any());
            verify(context.api, never()).sign(any());
        } finally { context.service.stop(); }
    }

    @Test
    public void certificateRequestRequiresWebSelectedMode() throws Exception {
        WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "device");
        try {
            context.service.onText(context.webSocket, "{\"type\":\"certificate_request\",\"sessionId\":\"s\",\"correlationId\":\"c\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000}", true);
            assertEquals("protocol.invalid", lastSentMessage(context.webSocket).get("errorCode").getAsString());
            verify(context.uiDisplay, never()).startDssClientSigningSession();
            verify(context.api, never()).getCertificate(any());
        } finally { context.service.stop(); }
    }

    @Test public void associationOwnershipIsRetainedUntilJavaFxCloseCompletesAfterAck() throws Exception {
        DssClientSigningCoordinator coordinator = new DssClientSigningCoordinator();
        WebSocketContext first = context(coordinator, "first");
        WebSocketContext second = contextWithoutSession(coordinator, "second");
        CompletableFuture<Void> windowClosed = new CompletableFuture<>();
        try {
            when(first.uiDisplay.finishDssClientSigningSession()).thenReturn(windowClosed);
            Field active = DssClientWebSocketService.class.getDeclaredField("activeSession");
            active.setAccessible(true);
            Object session = active.get(first.service);
            setField(session, "awaitingResult", true);
            setField(session, "signatureCount", 2);
            first.service.onText(first.webSocket, "{\"type\":\"session_result\",\"sessionId\":\"session-1\",\"correlationId\":\"result\",\"status\":\"SUCCEEDED\",\"finalizedIndexes\":[0,1]}", true);
            assertEquals("session_result_ack", lastSentMessage(first.webSocket).get("type").getAsString());
            awaitSigning(first.service);
            assertFalse(coordinator.acquire(second.service));
            first.service.onClose(first.webSocket, 1006, "disconnect while closing window");
            assertFalse(coordinator.acquire(second.service));
            windowClosed.complete(null);
            assertTrue(coordinator.acquire(second.service));
            coordinator.release(second.service);
            setField(first.service, "webSocket", first.webSocket);
            setField(first.service, "authenticated", true);
            setField(first.service, "localSigningNegotiated", true);
            first.service.onText(first.webSocket, "{\"type\":\"session_result\",\"sessionId\":\"session-1\",\"correlationId\":\"result\",\"status\":\"SUCCEEDED\",\"finalizedIndexes\":[0,1]}", true);
            verify(first.uiDisplay, times(1)).finishDssClientSigningSession();
        } finally {
            windowClosed.complete(null);
            first.service.stop();
            second.service.stop();
        }
    }

    @Test public void delayedSignResponseClosesOnlyOnSuccessAndEarlyResultDoesNotDoubleClose() throws Exception {
        checkDelayedSignResponse(false);
    }

    @Test public void abandonedPendingSignResponseReleasesPostWithoutLateWindowClose() throws Exception {
        checkDelayedSignResponse(true);
    }

    private void checkDelayedSignResponse(boolean abandon) throws Exception {
        DssClientSigningCoordinator coordinator = new DssClientSigningCoordinator();
        WebSocketContext context = context(coordinator, "device");
        WebSocketContext other = contextWithoutSession(coordinator, "other");
        CompletableFuture<WebSocket> pending = new CompletableFuture<>();
        try {
            when(context.webSocket.sendText(any(), anyBoolean())).thenAnswer(invocation -> {
                JsonObject message = JsonParser.parseString(invocation.getArgument(0).toString()).getAsJsonObject();
                if ("sign_response".equals(message.get("type").getAsString())) { return pending; }
                return CompletableFuture.completedFuture(context.webSocket);
            });
            when(context.api.sign(any())).thenReturn(new Execution<>(new SignatureResponse(
                    new SignatureValue(SignatureAlgorithm.RSA_SHA256, new byte[] {1}), null, null)));
            receive(context, "{\"type\":\"sign_request\",\"sessionId\":\"session-1\",\"correlationId\":\"sign-delayed\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"digestAlgo\":\"SHA256\",\"dataToSign\":\"dW4=\",\"documents\":[[{\"name\":\"document.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"}]]}", true);
            awaitSigning(context.service);
            verify(context.uiDisplay, never()).finishDssClientSigningSession();
            if (abandon) {
                CompletableFuture<Void> outcomeClosed = new CompletableFuture<>();
                when(context.uiDisplay.finishLocalSigningWithOutcome("signing.local.unknown")).thenReturn(outcomeClosed);
                Field field = DssClientWebSocketService.class.getDeclaredField("activeSession");
                field.setAccessible(true);
                Object session = field.get(context.service);
                java.lang.reflect.Method unknown = DssClientWebSocketService.class.getDeclaredMethod("resultUnknown", session.getClass());
                unknown.setAccessible(true);
                unknown.invoke(context.service, session);
                awaitSigning(context.service);
                assertFalse(coordinator.acquire(other.service));
                outcomeClosed.complete(null);
                assertTrue(coordinator.acquire(other.service));
                coordinator.release(other.service);
                pending.complete(context.webSocket);
                verify(context.uiDisplay, never()).finishDssClientSigningSession();
                verify(context.uiDisplay).finishLocalSigningWithOutcome("signing.local.unknown");
            } else {
                receive(context, "{\"type\":\"session_result\",\"sessionId\":\"session-1\",\"correlationId\":\"early-result\",\"status\":\"SUCCEEDED\",\"finalizedIndexes\":[0]}", true);
                awaitSigning(context.service);
                assertFalse(coordinator.acquire(other.service));
                pending.complete(context.webSocket);
                verify(context.uiDisplay, times(1)).finishDssClientSigningSession();
                assertTrue(coordinator.acquire(other.service));
                coordinator.release(other.service);
                assertEquals("session_result_ack", lastSentMessage(context.webSocket).get("type").getAsString());
            }
            verify(context.api, times(1)).sign(any());
        } finally {
            pending.complete(context.webSocket);
            context.service.stop();
            other.service.stop();
        }
    }

	private WebSocketContext context() throws Exception {
		return context(new DssClientSigningCoordinator(), "device-id");
	}

	private WebSocketContext context(DssClientSigningCoordinator coordinator, String deviceId) throws Exception {
		return context(coordinator, deviceId, "[[{\"name\":\"document.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"}]]");
	}

	private WebSocketContext context(DssClientSigningCoordinator coordinator, String deviceId, String documents) throws Exception {
		WebSocketContext context = contextWithoutSession(coordinator, deviceId);
		GetCertificateResponse certificate = new GetCertificateResponse();
		certificate.setTokenId(new TokenId("token"));
		certificate.setKeyId("key");
		CertificateToken certificateToken = mock(CertificateToken.class);
		when(certificateToken.getEncoded()).thenReturn("certificate".getBytes(StandardCharsets.UTF_8));
		certificate.setCertificate(certificateToken);
		certificate.setCertificateChain(new CertificateToken[0]);
		certificate.setEncryptionAlgorithm(EncryptionAlgorithm.RSA);
		when(context.api.getCertificate(any(GetCertificateRequest.class))).thenReturn(new Execution<>(certificate));
		receive(context,
				"{\"type\":\"certificate_request\",\"sessionId\":\"session-1\",\"correlationId\":\"certificate-1\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"documents\":" + documents + "}", true);
		awaitSigning(context.service);
		org.mockito.ArgumentCaptor<GetCertificateRequest> request =
				org.mockito.ArgumentCaptor.forClass(GetCertificateRequest.class);
		verify(context.api).getCertificate(request.capture());
		assertFalse(request.getValue().isCloseToken());
		clearInvocations(context.webSocket, context.api);
		return context;
	}

	private WebSocketContext contextWithoutSession(DssClientSigningCoordinator coordinator, String deviceId) throws Exception {
		EsupDSSClientAPI api = mock(EsupDSSClientAPI.class);
		StandaloneUIDisplay uiDisplay = mock(StandaloneUIDisplay.class);
		when(uiDisplay.confirmLocalSigning()).thenReturn(true);
		DssClientAssociation association = new DssClientAssociation("https://signature.example.org", deviceId,
				"secret", "wss://signature.example.org/ws");
		List<DssClientConnectionManager.ConnectionStatus> statuses = new ArrayList<>();
		DssClientWebSocketService service = new DssClientWebSocketService(api, association, uiDisplay,
				coordinator, statuses::add, () -> {});
		WebSocket webSocket = mock(WebSocket.class);
		when(webSocket.isOutputClosed()).thenReturn(false);
        when(webSocket.sendPing(any())).thenReturn(CompletableFuture.completedFuture(webSocket));
		when(webSocket.sendText(any(CharSequence.class), anyBoolean()))
				.thenReturn(CompletableFuture.completedFuture(webSocket));
		setField(service, "webSocket", webSocket);
		setField(service, "authenticated", true);
        setField(service, "localSigningNegotiated", true);
        OpenSC product = new OpenSC("test", true);
        when(api.detectProducts()).thenReturn(List.of(product));
        String modeId = new LocalSigningModes(api, association).id(product);
		return new WebSocketContext(service, api, uiDisplay, webSocket, statuses, modeId,
                new java.util.concurrent.atomic.AtomicInteger(1));
	}

    /** Supplies the mode selection used by the default signing fixture. */
    private void receive(WebSocketContext context, CharSequence payload, boolean last) {
        String text = payload.toString();
        if (last && text.contains("\"type\":\"certificate_request\"") && !text.contains("\"selectedMode\"")) {
            JsonObject message = JsonParser.parseString(text).getAsJsonObject();
            JsonObject mode = new JsonObject();
            mode.addProperty("inventoryId", "fixture-inventory");
            mode.addProperty("modeId", context.modeId);
            message.add("selectedMode", mode);
            context.service.onText(context.webSocket, message.toString(), true);
        } else { context.service.onText(context.webSocket, payload, last); }
    }

	private JsonObject lastSentMessage(WebSocket webSocket) {
		org.mockito.ArgumentCaptor<CharSequence> payload = org.mockito.ArgumentCaptor.forClass(CharSequence.class);
		verify(webSocket, atLeastOnce()).sendText(payload.capture(), anyBoolean());
		return JsonParser.parseString(payload.getValue().toString()).getAsJsonObject();
	}

	private void setField(Object target, String name, Object value) throws Exception {
		Field field = target.getClass().getDeclaredField(name);
		field.setAccessible(true);
		field.set(target, value);
	}

	private record WebSocketContext(DssClientWebSocketService service, EsupDSSClientAPI api,
			StandaloneUIDisplay uiDisplay,
			WebSocket webSocket, List<DssClientConnectionManager.ConnectionStatus> statuses, String modeId,
            java.util.concurrent.atomic.AtomicInteger certificateRequests) {}
}
