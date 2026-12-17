package org.esupportail.esupdssclient.dssclient;

import javafx.application.Platform;
import javafx.fxml.FXMLLoader;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import org.esupportail.esupdssclient.api.KeystoreType;
import org.esupportail.esupdssclient.view.ui.ConfigureKeystoreController;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.esupportail.esupdssclient.UserPreferences;
import org.esupportail.esupdssclient.i18n.I18n;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class DssClientAccessibilityTest {
    @BeforeClass
    public static void startToolkit() throws Exception {
        CompletableFuture<Void> started = new CompletableFuture<>();
        Runnable ready = () -> {
            Platform.setImplicitExit(false);
            started.complete(null);
        };
        try {
            Platform.startup(ready);
        } catch (IllegalStateException alreadyStarted) {
            Platform.runLater(ready);
        }
        started.get(10, TimeUnit.SECONDS);
    }

    @Test
    public void initialKeystoreTypeKeepsBothFormatsSelectable() throws Exception {
        onFx(() -> {
            FXMLLoader loader = new FXMLLoader(getClass().getResource("/fxml/configure-keystore.fxml"), I18n.bundle());
            loader.load();
            ConfigureKeystoreController controller = loader.getController();
            controller.init("Esup-DSS-Client", KeystoreType.PKCS12);
            ComboBox<KeystoreType> types =
                    (ComboBox<KeystoreType>) loader.getNamespace().get("keystoreType");
            assertFalse(types.isDisabled());
            assertEquals(List.of(KeystoreType.JKS,
                    KeystoreType.PKCS12), types.getItems());
            assertEquals(KeystoreType.PKCS12, types.getValue());
            types.setValue(KeystoreType.JKS);
            assertEquals(KeystoreType.JKS, types.getValue());
            assertFalse(((Button) loader.getNamespace().get("selectFile")).isDisabled());
        });
    }

    @Test
    public void keystoreTitlePrecedesOriginInLocalPresentation() throws Exception {
        onFx(() -> {
            FXMLLoader loader = new FXMLLoader(getClass().getResource("/fxml/configure-keystore.fxml"), I18n.bundle());
            Parent root = loader.load();
            org.esupportail.esupdssclient.StandaloneUIDisplay display = new org.esupportail.esupdssclient.StandaloneUIDisplay();
            Class<?> type = display.getClass();
            java.lang.reflect.Field presentation = type.getDeclaredField("localSigningPresentation");
            presentation.setAccessible(true);
            presentation.setBoolean(display, true);
            java.lang.reflect.Field provenance = type.getDeclaredField("localSigningOrigin");
            provenance.setAccessible(true);
            provenance.set(display, "https://example.org");
            java.lang.reflect.Field containerField = type.getDeclaredField("blockingContainer");
            containerField.setAccessible(true);
            javafx.scene.layout.BorderPane container = (javafx.scene.layout.BorderPane) containerField.get(display);
            container.setCenter(root);
            java.lang.reflect.Method headerMethod = type.getDeclaredMethod("createDssClientStepper",
                    org.esupportail.esupdssclient.StandaloneUIDisplay.DssClientSigningStep.class);
            headerMethod.setAccessible(true);
            Parent header = (Parent) headerMethod.invoke(display,
                    org.esupportail.esupdssclient.StandaloneUIDisplay.DssClientSigningStep.CERTIFICATE);
            Label origin = (Label) root.lookup("#keystore-origin");
            assertTrue(origin.isVisible());
            assertTrue(origin.isManaged());
            assertEquals(I18n.text("signing.origin", "https://example.org"), origin.getText());
            VBox top = (VBox) ((javafx.scene.layout.BorderPane) root).getTop();
            assertTrue(top.getChildren().indexOf(root.lookup(".title")) < top.getChildren().indexOf(origin));
            assertFalse(header.getChildrenUnmodifiable().contains(origin));
            headerMethod.invoke(display, org.esupportail.esupdssclient.StandaloneUIDisplay.DssClientSigningStep.CERTIFICATE);
            assertEquals(1, root.lookupAll("#keystore-origin").size());
        });
    }

    @Test
    public void keystoreRowsFitStyledControls() throws Exception {
        onFx(() -> {
            FXMLLoader loader = new FXMLLoader(getClass().getResource("/fxml/configure-keystore.fxml"), I18n.bundle());
            Parent root = loader.load();
            Scene scene = new Scene(root, 620, 800);
            scene.getStylesheets().add(getClass().getResource("/styles/esupdssclient.css").toExternalForm());
            root.applyCss();
            root.layout();
            Node type = root.lookup("#keystoreType");
            Node select = root.lookup("#selectFile");
            assertTrue("Rows must leave space between the controls",
                    select.localToParent(select.getLayoutBounds()).getMinY()
                            - type.localToParent(type.getLayoutBounds()).getMaxY() >= 18);
            assertTrue(select.getLayoutBounds().getHeight() >= select.minHeight(-1));
            javafx.scene.layout.Region form = (javafx.scene.layout.Region) root.lookup("#keystore-form");
            assertTrue("The certificate form must stay compact in a tall window", form.getHeight() < 200);
            assertTrue("The form must remain above the empty space", form.getLayoutY() < 240);
            double compactHeight = form.getHeight();
            ((javafx.scene.layout.Region) root).resize(620, 1200);
            root.layout();
            assertEquals(compactHeight, form.getHeight(), 0.001);
        });
    }

    @Test
    public void fxmlFieldsExposeTheirVisibleLabels() throws Exception {
        onFx(() -> {
            for (String file : List.of("password-input", "preferences", "configure-keystore", "pkcs11-params")) {
                FXMLLoader loader = new FXMLLoader(getClass().getResource("/fxml/" + file + ".fxml"), I18n.bundle());
                Parent root = loader.load();
                List<Label> labels = labels(root);
                long linked = labels.stream().filter(label -> label.getLabelFor() != null).count();
                assertEquals(file, file.equals("preferences") ? 10 : file.equals("configure-keystore") ? 2 : 1, linked);
                for (Label label : labels) {
                    if (label.getLabelFor() != null) {
                        assertFalse(label.getText().isBlank());
                        assertTrue(label.getLabelFor().isFocusTraversable());
                    }
                }
            }
        });
    }

    @Test
    public void associationsFitRightThirdOnFirstOpening() throws Exception {
        assertAssociationsFitRightThird(List.of(new DssClientAssociation(
                "https://example.org", "device", "secret", "wss://example.org/dss-client/ws")));
    }

    @Test
    public void emptyAssociationsFitRightThirdOnFirstOpening() throws Exception {
        assertAssociationsFitRightThird(List.of());
    }

    private void assertAssociationsFitRightThird(List<DssClientAssociation> associations) throws Exception {
        onFx(() -> {
            UserPreferences preferences = mock(UserPreferences.class);
            DssClientConnectionManager manager = mock(DssClientConnectionManager.class);
            when(preferences.getDssClientAssociations()).thenReturn(associations);
            when(manager.getStatus("device")).thenReturn(DssClientConnectionManager.ConnectionStatus.CONNECTED);
            new DssClientSetupDialog(preferences, null, manager).show();
        });
        onFx(() -> { });
        onFx(() -> {
            javafx.stage.Window window = javafx.stage.Window.getWindows().stream()
                    .filter(candidate -> candidate.getScene().lookup("#association-add") != null)
                    .findFirst().get();
            try {
                javafx.geometry.Rectangle2D bounds = javafx.stage.Screen.getScreens().stream()
                        .max(java.util.Comparator.comparingDouble(screen -> screen.getBounds().getMaxX()))
                        .get().getVisualBounds();
                assertEquals(bounds.getMaxX() - bounds.getWidth() / 3, window.getX(), 1.0);
                assertEquals(bounds.getWidth() / 3, window.getWidth(), 1.0);
                assertEquals(bounds.getHeight(), window.getHeight(), 1.0);
                window.getScene().getRoot().applyCss();
                window.getScene().getRoot().layout();
                Node action = window.getScene().lookup("#association-add");
                if (!associations.isEmpty()) {
                    action = window.getScene().lookup("#association-dissociate-device");
                }
                javafx.geometry.Bounds actionBounds = action.localToScene(action.getBoundsInLocal());
                assertTrue(actionBounds.getMinX() >= 0);
                assertTrue(actionBounds.getMaxX() <= window.getScene().getWidth());
            } finally {
                window.hide();
            }
        });
    }

    @Test
    public void repeatedUpdatesKeepControlsAndStatusChangesRestoreFocusedAction() throws Exception {
        onFx(() -> {
            UserPreferences preferences = mock(UserPreferences.class);
            DssClientConnectionManager manager = mock(DssClientConnectionManager.class);
            DssClientAssociation association = new DssClientAssociation("https://example.org", "device", "secret", "wss://example.org/dss-client/ws");
            when(preferences.getDssClientAssociations()).thenReturn(List.of(association));
            when(manager.getStatus("device")).thenReturn(DssClientConnectionManager.ConnectionStatus.CONNECTED);
            DssClientSetupDialog dialog = new DssClientSetupDialog(preferences, null, manager);
            var refresh = DssClientSetupDialog.class.getDeclaredMethod("refreshAssociationRows", VBox.class);
            refresh.setAccessible(true);
            VBox rows = new VBox();
            javafx.scene.control.Button fallback = new javafx.scene.control.Button("Add");
            rows.getProperties().put("focusFallback", fallback);
            Stage stage = new Stage();
            Scene scene = new Scene(new VBox(rows, fallback));
            stage.setScene(scene);
            try {
                stage.show();
                refresh.invoke(dialog, rows);
                Node action = rows.lookup("#association-dissociate-device");
                assertNotNull(action);
                assertTrue(action.getAccessibleText().contains("https://example.org"));
                action.requestFocus();
                assertSame(action, scene.getFocusOwner());
                refresh.invoke(dialog, rows);
                assertSame(action, rows.lookup("#association-dissociate-device"));
                when(manager.getStatus("device")).thenReturn(DssClientConnectionManager.ConnectionStatus.DISCONNECTED);
                refresh.invoke(dialog, rows);
                assertSame(rows.lookup("#association-dissociate-device"), scene.getFocusOwner());
                when(preferences.getDssClientAssociations()).thenReturn(List.of());
                refresh.invoke(dialog, rows);
                assertSame(fallback, scene.getFocusOwner());
            } finally {
                stage.close();
            }
        });
    }

    @Test
    @SuppressWarnings("unchecked")
    public void languageSelectionIsSavedOnlyOnSaveAndTakesEffectAfterRestart() throws Exception {
        onFx(() -> {
            var node = java.util.prefs.Preferences.userRoot().node("esup-language-test-" + java.util.UUID.randomUUID());
            var secrets = mock(org.esupportail.esupdssclient.dssclient.secret.SecretStore.class);
            var preferences = new UserPreferences(node, secrets);
            var configurer = mock(org.esupportail.esupdssclient.GlobalConfigurer.class);
            var launcher = org.esupportail.esupdssclient.EsupDSSClientLauncher.class;
            var propsField = launcher.getDeclaredField("props");
            var configurerField = launcher.getDeclaredField("globalConfigurer");
            propsField.setAccessible(true);
            configurerField.setAccessible(true);
            Object previousProps = propsField.get(null);
            Object previousConfigurer = configurerField.get(null);
            java.util.Locale activeLocale = I18n.locale();
            try {
                propsField.set(null, new java.util.Properties());
                configurerField.set(null, configurer);
                FXMLLoader loader = new FXMLLoader(getClass().getResource("/fxml/preferences.fxml"), I18n.bundle());
                loader.load();
                var controller = (org.esupportail.esupdssclient.view.ui.PreferencesController) loader.getController();
                var operation = new org.esupportail.esupdssclient.view.core.UIOperation<Void>();
                var operationController = org.esupportail.esupdssclient.view.core.UIOperation.class.getDeclaredField("controller");
                operationController.setAccessible(true);
                operationController.set(operation, controller);
                operation.setDisplay(mock(org.esupportail.esupdssclient.view.core.UIDisplay.class));
                controller.setUIOperation(operation);
                controller.init(configurer, preferences, false);
                var language = (javafx.scene.control.ComboBox<String>) loader.getNamespace().get("language");
                assertEquals(List.of("", "fr", "en", "es"), language.getItems());
                assertEquals("", language.getValue());
                language.setValue("es");
                ((Button) loader.getNamespace().get("cancel")).fire();
                assertEquals("", new UserPreferences(node, secrets).getLanguage());
                ((Button) loader.getNamespace().get("ok")).fire();
                assertEquals("es", new UserPreferences(node, secrets).getLanguage());
                assertEquals(activeLocale, I18n.locale());

                // Opening preferences again shows the pending choice, while the current UI stays in its language.
                controller.init(configurer, new UserPreferences(node, secrets), false);
                assertEquals("es", language.getValue());
                language.setValue("");
                ((Button) loader.getNamespace().get("ok")).fire();
                assertEquals("", new UserPreferences(node, secrets).getLanguage());
                preferences.setLanguage("fr");
                controller.init(configurer, preferences, true);
                assertTrue(language.isDisabled());
                controller.init(configurer, preferences, false);
                ((Button) loader.getNamespace().get("reset")).fire();
                assertEquals("", new UserPreferences(node, secrets).getLanguage());
                assertEquals(activeLocale, I18n.locale());
            } finally {
                propsField.set(null, previousProps);
                configurerField.set(null, previousConfigurer);
                node.removeNode();
            }
        });
    }

    private static List<Label> labels(Parent parent) {
        java.util.ArrayList<Label> result = new java.util.ArrayList<>();
        for (Node node : parent.getChildrenUnmodifiable()) {
            if (node instanceof Label label) result.add(label);
            if (node instanceof Parent child) result.addAll(labels(child));
        }
        return result;
    }

    private static void onFx(CheckedRunnable action) throws Exception {
        CompletableFuture<Void> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                action.run();
                result.complete(null);
            } catch (Throwable error) {
                result.completeExceptionally(error);
            }
        });
        result.get(15, TimeUnit.SECONDS);
    }

    private interface CheckedRunnable {
        void run() throws Exception;
    }
}
