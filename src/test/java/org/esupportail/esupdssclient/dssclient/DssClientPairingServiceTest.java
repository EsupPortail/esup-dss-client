package org.esupportail.esupdssclient.dssclient;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class DssClientPairingServiceTest {
	private String previousAllowInsecureHttp;

	@Before
	public void disableInsecureHttpByDefault() {
		previousAllowInsecureHttp = System.getProperty(DssClientPairingService.ALLOW_INSECURE_HTTP_PROPERTY);
		System.clearProperty(DssClientPairingService.ALLOW_INSECURE_HTTP_PROPERTY);
	}

	@After
	public void restoreInsecureHttpProperty() {
		if (previousAllowInsecureHttp == null) {
			System.clearProperty(DssClientPairingService.ALLOW_INSECURE_HTTP_PROPERTY);
		} else {
			System.setProperty(DssClientPairingService.ALLOW_INSECURE_HTTP_PROPERTY, previousAllowInsecureHttp);
		}
	}

	@Test
	public void sendsRevocationWithV2Signature() throws Exception {
		org.esupportail.esupdssclient.UserPreferences preferences =
				org.mockito.Mockito.mock(org.esupportail.esupdssclient.UserPreferences.class);
		DssClientPairingService service = new DssClientPairingService(preferences, "test");
		java.net.http.HttpClient httpClient = org.mockito.Mockito.mock(java.net.http.HttpClient.class);
		java.net.http.HttpResponse<String> response = org.mockito.Mockito.mock(java.net.http.HttpResponse.class);
		org.mockito.Mockito.when(response.statusCode()).thenReturn(204);
		org.mockito.Mockito.when(response.headers()).thenReturn(
				java.net.http.HttpHeaders.of(java.util.Map.of(), (name, value) -> true));
		org.mockito.ArgumentCaptor<java.net.http.HttpRequest> requestCaptor =
				org.mockito.ArgumentCaptor.forClass(java.net.http.HttpRequest.class);
		org.mockito.Mockito.when(httpClient.send(requestCaptor.capture(),
				org.mockito.ArgumentMatchers.<java.net.http.HttpResponse.BodyHandler<String>>any())).thenReturn(response);
		java.lang.reflect.Field field = DssClientPairingService.class.getDeclaredField("httpClient");
		field.setAccessible(true);
		field.set(service, httpClient);
		service.revoke(new DssClientAssociation("https://signature.example.org", "device-123", "secret",
				"wss://signature.example.org/dss-client/ws"));
		java.net.http.HttpRequest request = requestCaptor.getValue();
		assertEquals("https://signature.example.org/dss-client/api/revoke", request.uri().toString());
		java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
		request.bodyPublisher().get().subscribe(new java.util.concurrent.Flow.Subscriber<java.nio.ByteBuffer>() {
			@Override
			public void onSubscribe(java.util.concurrent.Flow.Subscription subscription) {
				subscription.request(Long.MAX_VALUE);
			}
			@Override
			public void onNext(java.nio.ByteBuffer buffer) {
				byte[] bytes = new byte[buffer.remaining()];
				buffer.get(bytes);
				body.writeBytes(bytes);
			}
			@Override
			public void onError(Throwable error) {
				throw new AssertionError(error);
			}
			@Override
			public void onComplete() {
			}
		});
		com.google.gson.JsonObject payload = com.google.gson.JsonParser.parseString(
				body.toString(java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
		assertEquals("revoke", payload.get("type").getAsString());
		assertEquals(DssClientPairingService.revokeSignature("secret", "device-123",
				payload.get("timestamp").getAsString(), payload.get("nonce").getAsString()),
				payload.get("signature").getAsString());
	}

	@Test
	public void shouldExtractAssociatedUrlWithoutPairingToken() {
		String pairingUrl = "https://signature.example.org/esup-signature/dss-client/pair?token=secret";

		assertEquals("https://signature.example.org/esup-signature",
				DssClientPairingService.buildAssociatedUrl(pairingUrl));
	}

	@Test
	public void shouldExtractAssociatedUrlWithPortAndNoContextPathWhenExplicitlyEnabled() {
		System.setProperty(DssClientPairingService.ALLOW_INSECURE_HTTP_PROPERTY, "true");
		String pairingUrl = "http://localhost:8080/dss-client/pair?code=ABCDE-FGHIJ";

		assertEquals("http://localhost:8080", DssClientPairingService.buildAssociatedUrl(pairingUrl));
	}

	@Test(expected = IllegalArgumentException.class)
	public void rejectsHttpByDefaultIncludingLocalhost() {
		DssClientPairingService.buildAssociatedUrl(
				"http://localhost:8080/dss-client/pair?code=ABCDE-FGHIJ");
	}

	@Test
	public void acceptsWebsocketUrlFromAssociatedInstance() throws Exception {
		DssClientPairingService.validateWebsocketUrl("https://signature.example.org/esup-signature",
				"wss://signature.example.org/esup-signature/dss-client/ws");
	}

	@Test(expected = java.io.IOException.class)
	public void rejectsWebsocketUrlFromAnotherHost() throws Exception {
		DssClientPairingService.validateWebsocketUrl("https://signature.example.org/esup-signature",
				"wss://attacker.example/esup-signature/dss-client/ws");
	}

	@Test(expected = java.io.IOException.class)
	public void rejectsDowngradedWebsocketUrl() throws Exception {
		DssClientPairingService.validateWebsocketUrl("https://signature.example.org/esup-signature",
				"ws://signature.example.org/esup-signature/dss-client/ws");
	}

	@Test(expected = IllegalArgumentException.class)
	public void rejectsNonHttpPairingUrl() {
		DssClientPairingService.buildAssociatedUrl("file://signature.example.org/dss-client/pair");
	}

	@Test(expected = IllegalArgumentException.class)
	public void rejectsLookalikePairingPath() {
		DssClientPairingService.buildAssociatedUrl("https://signature.example.org/dss-client/pair-evil?code=abc");
	}
}
