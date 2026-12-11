package org.esupportail.esupdssclient.accessibility;

import javafx.application.Platform;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.esupportail.esupdssclient.UserPreferences;
import org.esupportail.esupdssclient.api.AppConfig;
import org.esupportail.esupdssclient.dssclient.*;
import org.esupportail.esupdssclient.dssclient.secret.SecretStore;

import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.prefs.Preferences;

/** Exercises real association dialogs; replaces only server transport with synthetic statuses/actions. */
public final class AssociationsAccessKitProbe {
    private static final String ONE = "https://signature.example.org";
    private static final String TWO = "https://test.example.org";

    public static void main(String[] args) throws Exception {
        Preferences node = Preferences.userRoot().node("esup-associations-accesskit-" + UUID.randomUUID());
        Map<String, String> values = new HashMap<>();
        SecretStore secrets = new SecretStore() {
            public void store(String id, String secret) { values.put(id, secret); }
            public Optional<String> retrieve(String id) { return Optional.ofNullable(values.get(id)); }
            public void delete(String id) { values.remove(id); }
        };
        UserPreferences preferences = new UserPreferences(node, secrets);
        preferences.addDssClientAssociation(new DssClientAssociation(ONE, "one", "synthetic-one", "wss://signature.example.org/dss-client/ws"));
        preferences.addDssClientAssociation(new DssClientAssociation(TWO, "two", "synthetic-two", "wss://test.example.org/dss-client/ws"));
        var listeners = new CopyOnWriteArrayList<Runnable>();
        var status = new java.util.concurrent.ConcurrentHashMap<String, DssClientConnectionManager.ConnectionStatus>();
        status.put("one", DssClientConnectionManager.ConnectionStatus.WAITING_APPROVAL);
        status.put("two", DssClientConnectionManager.ConnectionStatus.CONNECTED);
        DssClientConnectionManager manager = new DssClientConnectionManager(null, preferences, null) {
            public ConnectionStatus getStatus(String id) { return status.getOrDefault(id, ConnectionStatus.DISCONNECTED); }
            public void addListener(Runnable listener) { listeners.add(listener); }
            public void removeListener(Runnable listener) { listeners.remove(listener); }
            public void refreshConnections() {
                System.out.println("REFRESH_ACTION");
                listeners.forEach(Runnable::run);
            }
            public void revokeAssociation(DssClientAssociation association) {
                System.out.println("REVOKE_ACTION " + association.getDeviceId());
                status.put(association.getDeviceId(), ConnectionStatus.REVOCATION_FAILED);
                listeners.forEach(Runnable::run);
            }
            public void forgetAssociation(DssClientAssociation association) {
                System.out.println("FORGET_ACTION " + association.getDeviceId());
                preferences.removeDssClientAssociation(association.getDeviceId());
                listeners.forEach(Runnable::run);
            }
        };
        Platform.startup(() -> {
            System.out.println("JAVAFX_VERSION=" + Platform.class.getModule().getDescriptor().rawVersion().orElse("unnamed"));
            System.out.println("JAVAFX_REPORTED_RUNTIME_PROPERTY=" + System.getProperty("javafx.runtime.version"));
            Platform.setImplicitExit(false);
            new DssClientSetupDialog(preferences, new AppConfig(), manager).show();
        });
        System.out.println("REAL_ASSOCIATIONS_READY");
        try (Scanner commands = new Scanner(System.in)) {
            while (commands.hasNextLine()) {
                String command = commands.nextLine();
                if (command.equals("quit")) break;
                switch (command) {
                    case "revoking" -> { status.put("one", DssClientConnectionManager.ConnectionStatus.REVOKING); listeners.forEach(Runnable::run); }
                    case "waiting" -> { status.put("one", DssClientConnectionManager.ConnectionStatus.WAITING_APPROVAL); listeners.forEach(Runnable::run); }
                    case "empty" -> {
                        for (DssClientAssociation association : preferences.getDssClientAssociations()) preferences.removeDssClientAssociation(association.getDeviceId());
                        listeners.forEach(Runnable::run);
                    }
                    case "many" -> {
                        for (int i = 0; i < 8; i++) preferences.addDssClientAssociation(new DssClientAssociation(
                                "https://extra-" + i + ".example.org", "extra-" + i, "synthetic", "wss://extra-" + i + ".example.org/dss-client/ws"));
                        listeners.forEach(Runnable::run);
                    }
                    case "copy-test" -> Platform.runLater(() -> {
                        var text = new javafx.scene.input.ClipboardContent();
                        text.putString("synthetic-clipboard");
                        javafx.scene.input.Clipboard.getSystemClipboard().setContent(text);
                    });
                    case "clipboard" -> Platform.runLater(() -> System.out.println("COPIED_CODE=" + javafx.scene.input.Clipboard.getSystemClipboard().getString()));
                    case "approval" -> Platform.runLater(() -> {
                        var prompt = new DssClientPromptWindow();
                        Window.getWindows().stream().filter(Window::isShowing).findFirst().ifPresent(prompt::setOwner);
                        prompt.showApprovalCode("Association à autoriser", "Validation de la sonde", "123456", "Identifiant fictif");
                    });
                    case "reopen" -> new DssClientSetupDialog(preferences, new AppConfig(), manager).show();
                    case "screenshot" -> Platform.runLater(() -> {
                        try {
                            for (Window window : Window.getWindows()) if (window.isShowing() && window instanceof Stage stage) {
                                javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(stage.getScene().snapshot(null), null),
                                        "png", new java.io.File(System.getProperty("esup.probe.screenshot")));
                                break;
                            }
                        } catch (Exception error) { throw new RuntimeException(error); }
                    });
                    default -> throw new IllegalArgumentException(command);
                }
            }
        } finally {
            Platform.runLater(() -> {
                for (Window window : new ArrayList<>(Window.getWindows())) window.hide();
                var finished = new javafx.animation.PauseTransition(javafx.util.Duration.millis(250));
                finished.setOnFinished(event -> {
                    System.out.println("REMAINING_LISTENERS=" + listeners.size());
                    Platform.exit();
                });
                finished.play();
            });
            node.removeNode();
        }
    }
}
