package org.esupportail.esupdssclient.accessibility;

import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.stage.WindowEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Linux accessibility adapter for application windows, using only public JavaFX APIs.
 * Snapshots are collected on the FX thread; native AccessKit threads never read JavaFX state.
 * Password values are masked before the native snapshot is constructed.
 */
public final class AccessKitWindow implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(AccessKitWindow.class);
    private static final Object WINDOW_KEY = new Object();
    private static boolean installed;
    private static final String ITEM_TEXT = "esupdssclient.accesskit.itemText";
    private static boolean attempted;
    private static boolean available;
    private final Window window;
    private static final String LIVE_STATUS = "esupdssclient.accesskit.liveStatus";
    private final Map<String, Long> namedIdentities = new HashMap<>();
    private final WeakHashMap<Node, Long> identities = new WeakHashMap<>();
    private final WeakHashMap<Node, Map<Integer, Long>> optionIds = new WeakHashMap<>();
    private Map<Long, Target> targets = Map.of();
    private long nextId = 2;
    private long handle;
    private State previous;
    private final javafx.event.EventHandler<WindowEvent> hiddenHandler = event -> close();
    private final AnimationTimer timer = new AnimationTimer() {
        private long last;
        @Override public void handle(long now) {
            if (now - last >= 50_000_000L) {
                last = now;
                snapshot();
            }
        }
    };

    /** Register once for the lifetime of the FX application, including subsequent dialogs. */
    public static void install() {
        if (!Platform.isFxApplicationThread()) throw new IllegalStateException("Expected FX application thread");
        if (installed || !load()) return;
        installed = true;
        Window.getWindows().addListener((javafx.collections.ListChangeListener<Window>) change -> {
            while (change.next()) if (change.wasAdded()) {
                for (Window window : change.getAddedSubList()) watch(window);
            }
        });
        for (Window window : List.copyOf(Window.getWindows())) watch(window);
    }

    private static void watch(Window window) {
        // ComboBox choices are exposed by their owning control. Do not duplicate its popup or tooltips.
        if (!(window instanceof javafx.stage.PopupWindow)) Platform.runLater(() -> {
            if (window.isShowing()) attach(window);
        });
    }

    public static <T> void itemText(ListView<T> list, java.util.function.Function<T, String> formatter) {
        list.getProperties().put(ITEM_TEXT, formatter);
    }

    /** Call on the FX thread once the window is shown. No-op on Windows/macOS or when disabled. */
    public static void attach(Window window) {
        if (!Platform.isFxApplicationThread()) throw new IllegalStateException("Expected FX application thread");
        if (window.getProperties().containsKey(WINDOW_KEY) || !load()) return;
        var bridge = new AccessKitWindow(window);
        window.getProperties().put(WINDOW_KEY, bridge);
        window.addEventHandler(WindowEvent.WINDOW_HIDDEN, bridge.hiddenHandler);
        bridge.snapshot();
        bridge.timer.start();
    }

    private static synchronized boolean load() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux")
                || !Boolean.parseBoolean(System.getProperty("esupdssclient.accesskit.enabled", "true"))) return false;
        if (attempted) return available;
        attempted = true;
        try {
            String override = System.getProperty("esupdssclient.accesskit.library");
            if (override != null) {
                System.load(Path.of(override).toAbsolutePath().toString());
            } else {
                String arch = switch (System.getProperty("os.arch")) {
                    case "amd64", "x86_64" -> "x86_64";
                    case "aarch64" -> "aarch64";
                    default -> throw new IOException("Unsupported AccessKit architecture");
                };
                try (var source = AccessKitWindow.class.getResourceAsStream("/native/linux-" + arch + "/libesupaccesskit.so")) {
                    if (source == null) throw new IOException("AccessKit native library is not packaged");
                    Path directory = Files.createTempDirectory("esup-accesskit-");
                    directory.toFile().deleteOnExit();
                    Path library = directory.resolve("libesupaccesskit.so");
                    Files.copy(source, library);
                    library.toFile().deleteOnExit();
                    System.load(library.toString());
                }
            }
            available = true;
            LOGGER.info("AccessKit enabled for JavaFX windows");
        } catch (IOException | UnsatisfiedLinkError | SecurityException error) {
            LOGGER.warn("AccessKit unavailable; JavaFX windows retain their keyboard interface", error);
        }
        return available;
    }

    private AccessKitWindow(Window window) {
        this(window, true);
    }

    // Allows JavaFX model/geometry tests without starting a native accessibility connection.
    AccessKitWindow(Window window, boolean connect) {
        this.window = window;
        if (connect) handle = create();
    }

    /** Mark an association status for polite announcements when its text changes. */
    public static void liveStatus(Label label) {
        label.getProperties().put(LIVE_STATUS, true);
    }

    private long id(Node node) {
        if (node.getId() != null && node.getId().startsWith("association-")) {
            return namedIdentities.computeIfAbsent(node.getId(), ignored -> { long value = nextId; nextId += 2; return value; });
        }
        return identities.computeIfAbsent(node, ignored -> { long value = nextId; nextId += 2; return value; });
    }

    private void snapshot() {
        if (handle == 0 || window.getScene() == null) return;
        Parent root = window.getScene().getRoot();
        Bounds inner = root.localToScreen(root.getBoundsInLocal());
        if (inner == null) return;
        var entries = new ArrayList<Entry>();
        var current = new HashMap<Long, Target>();
        collect(root, 1, inner, entries, current);
        long focus = 1;
        Node owner = window.getScene().getFocusOwner();
        for (var entry : current.entrySet()) if (entry.getValue().node == owner && entry.getValue().index < 0) focus = entry.getKey();
        if (owner instanceof ComboBox<?> combo && combo.isShowing()) {
            int selected = combo.getSelectionModel().getSelectedIndex();
            if (selected >= 0) focus = optionId(combo, selected);
        } else if (owner instanceof ListView<?> list && list.getSelectionModel().getSelectedIndex() >= 0) {
            focus = optionId(list, list.getSelectionModel().getSelectedIndex());
        } else if (owner instanceof TableView<?> table && table.getSelectionModel().getSelectedIndex() >= 0) {
            focus = optionId(table, table.getSelectionModel().getSelectedIndex());
        }
        List<Double> bounds = List.of(window.getX(), window.getY(), window.getX() + window.getWidth(), window.getY() + window.getHeight(),
                inner.getMinX(), inner.getMinY(), inner.getMaxX(), inner.getMaxY());
        String title = window instanceof Stage stage ? Objects.toString(stage.getTitle(), "Esup-DSS-Client") : "Esup-DSS-Client";
        State state = new State(title, List.copyOf(entries), focus, window.isFocused(), bounds);
        targets = current;
        if (!state.equals(previous)) {
            publish(handle, title, entries.toArray(Entry[]::new), focus, window.isFocused(), bounds.stream().mapToDouble(Double::doubleValue).toArray());
            previous = state;
        }
    }

    private void collect(Node node, long parentId, Bounds inner, List<Entry> entries, Map<Long, Target> current) {
        if (!node.isVisible()) return;
        int kind = kind(node);
        if (kind != 0) {
            Bounds box = node.localToScreen(node.getBoundsInLocal());
            if (box == null || box.getWidth() == 0 || box.getHeight() == 0) return;
            long id = id(node);
            String label = node.getAccessibleText();
            String value = "";
            int anchor = 0, caret = 0;
            boolean readOnly = false;
            int state = 0, index = -1, size = 0;
            if (node instanceof CheckBox check) state = check.isIndeterminate() ? 2 : check.isSelected() ? 1 : 0;
            else if (node instanceof ToggleButton toggle) state = toggle.isSelected() ? 1 : 0;
            if (node instanceof ComboBox<?> combo) state = combo.isShowing() ? 4 : 8;
            if (node instanceof TextInputControl input) {
                String text = Objects.toString(input.getText(), "");
                anchor = text.codePointCount(0, Math.min(input.getAnchor(), text.length()));
                caret = text.codePointCount(0, Math.min(input.getCaretPosition(), text.length()));
                value = input instanceof PasswordField ? "•".repeat(text.codePointCount(0, text.length())) : text;
                readOnly = !input.isEditable();
                if (label == null) {
                    // Label.labelFor is exposed by JavaFX as LABELED_BY.
                    Object labelledBy = input.queryAccessibleAttribute(javafx.scene.AccessibleAttribute.LABELED_BY);
                    if (labelledBy instanceof Label visibleLabel) label = visibleLabel.getText();
                    if (label == null || label.isBlank()) label = input.getPromptText();
                }
            } else if (node instanceof ScrollPane scroll) {
                value = Double.toString(scroll.getVvalue());
            } else if (node instanceof Labeled labelled) {
                if (label == null) label = labelled.getText();
                if (kind == 3) value = labelled.getText();
            }
            if (label == null || label.isBlank()) {
                Object labelledBy = node.queryAccessibleAttribute(javafx.scene.AccessibleAttribute.LABELED_BY);
                if (labelledBy instanceof Label visibleLabel) label = visibleLabel.getText();
            }
            if (node instanceof ComboBox<?> combo) {
                String choice = comboText(combo, combo.getValue());
                value = choice;
                size = combo.getItems().size();
            } else if (node instanceof ListView<?> list) {
                size = list.getItems().size();
            } else if (node instanceof TableView<?> table) {
                size = table.getItems().size();
                index = table.getVisibleLeafColumns().size();
            } else if (node instanceof ProgressIndicator progress) {
                value = Double.toString(progress.getProgress());
            }
            if (kind == 3 && (value == null || value.isBlank() || "●".equals(value))) return;
            // Offscreen descendants remain discoverable so AT-SPI can scroll/focus them.
            // isVisible=false nodes are excluded above; clipping is described by their scroll parent.
            entries.add(new Entry(id, parentId, kind, Objects.toString(label, ""), Objects.toString(node.getAccessibleHelp(), ""),
                    Objects.toString(value, ""), node.isDisabled() || blockedByModalWindow(), readOnly, Boolean.TRUE.equals(node.getProperties().get(LIVE_STATUS)), state, index, size, anchor, caret,
                    box.getMinX() - inner.getMinX(), box.getMinY() - inner.getMinY(), box.getMaxX() - inner.getMinX(), box.getMaxY() - inner.getMinY()));
            current.put(id, new Target(node, -1, null));
            if (node instanceof ScrollPane scroll && scroll.getContent() != null) collect(scroll.getContent(), id, inner, entries, current);
            if (node instanceof ComboBox<?> combo && combo.isShowing()) collectOptions(combo, id, inner, entries, current);
            else if (node instanceof ListView<?> || node instanceof TableView<?>) collectOptions(node, id, inner, entries, current);
            return; // Do not export the skin's duplicate labels or internal text controls.
        }
        if (node instanceof ScrollPane scroll) {
            if (scroll.getContent() != null) collect(scroll.getContent(), parentId, inner, entries, current);
        } else if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) collect(child, parentId, inner, entries, current);
        }
    }

    private static int kind(Node node) {
        if (node instanceof CheckBox) return 5;
        if (node instanceof RadioButton) return 6;
        if (node instanceof ToggleButton) return 16;
        if (node instanceof Hyperlink) return 15;
        if (node instanceof ButtonBase) return 1;
        if (node instanceof PasswordField) return 8;
        if (node instanceof TextInputControl) return 2;
        if (node instanceof Label) return 3;
        if (node instanceof ScrollPane) return 4;
        if (node instanceof ComboBox<?>) return 7;
        if (node instanceof ListView<?>) return 9;
        if (node instanceof TableView<?>) return 11;
        if (node instanceof ProgressIndicator) return 14;
        return 0;
    }

    private long optionId(Node node, int index) {
        return optionIds.computeIfAbsent(node, ignored -> new HashMap<>()).computeIfAbsent(index, ignored -> {
            long value = nextId; nextId += 2; return value;
        });
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static String comboText(ComboBox combo, Object item) {
        return item == null ? "" : Objects.toString(combo.getConverter() == null ? item : combo.getConverter().toString(item), "");
    }

    @SuppressWarnings("unchecked")
    private static String listText(ListView<?> list, Object item) {
        var formatter = (java.util.function.Function<Object, String>) list.getProperties().get(ITEM_TEXT);
        return formatter == null ? Objects.toString(item, "") : Objects.toString(formatter.apply(item), "");
    }

    private void collectOptions(Node node, long parent, Bounds inner, List<Entry> entries, Map<Long, Target> current) {
        List<?> items;
        int selected;
        if (node instanceof ComboBox<?> combo) {
            items = combo.getItems(); selected = combo.getSelectionModel().getSelectedIndex();
        } else if (node instanceof ListView<?> list) {
            items = list.getItems(); selected = list.getSelectionModel().getSelectedIndex();
        } else {
            TableView<?> table = (TableView<?>) node;
            items = table.getItems(); selected = table.getSelectionModel().getSelectedIndex();
        }
        if (items == null) return;
        for (int i = 0; i < items.size(); i++) {
            Object item = items.get(i);
            long id = optionId(node, i);
            String label;
            int kind = 10;
            List<String> cells = List.of();
            if (node instanceof ComboBox<?> combo) label = comboText(combo, item);
            else if (node instanceof ListView<?> list) label = listText(list, item);
            else {
                kind = 12;
                cells = tableText((TableView<?>) node, i);
                label = String.join("; ", cells);
            }
            IndexedCell<?> rendered = renderedCell(node, i);
            Bounds box = rendered == null ? node.localToScreen(node.getBoundsInLocal()) : rendered.localToScreen(rendered.getBoundsInLocal());
            if (box == null) continue;
            entries.add(new Entry(id, parent, kind, label, "", "", node.isDisabled() || blockedByModalWindow(), true, false,
                    selected == i ? 16 : 0, i, 0, 0, 0, box.getMinX() - inner.getMinX(), box.getMinY() - inner.getMinY(),
                    box.getMaxX() - inner.getMinX(), box.getMaxY() - inner.getMinY()));
            current.put(id, new Target(node, i, item));
            if (node instanceof TableView<?> table) {
                for (int column = 0; column < cells.size(); column++) {
                    long cellId = optionId(node, -2 - i * cells.size() - column);
                    entries.add(new Entry(cellId, id, 13, cells.get(column), "", "", node.isDisabled() || blockedByModalWindow(), true,
                            false, 0, i, column, 0, 0, box.getMinX() - inner.getMinX(), box.getMinY() - inner.getMinY(),
                            box.getMaxX() - inner.getMinX(), box.getMaxY() - inner.getMinY()));
                    current.put(cellId, new Target(table, i, item));
                }
            } else if (rendered instanceof ListCell<?> cell && cell.getGraphic() instanceof Parent graphic) {
                collectItemActions(graphic, id, inner, entries, current);
            }
        }
        if (items.isEmpty()) {
            Node placeholder = node instanceof TableView<?> table ? table.getPlaceholder() : node instanceof ListView<?> list ? list.getPlaceholder() : null;
            if (placeholder != null) collect(placeholder, parent, inner, entries, current);
        }
    }

    private static IndexedCell<?> renderedCell(Node node, int index) {
        if (node instanceof ComboBox<?>) return null;
        for (Node candidate : node.lookupAll(node instanceof TableView<?> ? ".table-row-cell" : ".list-cell")) {
            if (candidate instanceof IndexedCell<?> cell && !cell.isEmpty() && cell.getIndex() == index) return cell;
        }
        return null;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static List<String> tableText(TableView<?> table, int row) {
        List<String> values = new ArrayList<>();
        for (TableColumn column : table.getVisibleLeafColumns()) {
            Object value = column.getCellData(row);
            values.add(column.getText() + ": " + Objects.toString(value, ""));
        }
        return values;
    }

    private void collectItemActions(Parent parent, long id, Bounds inner, List<Entry> entries, Map<Long, Target> current) {
        for (Node child : parent.getChildrenUnmodifiable()) {
            if (child instanceof ButtonBase) collect(child, id, inner, entries, current);
            else if (child instanceof Parent nested) collectItemActions(nested, id, inner, entries, current);
        }
    }

    private void selectOption(Target target, String action) {
        if (!Set.of("focus", "click", "scrollIntoView").contains(action)) return;
        Node node = target.node;
        int index = target.index;
        List<?> items = node instanceof ComboBox<?> combo ? combo.getItems() : node instanceof ListView<?> list ? list.getItems() : ((TableView<?>) node).getItems();
        if (index >= items.size() || items.get(index) != target.item) return; // Reject actions on a recycled/deleted item.
        if (node instanceof ComboBox<?> combo) {
            combo.getSelectionModel().select(index);
            if ("click".equals(action)) combo.hide();
        } else if (node instanceof ListView<?> list) {
            list.scrollTo(index);
            if (!"scrollIntoView".equals(action)) list.getSelectionModel().select(index);
        } else if (node instanceof TableView<?> table) {
            table.scrollTo(index);
            if (!"scrollIntoView".equals(action)) table.getSelectionModel().select(index);
        }
        if (!"scrollIntoView".equals(action)) node.requestFocus();
    }


    /** JNI callback; always asynchronous to avoid blocking AccessKit on the FX thread. */
    private void dispatch(String action, long target, String value, int anchor, int caret) {
        Platform.runLater(() -> {
            Target binding = targets.get(target);
            Node node = binding == null ? null : binding.node;
            if (handle == 0 || node == null || node.isDisabled() || !window.isShowing() || blockedByModalWindow()) return;
            if (binding.index >= 0) {
                selectOption(binding, action);
                snapshot();
                return;
            }
            if (node instanceof ComboBox<?> combo && ("click".equals(action) || "expand".equals(action) || "collapse".equals(action))) {
                if ("collapse".equals(action) || "click".equals(action) && combo.isShowing()) combo.hide();
                else combo.show();
            } else if ("focus".equals(action) || "scrollIntoView".equals(action)) {
                if ("focus".equals(action)) node.requestFocus();
                for (Node ancestor = node.getParent(); ancestor != null; ancestor = ancestor.getParent()) {
                    if (ancestor instanceof ScrollPane scroll) {
                        Bounds position = scroll.getContent().sceneToLocal(node.localToScene(node.getBoundsInLocal()));
                        double availableHeight = scroll.getContent().getBoundsInLocal().getHeight() - scroll.getViewportBounds().getHeight();
                        if (availableHeight > 0) scroll.setVvalue(Math.max(0, Math.min(1, position.getMinY() / availableHeight)));
                    }
                }
            } else if (node instanceof ScrollPane scroll && ("scrollDown".equals(action) || "scrollUp".equals(action))) {
                scroll.setVvalue(Math.max(scroll.getVmin(), Math.min(scroll.getVmax(), scroll.getVvalue() + ("scrollDown".equals(action) ? 0.25 : -0.25))));
            } else if ("click".equals(action) && node instanceof ButtonBase button) {
                button.fire();
            } else if (node instanceof TextInputControl input) {
                if ("selection".equals(action)) input.selectRange(utf16(input.getText(), anchor), utf16(input.getText(), caret));
                else if (input.isEditable() && "setValue".equals(action)) input.setText(value);
                else if (input.isEditable() && "replace".equals(action)) input.replaceSelection(value);
            }
            snapshot();
        });
    }

    private boolean blockedByModalWindow() {
        for (Window other : Window.getWindows()) {
            if (other == window || !other.isShowing() || !(other instanceof Stage stage)) continue;
            if (stage.getModality() == javafx.stage.Modality.NONE) continue;
            // A modal child's owner is blocked; its ancestors are blocked as well.
            for (Window owner = stage.getOwner(); owner != null; owner = owner instanceof Stage parent ? parent.getOwner() : null) {
                if (owner == window) return true;
            }
            // Do not block a child dialog by its own application-modal parent.
            if (stage.getModality() == javafx.stage.Modality.APPLICATION_MODAL) {
                boolean descendant = false;
                for (Window owner = window instanceof Stage current ? current.getOwner() : null; owner != null;
                     owner = owner instanceof Stage parent ? parent.getOwner() : null) {
                    if (owner == other) descendant = true;
                }
                if (!descendant) return true;
            }
        }
        return false;
    }

    private static int utf16(String text, int character) {
        return text.offsetByCodePoints(0, Math.max(0, Math.min(character, text.codePointCount(0, text.length()))));
    }

    @Override public void close() {
        timer.stop();
        window.removeEventHandler(WindowEvent.WINDOW_HIDDEN, hiddenHandler);
        if (handle != 0) { long old = handle; handle = 0; destroy(old); }
        targets = Map.of();
        identities.clear();
        namedIdentities.clear();
        optionIds.clear();
        window.getProperties().remove(WINDOW_KEY);
    }

    private record Target(Node node, int index, Object item) { }

    private record State(String title, List<Entry> entries, long focus, boolean active, List<Double> bounds) { }
    // Field names/signatures are consumed by bridge.c. Native code copies all data during publish().
    private record Entry(long id, long parent, int kind, String label, String description, String value, boolean disabled,
                         boolean readOnly, boolean live, int state, int index, int size, int anchor, int caret, double x0, double y0, double x1, double y1) { }
    private native long create();
    private static native void publish(long handle, String title, Entry[] entries, long focus, boolean active, double[] bounds);
    private static native void destroy(long handle);
}
