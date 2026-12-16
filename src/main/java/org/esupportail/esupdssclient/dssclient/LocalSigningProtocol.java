package org.esupportail.esupdssclient.dssclient;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.StringReader;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Per-association command journal. Never stores secrets or token connections. */
final class LocalSigningProtocol {
    static final String EXTENSION = "local-signing-v1";
    static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final long RETENTION = TimeUnit.MINUTES.toNanos(15);
    private final Map<String, Command> commands = new LinkedHashMap<>();
    private final Map<String, Long> terminatedSessions = new HashMap<>();

    synchronized Command find(String id) { prune(); return commands.get(id); }
    synchronized boolean begin(String id, JsonObject request) {
        prune();
        if (commands.size() >= 1024) { return false; }
        commands.put(id, new Command(request.deepCopy()));
        return true;
    }
    synchronized void complete(String id, JsonObject response) {
        Command command = commands.get(id);
        if (command != null && command.response == null) {
            command.response = response.deepCopy();
            String sessionId = optionalSessionId(command.request);
            if (sessionId == null || terminatedSessions.containsKey(sessionId)) {
                command.finished = System.nanoTime();
            }
        }
    }
    synchronized void terminate(String sessionId) { terminate(sessionId, true); }
    synchronized void terminate(String sessionId, boolean abandoned) {
        terminatedSessions.put(sessionId, System.nanoTime());
        for (Command command : commands.values()) {
            if (sessionId.equals(optionalSessionId(command.request))) {
                command.abandoned = command.abandoned || abandoned;
                command.finished = System.nanoTime();
            }
        }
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
        commands.values().removeIf(command -> command.finished != 0 && now - command.finished >= RETENTION);
        terminatedSessions.values().removeIf(finished -> now - finished >= RETENTION);
    }
    static final class Command {
        final JsonObject request;
        JsonObject response;
        long finished;
        boolean abandoned;
        Command(JsonObject request) { this.request = request; }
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
