package org.esupportail.esupdssclient.view.ui;

import eu.europa.esig.dss.token.DSSPrivateKeyEntry;
import javafx.application.Platform;
import javafx.fxml.FXML;
import eu.europa.esig.dss.model.x509.CertificateToken;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.esupportail.esupdssclient.CancelledOperationException;
import org.esupportail.esupdssclient.api.PinStatus;
import org.esupportail.esupdssclient.dssclient.DssClientDocument;
import org.esupportail.esupdssclient.i18n.I18n;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/** Persistent signing surface; only this controller mutates its JavaFX controls. */
public class LocalSigningController {
    @FXML private BorderPane localSigningRoot;
    @FXML private Label origin;
    @FXML private Label count;
    @FXML private VBox documents;
    @FXML private ComboBox<CertificateToken> certificateSelect;
    @FXML private VBox secretArea;
    @FXML private PasswordField secret;
    @FXML private Label secretLabel;
    @FXML private Label pinStatus;
    @FXML private Label pinError;
    @FXML private Button sign;
    @FXML private Button cancel;
    @FXML private Label status;
    @FXML private Label completed;
    @FXML private Label deadline;
    @FXML private Label error;
    @FXML private ProgressBar progress;
    @FXML private StackPane interaction;
    private CompletableFuture<char[]> password;
    private char[] pendingPassword;
    private CompletableFuture<DSSPrivateKeyEntry> selection;
    private final CompletableFuture<Boolean> consent = new CompletableFuture<>();
    private boolean ended;
    private boolean authorized;
    private boolean secretProvided;
    private boolean combineUnlockAndConsent;
    private boolean signRequestedBeforeUnlock;
    private boolean singleCertificate;
    private boolean finalizing;
    private Runnable cancellation;

    @FXML public void initialize() {
        for (Label label : List.of(pinError, error, deadline, completed)) {
            label.visibleProperty().bind(label.textProperty().isNotEmpty());
            label.managedProperty().bind(label.visibleProperty());
        }
        progress.managedProperty().bind(progress.visibleProperty());
        updatePinStatus(null);
        secret.textProperty().addListener((observable, previous, value) -> {
            if (!ended && !secret.isDisabled() && secretArea.isVisible()) {
                sign.setDisable(value.isEmpty());
            }
        });
        secret.setOnAction(event -> sign.fire());
        sign.setOnAction(event -> {
            if (ended || sign.isDisabled()) { return; }
            if (password != null && !password.isDone()) {
                if (secret.getText().isEmpty()) { return; }
                char[] value = secret.getText().toCharArray();
                secret.clear();
                secret.setDisable(true);
                sign.setDisable(true);
                CompletableFuture<char[]> result = password;
                password = null;
                progress.setVisible(true);
                status.setText(I18n.text("signing.local.unlocking"));
                secretProvided = true;
                signRequestedBeforeUnlock = combineUnlockAndConsent;
                result.complete(value);
                return;
            }
            authorize();
        });
        cancel.setOnAction(event -> {
            cancelPending();
            if (cancellation != null) { cancellation.run(); }
        });
    }

    public void configureSigningMode(boolean combineUnlockAndConsent) {
        this.combineUnlockAndConsent = combineUnlockAndConsent;
    }

    private void authorize() {
        if (ended || authorized) { return; }
        clearPendingPassword();
        if (!secret.getText().isEmpty()) { pendingPassword = secret.getText().toCharArray(); }
        authorized = true;
        signRequestedBeforeUnlock = false;
        sign.setDisable(true);
        secretArea.setVisible(false);
        secretArea.setManaged(false);
        consent.complete(true);
        waiting("signing.local.preparing");
    }

    public void begin(List<List<DssClientDocument>> groups, String provenance, Runnable cancellation) {
        this.cancellation = cancellation;
        origin.setText(I18n.text("signing.origin", provenance));
        int documentCount = groups.stream().mapToInt(List::size).sum();
        count.setText(I18n.text("signing.documents.count", groups.size(), documentCount));
        if (documentCount == 1) {
            sign.setText(I18n.text("signing.local.sign.document"));
        } else {
            sign.setText(I18n.text("signing.local.sign"));
        }
        completed.setText(I18n.text("signing.local.computed", 0, groups.size()));
        for (int index = 0; index < groups.size(); index++) {
            Label heading = new Label(I18n.text("signing.documents.group", index + 1));
            heading.getStyleClass().add("local-signing-group");
            VBox group = new VBox(12);
            group.getStyleClass().add("wss-document-card");
            for (DssClientDocument document : groups.get(index)) {
                Label name = new Label(document.getName());
                name.setWrapText(true);
                name.getStyleClass().add("wss-document-name");
                String source = document.getSha256();
                StringBuilder presentation = new StringBuilder();
                for (int offset = 0; offset < source.length(); offset += 4) {
                    if (offset > 0) {
                        presentation.append(' ');
                    }
                    presentation.append(source, offset, Math.min(offset + 4, source.length()));
                }
                TextField fingerprint = new TextField(presentation.toString()) {
                    @Override public void copy() {
                        if (!getSelectedText().isEmpty()) {
                            javafx.scene.input.ClipboardContent content = new javafx.scene.input.ClipboardContent();
                            content.putString(getSelectedText().replace(" ", "").replace("\n", ""));
                            javafx.scene.input.Clipboard.getSystemClipboard().setContent(content);
                        }
                    }
                };
                fingerprint.setEditable(false);
                fingerprint.setMinWidth(0);
                javafx.scene.text.Text measurement = new javafx.scene.text.Text(presentation.toString());
                measurement.setFont(javafx.scene.text.Font.font("monospace", 12));
                fingerprint.styleProperty().bind(javafx.beans.binding.Bindings.createStringBinding(() -> {
                    double availableWidth = fingerprint.getWidth() - fingerprint.getInsets().getLeft()
                            - fingerprint.getInsets().getRight() - 2;
                    double fontSize = 12;
                    if (availableWidth > 0 && measurement.getLayoutBounds().getWidth() > availableWidth) {
                        fontSize *= availableWidth / measurement.getLayoutBounds().getWidth();
                    }
                    return "-fx-font-size: " + Double.toString(fontSize) + "px;";
                }, fingerprint.widthProperty(), fingerprint.insetsProperty()));
                fingerprint.getStyleClass().add("local-signing-fingerprint");
                Label label = new Label(I18n.text("signing.documents.sha256"));
                label.setLabelFor(fingerprint);
                Label groupLabel = new Label(heading.getText());
                groupLabel.getStyleClass().add("local-signing-group");
                groupLabel.setMinWidth(Region.USE_PREF_SIZE);
                Region spacer = new Region();
                HBox.setHgrow(spacer, Priority.ALWAYS);
                HBox documentHeader = new HBox(10, name, spacer, groupLabel);
                documentHeader.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
                name.setMinWidth(0);
                HBox.setHgrow(name, Priority.ALWAYS);
                VBox fingerprintPanel = new VBox(4, label, fingerprint);
                fingerprintPanel.getStyleClass().add("local-signing-fingerprint-panel");
                group.getChildren().addAll(documentHeader, fingerprintPanel);
            }
            documents.getChildren().add(group);
        }
        waiting("signing.local.detecting");
    }

    public char[] requestPassword(String prompt, String errorKey, PinStatus state) {
        CompletableFuture<char[]> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            if (ended) { result.completeExceptionally(new CancelledOperationException()); return; }
            if (pendingPassword != null && errorKey == null) {
                char[] value = pendingPassword;
                pendingPassword = null;
                secret.clear();
                secretProvided = true;
                result.complete(value);
                return;
            }
            clearPendingPassword();
            signRequestedBeforeUnlock = false;
            password = result;
            progress.setVisible(false);
            secretArea.setVisible(true);
            secretArea.setManaged(true);
            secret.setDisable(false);
            secret.clear();
            sign.setDisable(true);
            if (prompt != null) { secretLabel.setText(prompt); }
            pinError.setText("");
            if (errorKey != null) { pinError.setText(I18n.text(errorKey)); }
            updatePinStatus(state);
            status.setText(I18n.text("signing.local.unlock.required"));
            focusSecret();
        });
        return await(result);
    }

    public DSSPrivateKeyEntry selectKey(List<DSSPrivateKeyEntry> keys) {
        CompletableFuture<DSSPrivateKeyEntry> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            if (ended) { result.completeExceptionally(new CancelledOperationException()); return; }
            selection = result;
            pinError.setText("");
            secret.setDisable(true);
            certificateSelect.getItems().clear();
            for (DSSPrivateKeyEntry key : keys) {
                certificateSelect.getItems().add(key.getCertificate());
            }
            certificateSelect.setConverter(new javafx.util.StringConverter<CertificateToken>() {
                @Override public String toString(CertificateToken certificateToken) {
                    if (certificateToken == null) { return ""; }
                    String subject = eu.europa.esig.dss.spi.DSSASN1Utils.get(
                            certificateToken.getCertificate().getSubjectX500Principal()).get("2.5.4.3");
                    if (subject == null || subject.isBlank()) {
                        subject = certificateToken.getCertificate().getSubjectX500Principal().getName();
                    }
                    return subject + " — " + certificateToken.getSerialNumber();
                }
                @Override public CertificateToken fromString(String value) {
                    throw new UnsupportedOperationException();
                }
            });
            boolean multiple = keys.size() > 1;
            singleCertificate = keys.size() == 1;
            if (multiple) { signRequestedBeforeUnlock = false; }
            certificateSelect.setVisible(multiple);
            certificateSelect.setManaged(multiple);
            certificateSelect.setDisable(false);
            if (!multiple) {
                if (!keys.isEmpty()) {
                    result.complete(keys.get(0));
                }
                return;
            }
            javafx.beans.value.ChangeListener<Number> listener = new javafx.beans.value.ChangeListener<Number>() {
                @Override public void changed(javafx.beans.value.ObservableValue<? extends Number> observable,
                        Number previous, Number index) {
                    if (index.intValue() >= 0 && result.complete(keys.get(index.intValue()))) {
                        certificateSelect.setDisable(true);
                    }
                }
            };
            certificateSelect.getSelectionModel().selectedIndexProperty().addListener(listener);
            result.whenComplete((key, failure) -> Platform.runLater(() ->
                    certificateSelect.getSelectionModel().selectedIndexProperty().removeListener(listener)));
            status.setText(I18n.text("signing.local.choose"));
        });
        return await(result);
    }

    public boolean confirm() {
        Platform.runLater(() -> {
            if (ended) { consent.complete(false); return; }
            selection = null;
            if (combineUnlockAndConsent && singleCertificate && signRequestedBeforeUnlock && secretProvided) {
                authorize();
                return;
            }
            secret.clear();
            secret.setDisable(secretProvided);
            secretArea.setVisible(!secretProvided);
            secretArea.setManaged(!secretProvided);
            status.setText(I18n.text("signing.local.ready"));
            progress.setVisible(false);
            sign.setDisable(!secretProvided && secret.getText().isEmpty());
            if (secretProvided) { sign.requestFocus(); }
            else { focusSecret(); }
        });
        return await(consent);
    }

    private void focusSecret() {
        secret.requestFocus();
        Platform.runLater(() -> {
            if (!ended && secretArea.isVisible() && !secret.isDisabled()
                    && secret.getScene() != null && secret.getScene().getWindow() != null
                    && secret.getScene().getWindow().isShowing()) {
                secret.getScene().getWindow().requestFocus();
                secret.requestFocus();
            }
        });
    }

    public void updatePinStatus(PinStatus state) {
        if (ended || state == null && !pinStatus.getText().isEmpty()) { return; }
        pinStatus.setText(I18n.text("signing.pin.unavailable"));
        if (state != null && state.getRemaining() != null) {
            pinStatus.setText(I18n.text("signing.pin.remaining", state.getRemaining()));
        } else if (state != null && state.getState() != PinStatus.State.UNKNOWN) {
            pinStatus.setText(I18n.text("signing.pin." + state.getState().name().toLowerCase(java.util.Locale.ROOT)));
        }
        if (pinError.getText().isEmpty() && state != null && (Integer.valueOf(1).equals(state.getRemaining()) || state.getState() == PinStatus.State.FINAL_TRY)) {
            pinError.setText(I18n.text("signing.pin.last_warning"));
        }
    }

    public void waiting(String key) {
        if (ended) { return; }
        status.setText(I18n.text(key));
        finalizing = "signing.local.finalizing".equals(key);
        if (finalizing) { clearPendingPassword(); }
        cancel.setDisable(finalizing);
        cancel.setVisible(!finalizing);
        cancel.setManaged(!finalizing);
        sign.setVisible(!finalizing);
        sign.setManaged(!finalizing);
        if (finalizing) {
            secretArea.setVisible(false);
            secretArea.setManaged(false);
        }
        secret.clear();
        secret.setDisable(true);
        progress.setVisible(true);
        progress.setProgress(-1);
        sign.setDisable(true);
    }

    public void progress(int done, int total) {
        if (ended) { return; }
        progress.setVisible(true);
        completed.setText(I18n.text("signing.local.computed", done, total));
        if (total > 0) { progress.setProgress((double) done / total); }
    }

    public void deadline(long deadlineNanos) {
        deadline.setText("");
        deadline.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("urgent"), false);
        if (deadlineNanos != 0) {
            long seconds = Math.max(0, deadlineNanos - System.nanoTime() + 999_999_999L) / 1_000_000_000L;
            deadline.setText(I18n.text("signing.local.remaining", String.format(java.util.Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)));
            deadline.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("urgent"), seconds < 60);
            if (System.nanoTime() >= deadlineNanos) {
                clearPendingPassword();
                secret.clear();
                secret.setDisable(true);
                sign.setDisable(true);
            }
        }
    }

    public void outcome(String key, Runnable close) {
        cancelPending();
        if (error.getText().isEmpty() || !"signing.local.error".equals(key)) { error.setText(I18n.text(key)); }
        progress.setVisible(false);
        status.setText("");
        finalizing = false;
        cancel.setDisable(false);
        cancel.setVisible(true);
        cancel.setManaged(true);
        cancel.setText(I18n.text("button.close"));
        cancel.setOnAction(event -> close.run());
    }

    public boolean isFinalizing() { return finalizing; }

    public void showError(String key) {
        if (!ended) { error.setText(I18n.text(key)); }
    }

    public void showInteraction(Parent panel) { interaction.getChildren().setAll(panel); }

    public void cancelPending() {
        ended = true;
        signRequestedBeforeUnlock = false;
        clearPendingPassword();
        secret.clear();
        secret.setDisable(true);
        sign.setDisable(true);
        consent.complete(false);
        if (password != null) { password.completeExceptionally(new CancelledOperationException()); password = null; }
        if (selection != null) { selection.completeExceptionally(new CancelledOperationException()); selection = null; }
    }

    private void clearPendingPassword() {
        if (pendingPassword != null) {
            java.util.Arrays.fill(pendingPassword, '\0');
            pendingPassword = null;
        }
    }

    private static <T> T await(CompletableFuture<T> result) {
        try { return result.get(); }
        catch (InterruptedException exception) { Thread.currentThread().interrupt(); throw new CancelledOperationException(); }
        catch (ExecutionException exception) {
            if (exception.getCause() instanceof RuntimeException) { throw (RuntimeException) exception.getCause(); }
            throw new IllegalStateException(exception.getCause());
        }
    }
}
