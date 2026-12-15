package org.esupportail.esupdssclient.opensc;

import org.esupportail.esupdssclient.api.PinStatus;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Parses only unambiguous key -> authentication ID -> PIN associations. */
final class OpenSCPinStatus {
    private OpenSCPinStatus() { }

    static Integer remaining(String keys, String pins, String keyId) {
        String authId = null;
        int matches = 0;
        for (Map<String, String> key : objects(keys, "Private ")) {
            if (normalize(keyId).equals(normalize(key.get("ID")))) {
                authId = key.get("Auth ID");
                matches++;
            }
        }
        if (matches != 1 || authId == null) {
            return null;
        }
        Integer remaining = null;
        matches = 0;
        for (Map<String, String> pin : objects(pins, "PIN [")) {
            if (normalize(authId).equals(normalize(pin.get("ID")))) {
                matches++;
                try {
                    int count = Integer.parseInt(pin.getOrDefault("Tries left", "-1"));
                    if (count >= 0) {
                        remaining = count;
                    }
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
        }
        if (matches == 1) {
            return remaining;
        }
        return null;
    }

    static List<String> keyIds(String output) {
        List<String> ids = new ArrayList<>();
        for (Map<String, String> key : objects(output, "Private ")) {
            String id = key.get("ID");
            if (id != null && id.matches("[0-9a-fA-F]+") && !ids.contains(id)) {
                ids.add(id);
            }
        }
        return ids;
    }

    static PinStatus flags(String flags) {
        if (flags.contains("user PIN locked")) {
            return new PinStatus(null, PinStatus.State.LOCKED);
        }
        if (flags.contains("final user PIN try")) {
            return new PinStatus(null, PinStatus.State.FINAL_TRY);
        }
        if (flags.contains("user PIN count low")) {
            return new PinStatus(null, PinStatus.State.COUNT_LOW);
        }
        return new PinStatus(null, PinStatus.State.UNKNOWN);
    }

    static String slotBlock(String output, String slotId) {
        StringBuilder block = new StringBuilder();
        boolean selected = false;
        for (String line : output.split("\\R")) {
            if (line.startsWith("Slot ")) {
                selected = line.contains("(" + slotId + ")");
            }
            if (selected) {
                block.append(line).append('\n');
            }
        }
        return block.toString();
    }

    static String readerName(String output, String slotId) {
        String block = slotBlock(output, slotId);
        if (block.isBlank()) {
            return "";
        }
        String heading = block.split("\\R", 2)[0];
        String reader = heading.substring(heading.indexOf(')') + 1).replaceFirst("^:\\s*", "").trim();
        String physical = "";
        for (String line : output.split("\\R")) {
            if (line.startsWith("Slot ") && line.contains("):")) {
                String candidate = line.substring(line.indexOf("):") + 2).trim();
                if (!candidate.isBlank() && reader.startsWith(candidate + " (") && candidate.length() > physical.length()) {
                    physical = candidate;
                }
            }
        }
        if (!physical.isBlank()) {
            return physical;
        }
        return reader;
    }

    private static String normalize(String id) {
        if (id == null) {
            return "";
        }
        return id.replace(":", "").replace(" ", "").toLowerCase(java.util.Locale.ROOT);
    }

    private static List<Map<String, String>> objects(String output, String prefix) {
        List<Map<String, String>> result = new ArrayList<>();
        Map<String, String> current = null;
        for (String line : output.split("\\R")) {
            if (!line.isBlank() && !Character.isWhitespace(line.charAt(0))) {
                current = null;
                if (line.startsWith(prefix)) {
                    current = new HashMap<>();
                    result.add(current);
                }
            } else if (current != null && line.contains(":")) {
                int colon = line.indexOf(':');
                current.put(line.substring(0, colon).trim(), line.substring(colon + 1).trim());
            }
        }
        return result;
    }
}
