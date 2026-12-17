package org.esupportail.esupdssclient.dssclient;

import com.google.gson.*;
import org.junit.Test;
import org.esupportail.esupdssclient.api.*;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class LocalSigningProtocolTest {
    @Test(expected = IOException.class)
    public void rejectsDuplicateNestedProperties() throws Exception {
        LocalSigningProtocol.parse("{\"a\":{\"b\":1,\"b\":2}}");
    }
    @Test(expected = IOException.class)
    public void rejectsTrailingObject() throws Exception {
        LocalSigningProtocol.parse("{} {}");
    }
    @Test(expected = IllegalArgumentException.class)
    public void rejectsNumericIdentifiers() {
        LocalSigningProtocol.requiredString(JsonParser.parseString("{\"id\":1}").getAsJsonObject(), "id");
    }
    @Test
    public void journalRecognizesReorderedObjectsAndPreservesAbandonment() throws Exception {
        LocalSigningProtocol protocol = new LocalSigningProtocol();
        JsonObject request = LocalSigningProtocol.parse("{\"sessionId\":\"s\",\"type\":\"sign_request\"}");
        protocol.begin("c", request);
        assertTrue(protocol.find("c").matches(LocalSigningProtocol.parse("{\"type\":\"sign_request\",\"sessionId\":\"s\"}")));
        assertNull(protocol.find("c").response());
        protocol.complete("c", LocalSigningProtocol.parse("{\"type\":\"sign_response\"}"));
        protocol.terminate("s");
        assertTrue(protocol.terminated("s"));
        assertTrue(protocol.find("c").abandoned);
        protocol.terminate("s", false);
        assertTrue(protocol.find("c").abandoned);
        assertNotNull(protocol.find("c").response());
    }
    @Test
    public void commandsWithoutSessionMayContainExplicitJsonNull() throws Exception {
        LocalSigningProtocol protocol = new LocalSigningProtocol();
        protocol.begin("discovery", LocalSigningProtocol.parse("{\"type\":\"local_modes_request\",\"sessionId\":null}"));
        protocol.complete("discovery", LocalSigningProtocol.parse("{\"type\":\"local_modes_response\"}"));
        assertNotNull(protocol.find("discovery").response());
        assertTrue(protocol.find("discovery").finished != 0);
        protocol.begin("result", LocalSigningProtocol.parse("{\"type\":\"session_result\",\"sessionId\":\"s\"}"));
        protocol.terminate("s", false);
        assertTrue(protocol.terminated("s"));
        assertTrue(protocol.find("result").finished != 0);
    }

    @Test
    public void validatesFinalizedIndexesAndStatusTogether() throws Exception {
        assertTrue(result("SUCCEEDED", "[0,1]", 2));
        assertTrue(result("PARTIALLY_SUCCEEDED", "[1]", 2));
        assertTrue(result("FAILED", "[]", 2));
        assertTrue(result("CANCELLED", "[]", 2));
        assertFalse(result("SUCCEEDED", "[1]", 2));
        assertFalse(result("SUCCEEDED", "[0,0]", 2));
        assertFalse(result("PARTIALLY_SUCCEEDED", "[1,0]", 3));
        assertFalse(result("FAILED", "[0]", 2));
        assertFalse(result("PARTIALLY_SUCCEEDED", "[2]", 2));
        assertFalse(result("PARTIALLY_SUCCEEDED", "[0.5]", 2));
        assertFalse(result("SUCCEEDED", "[\"0\"]", 1));
    }
    @Test
    public void fingerprintsPreserveJsonTypesArrayOrderAndUnicode() throws Exception {
        LocalSigningProtocol protocol = new LocalSigningProtocol();
        JsonObject request = LocalSigningProtocol.parse("{\"a\":[1,2],\"b\":{\"n\":1.0,\"s\":\"é😀\"}}");
        assertTrue(protocol.begin("c", request));
        assertTrue(protocol.find("c").matches(LocalSigningProtocol.parse("{\"b\":{\"s\":\"é😀\",\"n\":1e0},\"a\":[1,2]}")));
        assertFalse(protocol.find("c").matches(LocalSigningProtocol.parse("{\"a\":[2,1],\"b\":{\"n\":1,\"s\":\"é😀\"}}")));
        assertFalse(protocol.find("c").matches(LocalSigningProtocol.parse("{\"a\":[1,2],\"b\":{\"n\":\"1\",\"s\":\"é😀\"}}")));
        JsonObject surrogate = new JsonObject();
        surrogate.addProperty("text", "\ud800");
        assertTrue(protocol.begin("unicode", surrogate));
        JsonObject different = new JsonObject();
        different.addProperty("text", "\ud801");
        assertFalse(protocol.find("unicode").matches(different));
        request.addProperty("changed", true);
        assertFalse(protocol.find("c").matches(request));
    }

    @Test
    public void reservesResponseBeforeAdmissionAndReclaimsUnusedReservation() throws Exception {
        LocalSigningProtocol protocol = new LocalSigningProtocol(LocalSigningProtocol.MAX_BYTES + 256);
        JsonObject request = LocalSigningProtocol.parse("{\"type\":\"local_modes_request\"}");
        assertTrue(protocol.begin("first", request));
        assertFalse(protocol.begin("second", request));
        assertNull(protocol.find("second"));
        JsonObject response = LocalSigningProtocol.parse("{\"type\":\"local_modes_response\"}");
        protocol.complete("first", response);
        assertTrue(protocol.begin("second", request));
        assertEquals(response, protocol.find("first").response());
        assertFalse(protocol.begin("first", new JsonObject()));
        assertTrue(protocol.find("first").matches(request));
    }

    @Test
    public void saturatedJournalPreservesResponsesUntilRetentionExpires() throws Exception {
        LocalSigningProtocol protocol = new LocalSigningProtocol(LocalSigningProtocol.MAX_BYTES + 128);
        JsonObject request = LocalSigningProtocol.parse("{\"type\":\"local_modes_request\"}");
        assertTrue(protocol.begin("first", request));
        JsonObject response = new JsonObject();
        response.addProperty("data", "x".repeat(LocalSigningProtocol.MAX_BYTES - 32));
        protocol.complete("first", response);
        assertFalse(protocol.begin("second", request));
        assertEquals(response, protocol.find("first").response());
        protocol.find("first").finished = System.nanoTime() - java.util.concurrent.TimeUnit.MINUTES.toNanos(16);
        assertTrue(protocol.begin("second", request));
        assertNull(protocol.find("first"));
    }

    @Test
    public void deadlineValidationPreservesZeroPolicyAndRejectsInvalidNumbers() throws Exception {
        JsonObject message = LocalSigningProtocol.parse("{\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000}");
        assertEquals(300000, DssClientWebSocketService.requestDurationMillis(message, false));
        message.addProperty("deadlineEpochMs", 1000);
        assertEquals(0, DssClientWebSocketService.requestDurationMillis(message, true));
        assertThrows(IllegalArgumentException.class, () -> DssClientWebSocketService.requestDurationMillis(message, false));
        for (String invalid : List.of("999", "301001", "1000.5", "\"2000\"", "null", "9223372036854775808")) {
            JsonObject malformed = LocalSigningProtocol.parse("{\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":" + invalid + "}");
            assertThrows(RuntimeException.class, () -> DssClientWebSocketService.requestDurationMillis(malformed, true));
        }
        JsonObject overflow = LocalSigningProtocol.parse("{\"serverTimeEpochMs\":-9223372036854775808,\"deadlineEpochMs\":9223372036854775807}");
        assertThrows(ArithmeticException.class, () -> DssClientWebSocketService.requestDurationMillis(overflow, true));
    }

    private boolean result(String status, String indexes, int count) throws Exception {
        return DssClientWebSocketService.validResult(LocalSigningProtocol.parse(
                "{\"status\":\"" + status + "\",\"finalizedIndexes\":" + indexes + "}"), count);
    }
    @Test
    public void inventoryDoesNotDiscloseKeystorePathAndIdentifiersAreAssociationScoped() {
        EsupDSSClientAPI api = mock(EsupDSSClientAPI.class);
        ConfiguredKeystore configuredKeystore = new ConfiguredKeystore();
        configuredKeystore.setUrl("file:/private/user/certificate.p12");
        configuredKeystore.setType(KeystoreType.PKCS12);
        when(api.detectProducts()).thenReturn(List.of(configuredKeystore, new NewKeystore(), new OpenSC("1.0", true)));
        LocalSigningModes modes = new LocalSigningModes(api, new DssClientAssociation("https://a", "a", "secret-a", "wss://a"));
        String id = modes.id(configuredKeystore);
        Map<String, Object> inventory = modes.inventory("c");
        String json = new Gson().toJson(inventory);
        assertFalse(json.contains("private"));
        assertFalse(json.contains("certificate.p12"));
        assertTrue(json.contains("PKCS12"));
        assertTrue(json.contains("OPENSC"));
        assertSame(configuredKeystore, modes.resolve(id));
        LocalSigningModes other = new LocalSigningModes(api, new DssClientAssociation("https://b", "b", "secret-b", "wss://b"));
        assertNotEquals(id, other.id(configuredKeystore));
        assertEquals(modes.id(new OpenSC("1.0", true)), modes.id(new OpenSC("2.0", false)));
        configuredKeystore.setUrl("file:/other.p12");
        assertNotEquals(id, modes.id(configuredKeystore));
        verify(api, never()).getCertificate(any());
    }
}
