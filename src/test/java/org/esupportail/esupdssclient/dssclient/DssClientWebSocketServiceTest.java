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
		JsonObject message = JsonParser.parseString("{\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"dataToSign\":\"cHJlbWllcg==\"}").getAsJsonObject();

		List<ToBeSigned> values = DssClientWebSocketService.parseDataToSign(message);

		assertEquals(1, values.size());
		assertArrayEquals("premier".getBytes(StandardCharsets.UTF_8), values.get(0).getBytes());
	}

	@Test
	public void parsesDataToSignListInOrder() {
		JsonObject message = JsonParser.parseString(
				"{\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"dataToSign\":[\"cHJlbWllcg==\",\"ZGV1eGllbWU=\"]}").getAsJsonObject();

		List<ToBeSigned> values = DssClientWebSocketService.parseDataToSign(message);

		assertEquals(2, values.size());
		assertArrayEquals("premier".getBytes(StandardCharsets.UTF_8), values.get(0).getBytes());
		assertArrayEquals("deuxieme".getBytes(StandardCharsets.UTF_8), values.get(1).getBytes());
	}

	@Test(expected = IllegalArgumentException.class)
	public void rejectsEmptyDataToSignList() {
		JsonObject message = JsonParser.parseString("{\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"dataToSign\":[]}").getAsJsonObject();

		DssClientWebSocketService.parseDataToSign(message);
	}

	@Test(expected = IllegalArgumentException.class)
	public void rejectsNonStringDataToSignItem() {
		JsonObject message = JsonParser.parseString("{\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"dataToSign\":[123]}").getAsJsonObject();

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

		context.service.onText(context.webSocket, "{\"type\":\"auth", false);
		assertFalse(context.statuses.contains(DssClientConnectionManager.ConnectionStatus.CONNECTED));

		context.service.onText(context.webSocket, "enticated\"}", true);
		awaitSigning(context.service);
		assertTrue(context.statuses.contains(DssClientConnectionManager.ConnectionStatus.CONNECTED));
	}

	@Test
	public void staleSocketCannotCloseCurrentSocket() throws Exception {
		WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "current");
		WebSocket replacement = mock(WebSocket.class);
		setField(context.service, "webSocket", replacement);

		context.service.onClose(context.webSocket, 1000, "old socket");

		Field field = DssClientWebSocketService.class.getDeclaredField("webSocket");
		field.setAccessible(true);
		assertSame(replacement, field.get(context.service));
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
						"{\"sessionId\":\"session-1\",\"correlationId\":\"invalid-documents\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"dataToSign\":\"dW4=\""
								+ metadata + "}").getAsJsonObject());
				verify(context.uiDisplay, times(1)).confirmDssClientSignature(any(), any());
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

		assertEquals("client.invalid_session", lastSentMessage(context.webSocket).get("errorCode").getAsString());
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
		verify(context.uiDisplay).confirmDssClientSignature(documents.capture(), eq("https://signature.example.org"));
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
		verify(context.webSocket, times(3)).sendText(payload.capture(), anyBoolean());
		JsonObject firstProgress = JsonParser.parseString(payload.getAllValues().get(0).toString()).getAsJsonObject();
		JsonObject secondProgress = JsonParser.parseString(payload.getAllValues().get(1).toString()).getAsJsonObject();
		assertEquals("sign_progress", firstProgress.get("type").getAsString());
		assertEquals(1, firstProgress.get("completed").getAsInt());
		assertEquals(2, secondProgress.get("completed").getAsInt());
	}

	@Test
	public void scalarKeepsHistoricalApiAndResponseFormat() throws Exception {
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
		verify(context.uiDisplay).confirmDssClientSignature(documents.capture(), eq("https://signature.example.org"));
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
			verify(context.uiDisplay).confirmDssClientSignature(documents.capture(), eq("https://signature.example.org"));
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
		verify(context.uiDisplay).confirmDssClientSignature(documents.capture(), eq("https://signature.example.org"));
		assertEquals(1, documents.getValue().size());
		assertEquals("document.pdf", documents.getValue().get(0).get(0).getName());
		assertEquals("a".repeat(64), documents.getValue().get(0).get(0).getSha256());
	}

	@Test
	public void connectionStatusRequiresServerAuthenticationAcknowledgement() throws Exception {
		WebSocketContext context = context();

		context.service.onText(context.webSocket, "{\"type\":\"association_pending\"}", true);
		awaitSigning(context.service);
		assertEquals(DssClientConnectionManager.ConnectionStatus.WAITING_APPROVAL,
				context.statuses.get(context.statuses.size() - 1));

		context.service.onText(context.webSocket, "{\"type\":\"authenticated\"}", true);
		awaitSigning(context.service);
		assertEquals(DssClientConnectionManager.ConnectionStatus.CONNECTED,
				context.statuses.get(context.statuses.size() - 1));
	}

	@Test
	public void rejectsSignRequestBeforeServerAuthentication() throws Exception {
		WebSocketContext context = context();
		setField(context.service, "authenticated", false);

		context.service.onText(context.webSocket,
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

		second.service.onText(second.webSocket,
				"{\"type\":\"certificate_request\",\"sessionId\":\"session-2\",\"correlationId\":\"busy\"}", true);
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
		Execution<SignatureBatchResponse> failure = new Execution<>(BasicOperationStatus.USER_CANCEL);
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
			context.service.handleSignRequest(JsonParser.parseString("{\"sessionId\":\"session-1\",\"correlationId\":\"changed\",\"dataToSign\":\"dW4=\",\"documents\":[[{\"name\":\"changed.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"}]]}").getAsJsonObject());
			assertEquals("error", lastSentMessage(context.webSocket).get("type").getAsString());
			verify(context.api, never()).sign(any(SignatureRequest.class));
		} finally {
			context.service.stop();
		}
	}

	@Test
	public void reviewPrecedesCertificateAndDoesNotResetDeadline() throws Exception {
		WebSocketContext context = context();
		try {
			org.mockito.InOrder order = inOrder(context.uiDisplay);
			order.verify(context.uiDisplay).startDssClientSigningSession();
			order.verify(context.uiDisplay).setDssClientDeadline(anyLong());
			order.verify(context.uiDisplay).confirmDssClientSignature(any(), any());
			order.verify(context.uiDisplay).setDssClientSigningStep(StandaloneUIDisplay.DssClientSigningStep.CERTIFICATE);
			verify(context.uiDisplay, times(1)).setDssClientDeadline(anyLong());
		} finally {
			context.service.stop();
		}
	}

	@Test
	public void cancelledReviewNeverOpensCertificateSelection() throws Exception {
		WebSocketContext context = contextWithoutSession(new DssClientSigningCoordinator(), "device-id");
		try {
			when(context.uiDisplay.confirmDssClientSignature(any(), any())).thenReturn(false);
			sendCertificateRequest(context);
			verify(context.api, never()).getCertificate(any());
			assertEquals("user_cancel", lastSentMessage(context.webSocket).get("type").getAsString());
		} finally {
			context.service.stop();
		}
	}

	@Test
	public void cancellationReleasesSessionAndAllowsRetry() throws Exception {
		WebSocketContext context = context();
		try {
			context.service.onText(context.webSocket, "{\"type\":\"cancel_session\",\"sessionId\":\"other\"}", true);
		awaitSigning(context.service);
			verify(context.uiDisplay, never()).finishDssClientSigningSession();
			context.service.onText(context.webSocket, "{\"type\":\"cancel_session\",\"sessionId\":\"session-1\"}", true);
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
			sendCertificateRequest(context);
			assertEquals("certificate_response", lastSentMessage(context.webSocket).get("type").getAsString());
		} finally {
			context.service.stop();
		}
	}

	private void sendCertificateRequest(WebSocketContext context) throws Exception {
		context.service.onText(context.webSocket, "{\"type\":\"certificate_request\",\"sessionId\":\"session-1\",\"correlationId\":\"certificate-1\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"documents\":[[{\"name\":\"document.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"}]]}", true);
		awaitSigning(context.service);
	}

	@Test
	public void serverCancellationIsReceivedWhileReviewIsBlockedAndLateResponseIsDiscarded() throws Exception {
		WebSocketContext context = context();
		java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
		java.util.concurrent.CountDownLatch released = new java.util.concurrent.CountDownLatch(1);
		try {
			context.service.onText(context.webSocket, "{\"type\":\"cancel_session\",\"sessionId\":\"session-1\"}", true);
			clearInvocations(context.webSocket, context.api, context.uiDisplay);
			when(context.uiDisplay.confirmDssClientSignature(any(), any())).thenAnswer(invocation -> {
				entered.countDown();
				released.await(5, java.util.concurrent.TimeUnit.SECONDS);
				return true;
			});
			CompletableFuture<Void> request = CompletableFuture.runAsync(() -> {
				try { sendCertificateRequest(context); } catch (Exception error) { throw new RuntimeException(error); }
			});
			assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
			context.service.onText(context.webSocket, "{\"type\":\"cancel_session\",\"sessionId\":\"session-1\"}", true);
			context.service.onText(context.webSocket, "{\"type\":\"cancel_session\",\"sessionId\":\"session-1\"}", true);
			verify(context.uiDisplay, times(1)).finishDssClientSigningSession();
			released.countDown();
			request.get(5, java.util.concurrent.TimeUnit.SECONDS);
			verify(context.api, never()).getCertificate(any());
			when(context.uiDisplay.confirmDssClientSignature(any(), any())).thenReturn(true);
			sendCertificateRequest(context);
			clearInvocations(context.uiDisplay);
			context.service.onText(context.webSocket, "{\"type\":\"cancel_session\",\"sessionId\":\"old-session\"}", true);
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
			context.service.onText(context.webSocket, "{\"type\":\"sign_request\",\"sessionId\":\"session-1\",\"correlationId\":\"sign-1\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"dataToSign\":\"dW4=\",\"documents\":[[{\"name\":\"document.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"}]]}", true);
			assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
			context.service.onText(context.webSocket, "{\"type\":\"cancel_session\",\"sessionId\":\"session-1\"}", true);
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
		context.service.onText(context.webSocket, cancellation, true);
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
				context.service.onText(context.webSocket, cancellation, true);
			}
			passwordRequested.run();
			passwordRequested.run();
			if (!cancelDuringSelection) {
				JsonObject progress = lastSentMessage(context.webSocket);
				assertEquals("workflow_progress", progress.get("type").getAsString());
				assertEquals("secret_requested", progress.get("phase").getAsString());
				assertEquals("session-1", progress.get("sessionId").getAsString());
				assertEquals("certificate-1", progress.get("correlationId").getAsString());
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
					.filter(message -> message.has("phase") && "secret_requested".equals(message.get("phase").getAsString()))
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
			context.service.onText(context.webSocket,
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
		context.service.onText(context.webSocket, cancellation, true);
		awaitSigning(context.service);
		SignatureTokenConnection signatureTokenConnection =
				mock(SignatureTokenConnection.class);
		when(context.api.getTokenConnection(any(TokenId.class))).thenReturn(signatureTokenConnection);
		when(context.api.getCertificate(any(GetCertificateRequest.class))).thenAnswer(invocation -> {
			context.service.onText(context.webSocket, cancellation, true);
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
		context.service.onText(context.webSocket,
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
		when(uiDisplay.confirmDssClientSignature(any(), any())).thenReturn(true);
		DssClientAssociation association = new DssClientAssociation("https://signature.example.org", deviceId,
				"secret", "wss://signature.example.org/ws");
		List<DssClientConnectionManager.ConnectionStatus> statuses = new ArrayList<>();
		DssClientWebSocketService service = new DssClientWebSocketService(api, association, uiDisplay,
				coordinator, statuses::add, () -> {});
		WebSocket webSocket = mock(WebSocket.class);
		when(webSocket.isOutputClosed()).thenReturn(false);
		when(webSocket.sendText(any(CharSequence.class), anyBoolean()))
				.thenReturn(CompletableFuture.completedFuture(webSocket));
		setField(service, "webSocket", webSocket);
		setField(service, "authenticated", true);
		return new WebSocketContext(service, api, uiDisplay, webSocket, statuses);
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
			WebSocket webSocket, List<DssClientConnectionManager.ConnectionStatus> statuses) {}
}
