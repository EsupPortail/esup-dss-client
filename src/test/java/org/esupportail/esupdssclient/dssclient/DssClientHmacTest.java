package org.esupportail.esupdssclient.dssclient;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class DssClientHmacTest {

	@Test
	public void helloMatchesServerV2Vector() {
		assertEquals("2e04d17ef9d9238f9f1cfd7a7dbf0fe9c5392d6421d6118c6ebd8ba6e4b16c4c",
				DssClientWebSocketService.helloSignature("0123456789abcdef", "device-123",
						"2026-12-11T12:34:56.789Z", "nonce-456"));
	}

	@Test
	public void revokeMatchesServerV2Vector() throws Exception {
		assertEquals("69ca9e8c9753a9d9c76eeb26b3d4370f3d3453f911c4dbf25a74d3605c566b55",
				DssClientPairingService.revokeSignature("0123456789abcdef", "device-123",
						"2026-12-11T12:34:56.789Z", "nonce-456"));
	}
}
