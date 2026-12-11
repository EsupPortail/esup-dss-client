package org.esupportail.esupdssclient.accesskit;

import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.esupportail.esupdssclient.i18n.I18n;

/** Explicit three-control experiment; not a general JavaFX accessibility backend. No real accounts or network. */
public final class AccessKitAssociationsPrototype {
    private static AccessKitAssociationsPrototype instance;
    private final Button refresh = new Button(I18n.text("associations.refresh"));
    private final TextField url = new TextField("https://signature.example.org");
    private final ListView<String> associations = new ListView<>();
    private final Label instruction = new Label(I18n.text("association.pair.instruction"));
    private Stage stage;
    private boolean started;
    private int clicks;

    private static native void startBridge(String title, String button, String field, String list);
    private static native void publish(String value, int anchor, int caret, int selection, int focus, boolean active,
                                       double[] bounds, String buttonLabel);
    private static native void stopBridge();

    public static void main(String[] args) {
        System.load(System.getProperty("accesskit.prototype.library"));
        Platform.startup(() -> {
            instance = new AccessKitAssociationsPrototype();
            instance.show();
        });
    }

    private void show() {
        stage = new Stage();
        stage.setTitle(I18n.text("associations.title") + " — AccessKit");
        instruction.setLabelFor(url);
        instruction.setWrapText(true);
        associations.getItems().setAll("https://signature.example.org", "https://test.example.org");
        associations.getSelectionModel().select(0);
        associations.setPrefHeight(160);
        associations.setFixedCellSize(40);
        refresh.setOnAction(event -> {
            clicks++;
            refresh.setText(I18n.text("associations.refresh") + " (" + clicks + ")");
            System.out.println("BUTTON_ACTION count=" + clicks);
        });
        VBox root = new VBox(16, instruction, url, associations, refresh);
        root.setPadding(new Insets(24));
        root.setStyle("-fx-font-size: 18px;");
        stage.setScene(new Scene(root, 780, 400));
        stage.getScene().setOnKeyPressed(event -> {
            if (event.getCode() == javafx.scene.input.KeyCode.ESCAPE) stage.close();
        });
        stage.setMinWidth(640);
        stage.setMinHeight(360);
        stage.show();
        startBridge(stage.getTitle(), refresh.getText(), instruction.getText(), I18n.text("associations.title"));
        started = true;
        stage.getScene().focusOwnerProperty().addListener((o, a, b) -> snapshot());
        stage.focusedProperty().addListener((o, a, b) -> snapshot());
        url.textProperty().addListener((o, a, b) -> snapshot());
        url.anchorProperty().addListener((o, a, b) -> snapshot());
        url.caretPositionProperty().addListener((o, a, b) -> snapshot());
        associations.getSelectionModel().selectedIndexProperty().addListener((o, a, b) -> snapshot());
        refresh.textProperty().addListener((o, a, b) -> snapshot());
        root.layoutBoundsProperty().addListener((o, a, b) -> snapshot());
        stage.xProperty().addListener((o, a, b) -> snapshot());
        stage.yProperty().addListener((o, a, b) -> snapshot());
        stage.setOnHidden(event -> {
            started = false;
            stopBridge();
            Platform.exit();
        });
        url.requestFocus();
        snapshot();
        System.out.println("JAVAFX_VERSION=" + System.getProperty("javafx.runtime.version"));
        System.out.println("ACCESSKIT_PROTOTYPE_READY");
        String screenshot = System.getProperty("accesskit.prototype.screenshot");
        if (screenshot != null) Platform.runLater(() -> {
            try {
                javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(stage.getScene().snapshot(null), null),
                        "png", new java.io.File(screenshot));
            } catch (java.io.IOException error) { throw new RuntimeException(error); }
        });
    }

    private void snapshot() {
        if (!started) return;
        double[] bounds = new double[20];
        bounds[0] = stage.getX(); bounds[1] = stage.getY();
        bounds[2] = stage.getX() + stage.getWidth(); bounds[3] = stage.getY() + stage.getHeight();
        Bounds inner = stage.getScene().getRoot().localToScreen(stage.getScene().getRoot().getBoundsInLocal());
        if (inner == null) return;
        bounds[4] = inner.getMinX(); bounds[5] = inner.getMinY();
        bounds[6] = inner.getMaxX(); bounds[7] = inner.getMaxY();
        Node[] nodes = {refresh, url, associations};
        for (int i = 0; i < nodes.length; i++) {
            Bounds box = nodes[i].localToScreen(nodes[i].getBoundsInLocal());
            if (box == null) return;
            bounds[8 + i * 4] = box.getMinX() - inner.getMinX();
            bounds[9 + i * 4] = box.getMinY() - inner.getMinY();
            bounds[10 + i * 4] = bounds[8 + i * 4] + box.getWidth();
            bounds[11 + i * 4] = bounds[9 + i * 4] + box.getHeight();
        }
        Node focus = stage.getScene().getFocusOwner();
        int focusId = focus == refresh ? 2 : focus == url ? 3 : focus == associations
                ? 6 + Math.max(0, associations.getSelectionModel().getSelectedIndex()) : 1;
        publish(url.getText(), url.getText().codePointCount(0, Math.min(url.getAnchor(), url.getLength())),
                url.getText().codePointCount(0, Math.min(url.getCaretPosition(), url.getLength())), associations.getSelectionModel().getSelectedIndex(),
                focusId, stage.isFocused(), bounds, refresh.getText());
    }

    private static int utf16Index(String text, int characterIndex) {
        return text.offsetByCodePoints(0, Math.max(0, Math.min(characterIndex, text.codePointCount(0, text.length()))));
    }

    /** Called on AccessKit worker threads; all JavaFX reads and mutations are marshalled to the FX thread. */
    private static void dispatch(String action, long target, String value, int anchor, int caret) {
        Platform.runLater(() -> {
            if (instance == null || !instance.started) return;
            var app = instance;
            System.out.println("ACCESSKIT_ACTION " + action + " target=" + target);
            if ("focus".equals(action)) {
                if (target == 2) app.refresh.requestFocus();
                else if (target == 3 || target == 5) app.url.requestFocus();
                else if (target >= 4) {
                    app.associations.requestFocus();
                    if (target >= 6 && target <= 7) app.associations.getSelectionModel().select((int) target - 6);
                }
            } else if ("click".equals(action)) {
                if (target == 2) app.refresh.fire();
                else if (target == 6 || target == 7) app.associations.getSelectionModel().select((int) target - 6);
            } else if (target == 3 || target == 5) {
                if ("setValue".equals(action)) app.url.setText(value);
                else if ("replace".equals(action)) app.url.replaceSelection(value);
                else if ("selection".equals(action)) app.url.selectRange(utf16Index(app.url.getText(), anchor), utf16Index(app.url.getText(), caret));
            }
            app.snapshot();
        });
    }
}
