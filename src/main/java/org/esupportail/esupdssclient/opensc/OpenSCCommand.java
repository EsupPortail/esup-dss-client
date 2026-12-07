package org.esupportail.esupdssclient.opensc;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** Command templates use quotes for grouping, but are never executed by a shell. */
final class OpenSCCommand {
    private OpenSCCommand() {
    }

    static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    static String format(String template, Object... values) {
        // Split before substitution so spaces and quotes in a PIN or path stay literal.
        // MessageFormat's doubled apostrophes in legacy templates also remain supported.
        return split(MessageFormat.format(template, placeholders(values.length))).stream()
                .map(argument -> {
                    for (int i = 0; i < values.length; i++) {
                        argument = argument.replace(marker(i), String.valueOf(values[i]));
                    }
                    return quote(argument);
                }).collect(Collectors.joining(" "));
    }

    private static String marker(int index) {
        return "__OPENSC_ARGUMENT_" + index + "__";
    }

    private static Object[] placeholders(int count) {
        Object[] result = new Object[count];
        for (int i = 0; i < count; i++) {
            result[i] = marker(i);
        }
        return result;
    }

    static List<String> arguments(String command, String directory, boolean windows) {
        List<String> arguments = split(command);
        if (arguments.isEmpty()) {
            throw new IllegalArgumentException("Empty OpenSC command");
        }
        String executable = arguments.get(0);
        if (directory != null && !directory.isBlank()
                && !executable.contains("/") && !executable.contains("\\")) {
            arguments.set(0, directory + (windows ? "\\" : "/") + executable);
        }
        return arguments;
    }

    static List<String> split(String command) {
        List<String> arguments = new ArrayList<>();
        StringBuilder argument = new StringBuilder();
        char quote = 0;
        boolean started = false;
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (quote == '"' && c == '\\' && i + 1 < command.length()
                    && (command.charAt(i + 1) == '"' || command.charAt(i + 1) == '\\')) {
                argument.append(command.charAt(++i));
            } else if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    argument.append(c);
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
                started = true;
            } else if (Character.isWhitespace(c)) {
                if (started) {
                    arguments.add(argument.toString());
                    argument.setLength(0);
                    started = false;
                }
            } else {
                argument.append(c);
                started = true;
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("Unclosed quote in OpenSC command template");
        }
        if (started) {
            arguments.add(argument.toString());
        }
        return arguments;
    }
}
