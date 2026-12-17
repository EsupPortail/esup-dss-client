package org.esupportail.esupdssclient.dssclient;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.StringReader;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.ByteBuffer;

/** Per-association command journal. Never stores secrets or token connections. */
final class LocalSigningProtocol {
    static final String EXTENSION = "local-signing-v1";
    static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final long RETENTION = TimeUnit.MINUTES.toNanos(15);
    static final long MAX_JOURNAL_BYTES = 32L * 1024 * 1024;
    private final long maximumBytes;
    private long retainedBytes;
    private final Map<String, Command> commands = new LinkedHashMap<>();
    private final Map<String, Long> terminatedSessions = new HashMap<>();

    LocalSigningProtocol() { this(MAX_JOURNAL_BYTES); }
    LocalSigningProtocol(long maximumBytes) { this.maximumBytes = maximumBytes; }

    synchronized Command find(String id) { prune(); return commands.get(id); }
    synchronized boolean begin(String id, JsonObject request) {
        prune();
        if (commands.containsKey(id)) { return false; }
        String sessionId = optionalSessionId(request);
        long metadataBytes = 32 + 2L * id.length();
        if (sessionId != null) { metadataBytes += 4L * sessionId.length(); }
        // Reserve a maximum-size response before allowing any operation to start.
        long reservedBytes = metadataBytes + MAX_BYTES;
        if (commands.size() >= 1024 || reservedBytes > maximumBytes - retainedBytes) { return false; }
        commands.put(id, new Command(request, sessionId, metadataBytes));
        retainedBytes += reservedBytes;
        return true;
    }
    synchronized void complete(String id, JsonObject response) {
        Command command = commands.get(id);
        if (command != null && command.response == null) {
            byte[] encoded = response.toString().getBytes(StandardCharsets.UTF_8);
            if (encoded.length > MAX_BYTES) { throw new IllegalArgumentException("Response exceeds protocol limit"); }
            retainedBytes -= MAX_BYTES - encoded.length;
            command.response = encoded;
            if (command.sessionId == null || terminatedSessions.containsKey(command.sessionId)) {
                command.finished = System.nanoTime();
            }
        }
    }
    synchronized void terminate(String sessionId) { terminate(sessionId, true); }
    synchronized void terminate(String sessionId, boolean abandoned) {
        boolean known = false;
        for (Command command : commands.values()) {
            if (sessionId.equals(command.sessionId)) {
                known = true;
                command.abandoned = command.abandoned || abandoned;
                command.finished = System.nanoTime();
            }
        }
        // Unadmitted requests must not grow the terminated-session journal.
        if (known) { terminatedSessions.putIfAbsent(sessionId, System.nanoTime()); }
    }
    private static String optionalSessionId(JsonObject request) {
        JsonElement value = request.get("sessionId");
        if (value == null || value.isJsonNull()) { return null; }
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) { return null; }
        return value.getAsString();
    }

    synchronized boolean terminated(String sessionId) { prune(); return terminatedSessions.containsKey(sessionId); }
    private void prune() {
        long now = System.nanoTime();
        commands.values().removeIf(command -> {
            if (command.finished == 0 || now - command.finished < RETENTION) { return false; }
            retainedBytes -= command.metadataBytes;
            if (command.response == null) { retainedBytes -= MAX_BYTES; }
            else { retainedBytes -= command.response.length; }
            return true;
        });
        terminatedSessions.values().removeIf(finished -> now - finished >= RETENTION);
    }
    static final class Command {
        private final byte[] fingerprint;
        private final String sessionId;
        private final long metadataBytes;
        private byte[] response;
        long finished;
        boolean abandoned;
        Command(JsonObject request, String sessionId, long metadataBytes) {
            this.fingerprint = fingerprint(request);
            this.sessionId = sessionId;
            this.metadataBytes = metadataBytes;
        }
        boolean matches(JsonObject request) { return MessageDigest.isEqual(fingerprint, fingerprint(request)); }
        JsonObject response() {
            if (response == null) { return null; }
            return JsonParser.parseString(new String(response, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    // Object property order is irrelevant; array order and JSON types remain significant.
    private static byte[] fingerprint(JsonObject request) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            fingerprint(digest, request);
            return digest.digest();
        } catch (NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
    private static void fingerprint(MessageDigest digest, JsonElement value) {
        if (value.isJsonNull()) { digest.update((byte) 0); }
        else if (value.isJsonObject()) {
            digest.update((byte) 1);
            List<String> names = new ArrayList<>(value.getAsJsonObject().keySet());
            Collections.sort(names);
            for (String name : names) {
                fingerprintString(digest, name);
                fingerprint(digest, value.getAsJsonObject().get(name));
            }
            digest.update((byte) 2);
        } else if (value.isJsonArray()) {
            digest.update((byte) 3);
            for (JsonElement element : value.getAsJsonArray()) { fingerprint(digest, element); }
            digest.update((byte) 4);
        } else {
            JsonPrimitive primitive = value.getAsJsonPrimitive();
            if (primitive.isNumber()) {
                digest.update((byte) 5);
                fingerprintString(digest, primitive.getAsBigDecimal().stripTrailingZeros().toString());
            } else if (primitive.isBoolean()) {
                digest.update((byte) 6);
                fingerprintString(digest, primitive.getAsString());
            } else {
                digest.update((byte) 7);
                fingerprintString(digest, primitive.getAsString());
            }
        }
    }
    private static void fingerprintString(MessageDigest digest, String value) {
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(value.length()).array());
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            digest.update((byte) (character >>> 8));
            digest.update((byte) character);
        }
    }

    /** Strict parsing also rejects duplicate properties before Gson can discard them. */
    static JsonObject parse(String payload) throws IOException {
        try (JsonReader jsonReader = new JsonReader(new StringReader(payload))) {
            jsonReader.setLenient(false);
            JsonElement value = read(jsonReader, 0);
            if (!value.isJsonObject() || jsonReader.peek() != JsonToken.END_DOCUMENT) {
                throw new IOException("Expected one JSON object");
            }
            return value.getAsJsonObject();
        }
    }
    private static JsonElement read(JsonReader reader, int depth) throws IOException {
        if (depth > 64) { throw new IOException("JSON nesting limit exceeded"); }
        switch (reader.peek()) {
        case BEGIN_OBJECT:
            JsonObject object = new JsonObject();
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                if (object.has(name)) { throw new IOException("Duplicate JSON property"); }
                object.add(name, read(reader, depth + 1));
            }
            reader.endObject();
            return object;
        case BEGIN_ARRAY:
            JsonArray array = new JsonArray();
            reader.beginArray();
            while (reader.hasNext()) { array.add(read(reader, depth + 1)); }
            reader.endArray();
            return array;
        case STRING: return new JsonPrimitive(reader.nextString());
        case NUMBER: return new JsonPrimitive(new java.math.BigDecimal(reader.nextString()));
        case BOOLEAN: return new JsonPrimitive(reader.nextBoolean());
        case NULL: reader.nextNull(); return JsonNull.INSTANCE;
        default: throw new IOException("Invalid JSON value");
        }
    }
    static String requiredString(JsonObject message, String name) {
        JsonElement value = message.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().isBlank()) { throw new IllegalArgumentException("Invalid " + name); }
        return value.getAsString();
    }
}
