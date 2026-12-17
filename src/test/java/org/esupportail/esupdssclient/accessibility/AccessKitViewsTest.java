package org.esupportail.esupdssclient.accessibility;

import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import org.esupportail.esupdssclient.i18n.I18n;
import org.junit.BeforeClass;
import org.junit.Test;

import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/** JavaFX-only regression tests. No native connection, AT-SPI session or Orca process. */
public class AccessKitViewsTest {
    @BeforeClass public static void toolkit() throws Exception {
        CompletableFuture<Void> ready = new CompletableFuture<>();
        Runnable started = () -> { Platform.setImplicitExit(false); ready.complete(null); };
        try { Platform.startup(started); } catch (IllegalStateException alreadyStarted) { Platform.runLater(started); }
        ready.get(10, TimeUnit.SECONDS);
    }

    @Test public void approvalWindowUsesSharedThemeAndKeepsCopyAndCloseActions() throws Exception {
        org.esupportail.esupdssclient.dssclient.DssClientPromptWindow prompt =
                new org.esupportail.esupdssclient.dssclient.DssClientPromptWindow();
        prompt.showApprovalCode(I18n.text("association.code"), I18n.text("association.code"), "123456", "");
        onFx(() -> {
            java.lang.reflect.Field field = prompt.getClass().getDeclaredField("stage");
            field.setAccessible(true);
            Stage stage = (Stage) field.get(prompt);
            try {
                stage.getScene().getRoot().applyCss(); stage.getScene().getRoot().layout();
                assertFalse(stage.getScene().getStylesheets().isEmpty());
                assertEquals("Esup-DSS-Client", stage.getTitle());
                assertEquals(javafx.scene.paint.Color.WHITE,
                        ((Region) stage.getScene().getRoot()).getBackground().getFills().get(0).getFill());
                TextField code = (TextField) stage.getScene().getRoot().lookup(".ui-code");
                assertFalse(code.isEditable());
                assertEquals("123456", code.getText());
                assertSame(code, stage.getScene().getFocusOwner());
                Button copy = (Button) stage.getScene().getRoot().lookup(".btn-primary");
                copy.fire();
                assertEquals("123456", javafx.scene.input.Clipboard.getSystemClipboard().getString());
                java.nio.file.Path capture = java.nio.file.Path.of("target", "theme-captures", "approval.png");
                java.nio.file.Files.createDirectories(capture.getParent());
                javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(
                        stage.getScene().snapshot(null), null), "png", capture.toFile());
                Button close = (Button) stage.getScene().getRoot().lookup(".btn-secondary");
                assertTrue(close.isCancelButton());
                close.fire();
                assertFalse(stage.isShowing());
            } finally { stage.close(); }
        });
    }

    @Test public void allFxmlViewsLoadWithSharedTheme() throws Exception {
        onFx(() -> {
            for (String name : List.of("about", "api-selection", "configure-keystore", "key-selection",
                    "local-signing", "manage-keystores", "message", "message-no-button", "password-input",
                    "pkcs11-params", "preferences", "product-selection", "provide-feedback", "save-keystore",
                    "store-result", "unsupported-product")) {
                FXMLLoader loader = new FXMLLoader(getClass().getResource("/fxml/" + name + ".fxml"), I18n.bundle());
                Parent root = loader.load();
                try (View view = new View(root)) {
                    assertEquals(name, javafx.scene.paint.Color.WHITE,
                            ((Region) root).getBackground().getFills().get(0).getFill());
                    if ("about".equals(name)) {
                        assertNull(root.lookup(".title"));
                    } else {
                        assertTrue(name, root.lookup(".title") != null || root.lookup(".local-signing-title") != null);
                    }
                    for (Node node : root.lookupAll(".title")) {
                        assertEquals(name, javafx.geometry.Pos.CENTER_LEFT, ((Label) node).getAlignment());
                    }
                    if ("about".equals(name)) { assertNull(((javafx.scene.layout.BorderPane) root).getCenter()); }
                    if ("preferences".equals(name)) {
                        Region form = (Region) root.lookup(".preferences-form");
                        assertTrue(form.getBackground() == null || form.getBackground().getFills().isEmpty());
                    }
                    for (Node node : root.lookupAll(".form-container")) {
                        assertEquals(name, javafx.scene.paint.Color.web("#f3f2fd"),
                                ((Region) node).getBackground().getFills().get(0).getFill());
                    }
                    java.nio.file.Path capture = java.nio.file.Path.of("target", "theme-captures", name + ".png");
                    java.nio.file.Files.createDirectories(capture.getParent());
                    javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(
                            view.stage.getScene().snapshot(null), null), "png", capture.toFile());
                }
            }
        });
    }

    @Test public void localDeadlineKeepsExpiryAndChangesOnlyPresentation() throws Exception {
        onFx(() -> {
            FXMLLoader loader = new FXMLLoader(getClass().getResource("/fxml/local-signing.fxml"), I18n.bundle());
            Parent root = loader.load();
            org.esupportail.esupdssclient.view.ui.LocalSigningController controller = loader.getController();
            Label deadline = (Label) loader.getNamespace().get("deadline");
            javafx.css.PseudoClass urgent = javafx.css.PseudoClass.getPseudoClass("urgent");
            try (View view = new View(root)) {
                controller.deadline(System.nanoTime() + TimeUnit.SECONDS.toNanos(90));
                assertEquals(I18n.text("signing.local.remaining", "01:30"), deadline.getText());
                assertFalse(deadline.getPseudoClassStates().contains(urgent));
                controller.deadline(System.nanoTime() + TimeUnit.SECONDS.toNanos(59));
                assertEquals(I18n.text("signing.local.remaining", "00:59"), deadline.getText());
                assertTrue(deadline.getPseudoClassStates().contains(urgent));
                controller.deadline(System.nanoTime() - 1);
                assertEquals(I18n.text("signing.local.remaining", "00:00"), deadline.getText());
                assertTrue(((Button) loader.getNamespace().get("sign")).isDisabled());
                controller.deadline(0);
                assertFalse(deadline.isManaged());
                assertFalse(deadline.getPseudoClassStates().contains(urgent));
            }
        });
    }

    @Test public void preferencesHaveLabelsStatesChoicesAndMaskedPassword() throws Exception {
        onFx(() -> {
            FXMLLoader loader = new FXMLLoader(getClass().getResource("/fxml/preferences.fxml"), I18n.bundle());
            Parent root = loader.load();
            ((PasswordField) loader.getNamespace().get("proxyPassword")).setText("private-PIN-🔑");
            ((CheckBox) loader.getNamespace().get("useHttps")).setSelected(true);
            @SuppressWarnings("unchecked") ComboBox<String> languages = (ComboBox<String>) loader.getNamespace().get("language");
            try (View view = new View(root)) {
                languages.show();
                view.layout();
                Snapshot snapshot = view.snapshot();
                Object password = snapshot.byKind(8);
                assertFalse(text(password, "label").isBlank());
                assertFalse(snapshot.entries.toString().contains("private-PIN"));
                assertEquals("•".repeat(13), text(password, "value"));
                assertEquals(1, number(snapshot.byLabel(I18n.text("preferences.https"), 5), "state") & 1);
                assertTrue((number(snapshot.byKind(7), "state") & 4) != 0);
                Object spanish = snapshot.byLabel(I18n.text("preferences.language.es"), 10);
                view.select(snapshot, spanish, "click");
                assertEquals("es", languages.getValue());
                assertFalse(languages.isShowing());
            }
        });
    }

    @Test public void virtualListAndTableActionsSelectActualItemsAndRejectDeletedOnes() throws Exception {
        onFx(() -> {
            ListView<String> list = new ListView<>();
            list.setAccessibleText("Certificates");
            list.setPrefHeight(180);
            list.getItems().setAll("one", "two", "three");
            AccessKitWindow.itemText(list, value -> "Certificate " + value);
            TableView<String> table = new TableView<>();
            table.setAccessibleText("Keystores");
            table.setPrefHeight(180);
            TableColumn<String, String> column = new TableColumn<>("Name");
            column.setCellValueFactory(value -> new javafx.beans.property.ReadOnlyStringWrapper(value.getValue()));
            table.getColumns().add(column);
            table.getItems().setAll("first", "second");
            RadioButton radio = new RadioButton("API");
            radio.setSelected(true);
            ProgressIndicator progress = new ProgressIndicator(0.5);
            progress.setMinSize(40, 40);
            progress.setMaxSize(40, 40);
            try (View view = new View(new VBox(list, table, radio, progress))) {
                Snapshot snapshot = view.snapshot();
                Object option = snapshot.byLabel("Certificate three", 10);
                view.select(snapshot, option, "click");
                assertEquals("three", list.getSelectionModel().getSelectedItem());
                Object row = snapshot.byLabel("Name: second", 12);
                view.select(snapshot, row, "focus");
                assertEquals("second", table.getSelectionModel().getSelectedItem());
                assertEquals(2, number(snapshot.byKind(11), "size"));
                assertEquals(1, number(snapshot.byKind(11), "index"));
                assertEquals(1, number(snapshot.byKind(6), "state"));
                assertEquals("0.5", text(snapshot.byKind(14), "value"));
                list.getItems().set(2, "replacement");
                list.getSelectionModel().clearSelection();
                view.select(snapshot, option, "click");
                assertNull(list.getSelectionModel().getSelectedItem());
                assertTrue(view.snapshot().entries.stream().noneMatch(entry -> "Certificate three".equals(uncheckedText(entry, "label"))));
            }
        });
    }

    @Test public void pinFocusOutlineFollowsRoundedFieldWithoutMovingLayout() throws Exception {
        onFx(() -> {
            FXMLLoader loader = new FXMLLoader(getClass().getResource("/fxml/local-signing.fxml"), I18n.bundle());
            Parent root = loader.load();
            PasswordField pin = (PasswordField) loader.getNamespace().get("secret");
            Button cancel = (Button) loader.getNamespace().get("cancel");
            pin.setDisable(false);
            try (View view = new View(root)) {
                cancel.requestFocus(); view.layout();
                javafx.geometry.Insets insets = pin.getInsets();
                double width = pin.getWidth(), height = pin.getHeight();
                double nextY = cancel.localToScene(cancel.getBoundsInLocal()).getMinY();
                pin.requestFocus(); view.layout();
                assertSame(pin, view.stage.getScene().getFocusOwner());
                assertEquals(insets, pin.getInsets());
                assertEquals(width, pin.getWidth(), 0.001);
                assertEquals(height, pin.getHeight(), 0.001);
                assertEquals(nextY, cancel.localToScene(cancel.getBoundsInLocal()).getMinY(), 0.001);
                assertEquals(10, pin.getBorder().getStrokes().get(0).getRadii().getTopLeftHorizontalRadius(), 0.001);
                assertEquals(8, pin.getBorder().getStrokes().get(1).getRadii().getTopLeftHorizontalRadius(), 0.001);
                java.nio.file.Path capture = java.nio.file.Path.of("target", "wss-captures", "pin-focus.png");
                java.nio.file.Files.createDirectories(capture.getParent());
                javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(
                        view.stage.getScene().snapshot(null), null), "png", capture.toFile());
            }
        });
    }

    @Test public void focusBorderDoesNotChangeSizeInsetsOrNeighbourPosition() throws Exception {
        onFx(() -> {
            List<Region> controls = List.of(new Button("Button"), new ToggleButton("Toggle"), new TextField("Text"),
                    new PasswordField(), new TextArea("Text area"), new CheckBox("Check"), new RadioButton("Radio"),
                    new ComboBox<>(), new ListView<>(), new TableView<>(), new Hyperlink("Link"));
            Button neighbour = new Button("Next control");
            for (Region control : controls) {
                control.setMaxHeight(65);
                try (View view = new View(new VBox(control, neighbour))) {
                    neighbour.requestFocus(); view.layout();
                    double width = control.prefWidth(-1), height = control.prefHeight(-1);
                    javafx.geometry.Insets insets = control.getInsets();
                    double nextY = neighbour.getLayoutY();
                    control.requestFocus(); view.layout();
                    assertSame(control, view.stage.getScene().getFocusOwner());
                    assertEquals(control.getClass().getSimpleName(), width, control.prefWidth(-1), 0.001);
                    assertEquals(control.getClass().getSimpleName(), height, control.prefHeight(-1), 0.001);
                    assertEquals(control.getClass().getSimpleName(), insets, control.getInsets());
                    assertEquals(control.getClass().getSimpleName(), nextY, neighbour.getLayoutY(), 0.001);
                }
            }
        });
    }

    private static final class View implements AutoCloseable {
        final Stage stage = new Stage();
        final AccessKitWindow bridge;
        View(Parent root) {
            stage.setScene(new Scene(root, 800, 700));
            stage.getScene().getStylesheets().add(AccessKitViewsTest.class.getResource("/styles/esupdssclient.css").toExternalForm());
            stage.show(); layout();
            bridge = new AccessKitWindow(stage, false);
        }
        void layout() { stage.getScene().getRoot().applyCss(); stage.getScene().getRoot().layout(); }
        @SuppressWarnings("unchecked") Snapshot snapshot() throws Exception {
            List<Object> entries = new ArrayList<>(); Map<Long, Object> targets = new HashMap<>();
            Method collect = AccessKitWindow.class.getDeclaredMethod("collect", Node.class, long.class, Bounds.class, List.class, Map.class);
            collect.setAccessible(true);
            collect.invoke(bridge, stage.getScene().getRoot(), 1L, stage.getScene().getRoot().localToScreen(stage.getScene().getRoot().getBoundsInLocal()), entries, targets);
            return new Snapshot(entries, targets);
        }
        void select(Snapshot snapshot, Object entry, String action) throws Exception {
            long id = ((Number) property(entry, "id")).longValue();
            Object target = snapshot.targets.get(id);
            Method select = AccessKitWindow.class.getDeclaredMethod("selectOption", target.getClass(), String.class);
            select.setAccessible(true); select.invoke(bridge, target, action);
        }
        public void close() { bridge.close(); stage.close(); }
    }
    private record Snapshot(List<Object> entries, Map<Long, Object> targets) {
        Object byKind(int kind) throws Exception { for (Object e : entries) if (number(e, "kind") == kind) return e; throw new AssertionError("Missing kind " + kind); }
        Object byLabel(String label, int kind) throws Exception {
            for (Object e : entries) if (number(e, "kind") == kind && text(e, "label").equals(label)) return e;
            throw new AssertionError("Missing " + label + " kind=" + kind + " in " + entries);
        }
    }
    private static Object property(Object object, String name) throws Exception { Method m = object.getClass().getDeclaredMethod(name); m.setAccessible(true); return m.invoke(object); }
    private static String text(Object object, String name) throws Exception { return (String) property(object, name); }
    private static String uncheckedText(Object object, String name) { try { return text(object, name); } catch (Exception e) { throw new RuntimeException(e); } }
    private static int number(Object object, String name) throws Exception { return ((Number) property(object, name)).intValue(); }
    private interface CheckedAction { void run() throws Exception; }
    private static void onFx(CheckedAction action) throws Exception {
        CompletableFuture<Void> result = new CompletableFuture<>();
        Platform.runLater(() -> { try { action.run(); result.complete(null); } catch (Throwable error) { result.completeExceptionally(error); } });
        result.get(20, TimeUnit.SECONDS);
    }
}
