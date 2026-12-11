package org.esupportail.esupdssclient.accessibility;

import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;

/** Run in an isolated D-Bus/Xvfb session with -Xcheck:jni; does not launch Orca. */
public final class AccessKitNativeSmokeProbe {
    private static int completed;

    public static void main(String[] args) {
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            error.printStackTrace();
            System.exit(1);
        });
        Platform.startup(() -> {
            Platform.setImplicitExit(false);
            System.out.println("NATIVE_SMOKE_JAVA=" + System.getProperty("java.runtime.version"));
            AccessKitWindow.install();
            next();
        });
    }

    private static void next() {
        if (completed == 12) {
            System.out.println("NATIVE_SMOKE_OK windows=" + completed);
            Platform.exit();
            return;
        }
        Stage stage = new Stage();
        // The splash stage has no title. Exercise both its default and explicit null.
        if (completed % 3 == 1) stage.setTitle(null);
        if (completed % 3 == 2) stage.setTitle("Préférences – Español 🔑");
        ComboBox<String> choices = new ComboBox<>();
        choices.getItems().setAll("Système", "Français", "English", "Español");
        ListView<String> list = new ListView<>();
        list.getItems().setAll("First", "Second");
        TableView<String> table = new TableView<>();
        TableColumn<String, String> column = new TableColumn<>("Name");
        column.setCellValueFactory(value -> new javafx.beans.property.ReadOnlyStringWrapper(value.getValue()));
        table.getColumns().add(column);
        table.getItems().setAll("First", "Second");
        stage.setScene(new Scene(new VBox(new Button("Continue"), new TextField("été 🔑"),
                new PasswordField(), new CheckBox("HTTPS"), new RadioButton("API"), choices, list, table,
                new ProgressIndicator(0.5), new ProgressIndicator(-1)), 650, 700));
        stage.show();
        PauseTransition update = new PauseTransition(Duration.millis(200));
        update.setOnFinished(event -> {
            AccessKitWindow bridge = stage.getProperties().values().stream()
                    .filter(AccessKitWindow.class::isInstance).map(AccessKitWindow.class::cast)
                    .findFirst().orElseThrow(() -> new AssertionError("Native bridge was not attached"));
            if (completed == 0) publishNullTitle(bridge);
            stage.setTitle(null);
            choices.show();
            list.getSelectionModel().select(1);
            table.getSelectionModel().select(1);
        });
        update.play();
        PauseTransition close = new PauseTransition(Duration.millis(400));
        close.setOnFinished(event -> {
            stage.close();
            completed++;
            Platform.runLater(AccessKitNativeSmokeProbe::next);
        });
        close.play();
    }

    private static void publishNullTitle(AccessKitWindow bridge) {
        // Exercise the JNI guard independently of Java's title fallback.
        try {
            var handle = AccessKitWindow.class.getDeclaredField("handle");
            handle.setAccessible(true);
            Object entries = java.lang.reflect.Array.newInstance(Class.forName(AccessKitWindow.class.getName() + "$Entry"), 0);
            var publish = AccessKitWindow.class.getDeclaredMethod("publish", long.class, String.class,
                    entries.getClass(), long.class, boolean.class, double[].class);
            publish.setAccessible(true);
            publish.invoke(null, handle.getLong(bridge), null, entries, 1L, true,
                    new double[]{0, 0, 650, 700, 0, 0, 650, 700});
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }
}
