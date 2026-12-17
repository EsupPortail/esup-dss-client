package org.esupportail.esupdssclient.dssclient;

import org.esupportail.esupdssclient.i18n.I18n;
import org.esupportail.esupdssclient.accessibility.AccessKitWindow;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.stage.Window;
import javafx.stage.WindowEvent;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import org.esupportail.esupdssclient.UserPreferences;
import org.esupportail.esupdssclient.StageCentering;
import org.esupportail.esupdssclient.api.AppConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

public class DssClientSetupDialog {
	private static final Logger logger = LoggerFactory.getLogger(DssClientSetupDialog.class);

	private static boolean showing;
    private static final ButtonType CLOSE = new ButtonType(I18n.text("button.close"), ButtonBar.ButtonData.CANCEL_CLOSE);
    private static final ButtonType CANCEL = new ButtonType(I18n.text("button.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE);
    private static final ButtonType OK = new ButtonType(I18n.text("button.ok"), ButtonBar.ButtonData.OK_DONE);

	private final UserPreferences preferences;
	private final AppConfig appConfig;
	private final DssClientConnectionManager connectionManager;
	private final DssClientPromptWindow promptWindow = new DssClientPromptWindow();

	public DssClientSetupDialog(UserPreferences preferences, AppConfig appConfig,
			DssClientConnectionManager connectionManager) {
		this.preferences = preferences;
		this.appConfig = appConfig;
		this.connectionManager = connectionManager;
	}

	public void show() {
		Platform.runLater(() -> {
			if (showing) {
				return;
			}
			showing = true;
			showAssociationsDialog();
		});
	}

	private void showAssociationsDialog() {
		Dialog<ButtonType> dialog = new Dialog<>();
		dialog.setTitle("Esup-DSS-Client");
		dialog.setHeaderText(I18n.text("associations.title"));
		dialog.setGraphic(null);
		dialog.getDialogPane().getButtonTypes().add(CLOSE);
		fixDialogSize(dialog);
		applyButtonStyles(dialog.getDialogPane());
		dialog.getDialogPane().lookupButton(CLOSE).getStyleClass().add("btn-secondary");

		Label introduction = new Label(I18n.text("associations.introduction"));
		introduction.setWrapText(true);
		VBox associationRows = new VBox(10);
		ScrollPane associationList = new ScrollPane(associationRows);
		associationList.setFitToWidth(true);
        associationList.setAccessibleText(I18n.text("associations.title"));
        associationList.setFocusTraversable(false);
		associationList.setPrefViewportHeight(440);
		associationList.setMaxHeight(600);
		associationList.setStyle("-fx-background-color: transparent; -fx-background: transparent;");
		Button addAssociation = new Button(I18n.text("associations.add"));
		addAssociation.getStyleClass().add("btn-primary");
        addAssociation.setId("association-add");
        associationRows.getProperties().put("focusFallback", addAssociation);
        addAssociation.setAccessibleHelp(I18n.text("associations.steps"));
		Button refreshAssociations = new Button(I18n.text("associations.refresh"));
		refreshAssociations.getStyleClass().add("btn-secondary");
		java.util.concurrent.atomic.AtomicBoolean refreshing = new java.util.concurrent.atomic.AtomicBoolean();
        refreshAssociations.setOnAction(event -> {
            if (!refreshing.compareAndSet(false, true)) return;
            refreshAssociations.setText(I18n.text("associations.refreshing"));
			CompletableFuture.runAsync(connectionManager::refreshConnections).whenComplete((ignored, error) -> {
				if (error != null) {
					logger.warn("Unable to refresh DSS client associations", error);
				}
				Platform.runLater(() -> {
                    refreshing.set(false);
                    refreshAssociations.setText(I18n.text("associations.refresh"));
                });
			});
		});
		FlowPane associationActions = new FlowPane(10, 10, addAssociation, refreshAssociations);
		associationActions.setAlignment(Pos.CENTER_LEFT);

		VBox content = new VBox(14, introduction, associationList, associationActions);
		content.setPadding(new Insets(4));
		dialog.getDialogPane().setContent(content);

		Runnable refresh = () -> Platform.runLater(() -> refreshAssociationRows(associationRows));
		connectionManager.addListener(refresh);
		addAssociation.setOnAction(event -> showPairingDialog(dialog.getDialogPane().getScene().getWindow()));
		dialog.setOnShown(event -> {
            promptWindow.setOwner(dialog.getDialogPane().getScene().getWindow());
            AccessKitWindow.attach(dialog.getDialogPane().getScene().getWindow());
			refreshAssociationRows(associationRows);
            addAssociation.requestFocus();
			Platform.runLater(() -> StageCentering.positionOnRightmostScreenRightThird(
                    dialog.getDialogPane().getScene().getWindow()));
		});

		try {
			dialog.showAndWait();
		} finally {
			connectionManager.removeListener(refresh);
			showing = false;
		}
	}

	private void refreshAssociationRows(VBox associationRows) {
		// Connection notifications can repeat. Do not remove the focused control unnecessarily.
        java.util.List<DssClientAssociation> associations = preferences.getDssClientAssociations();
        java.util.List<String> snapshot = associations.stream()
                .map(a -> a.getDeviceId() + "|" + a.getAssociatedUrl() + "|" + connectionManager.getStatus(a.getDeviceId()))
                .toList();
        if (snapshot.equals(associationRows.getProperties().get("snapshot"))) {
            return;
        }
        associationRows.getProperties().put("snapshot", snapshot);
        Node focused = associationRows.getScene() == null ? null : associationRows.getScene().getFocusOwner();
        boolean restoreFocus = isDescendant(focused, associationRows);
        String focusedId = focused == null ? null : focused.getId();
        associationRows.getChildren().clear();
		if (associations.isEmpty()) {
			Label welcome = new Label(I18n.text("associations.welcome"));
            welcome.setWrapText(true);
			welcome.getStyleClass().add("ui-heading");
			Label explanation = new Label(I18n.text("associations.empty"));
			explanation.setWrapText(true);
			explanation.getStyleClass().add("wss-secondary");
			Label steps = new Label(I18n.text("associations.steps"));
			steps.setWrapText(true);
			steps.setStyle("-fx-text-fill: #343a40; -fx-font-size: 11.5pt;");
			VBox onboarding = new VBox(14, welcome, explanation, steps);
			onboarding.setPadding(new Insets(18));
			onboarding.getStyleClass().addAll("wss-document-card", "ui-card");
			associationRows.getChildren().add(onboarding);
            if (restoreFocus) {
                ((Node) associationRows.getProperties().get("focusFallback")).requestFocus();
            }
			return;
		}

		for (DssClientAssociation association : associations) {
			TextField url = new TextField(association.getAssociatedUrl());
			url.setEditable(false);
            url.setId("association-url-" + association.getDeviceId());
			url.setMaxWidth(Double.MAX_VALUE);
			url.getStyleClass().add("ui-url");
			url.setOnMouseClicked(event -> url.selectAll());
			DssClientConnectionManager.ConnectionStatus connectionStatus = connectionManager.getStatus(association.getDeviceId());
			url.setAccessibleText(I18n.text("association.url", association.getAssociatedUrl(), connectionStatus.getLabel()));
            url.setAccessibleHelp(statusHelp(connectionStatus));
            Label statusIndicator = new Label("●");
			statusIndicator.setStyle("-fx-text-fill: " + statusColor(connectionStatus) + "; -fx-font-size: 13pt;");
			Label status = new Label(connectionStatus.getLabel());
            status.setId("association-status-" + association.getDeviceId());
            AccessKitWindow.liveStatus(status);
			status.setStyle("-fx-text-fill: #343a40; -fx-font-weight: bold;");
			HBox statusLine = new HBox(6, statusIndicator, status);
			statusLine.setAlignment(Pos.CENTER_LEFT);
			Label statusHelp = new Label(statusHelp(connectionStatus));
			statusHelp.setWrapText(true);
			statusHelp.setStyle("-fx-text-fill: #6c757d; -fx-font-size: 9.25pt;");
			VBox description = new VBox(5, url, statusLine, statusHelp);
			if (connectionStatus == DssClientConnectionManager.ConnectionStatus.WAITING_APPROVAL) {
				Label approvalCodeLabel = new Label(I18n.text("association.code"));
				TextField approvalCode = new TextField(
						DssClientApprovalCode.calculate(association.getDeviceId(), association.getSecret()));
				approvalCode.setEditable(false);
                approvalCode.setId("association-code-" + association.getDeviceId());
                approvalCodeLabel.setLabelFor(approvalCode);
				approvalCode.setAlignment(Pos.CENTER);
				approvalCode.setPrefColumnCount(6);
				approvalCode.setMaxWidth(220);
				approvalCode.getStyleClass().add("ui-code");
				approvalCode.setOnMouseClicked(event -> approvalCode.selectAll());
				description.getChildren().addAll(approvalCodeLabel, approvalCode);
			}

			Button dissociate = new Button(I18n.text("association.dissociate"));
			dissociate.getStyleClass().add("btn-danger");
            dissociate.setId("association-dissociate-" + association.getDeviceId());
            dissociate.setAccessibleText(I18n.text("association.dissociate.accessible", association.getAssociatedUrl()));
			dissociate.setDisable(connectionStatus == DssClientConnectionManager.ConnectionStatus.REVOKING);
			dissociate.setOnAction(event -> confirmDissociation(association, dissociate.getScene().getWindow()));
			if (connectionStatus == DssClientConnectionManager.ConnectionStatus.REVOCATION_FAILED) {
				Button forget = new Button(I18n.text("association.forget"));
				forget.getStyleClass().add("btn-secondary");
				forget.setWrapText(true);
                forget.setId("association-forget-" + association.getDeviceId());
                forget.setAccessibleText(I18n.text("association.forget.accessible", association.getAssociatedUrl()));
				forget.setOnAction(event -> confirmForgetAssociation(association, forget.getScene().getWindow()));
				description.getChildren().add(forget);
			}

			VBox row = new VBox(12, description, dissociate);
			row.setAlignment(Pos.CENTER_LEFT);
			row.setPadding(new Insets(10));
			row.getStyleClass().addAll("wss-document-card", "ui-card");
			associationRows.getChildren().add(row);
        }
        if (restoreFocus) {
            Node replacement = findById(associationRows, focusedId);
            if (replacement == null || replacement.isDisabled()) {
                replacement = (Node) associationRows.getProperties().get("focusFallback");
            }
            replacement.requestFocus();
        }
    }

    private static boolean isDescendant(Node node, Parent parent) {
        for (Node current = node; current != null; current = current.getParent()) {
            if (current == parent) return true;
        }
        return false;
    }

    private static Node findById(Node node, String id) {
        if (id == null) return null;
        if (id.equals(node.getId())) return node;
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                Node found = findById(child, id);
                if (found != null) return found;
            }
        }
        return null;
    }

	private void confirmDissociation(DssClientAssociation association, javafx.stage.Window owner) {
		ButtonType dissociate = new ButtonType(I18n.text("association.dissociate"), ButtonBar.ButtonData.OK_DONE);
		Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION,
				I18n.text("association.dissociate.message", association.getAssociatedUrl()),
				dissociate, CANCEL);
		confirmation.initOwner(owner);
        confirmation.setOnShown(event -> {
            AccessKitWindow.attach(confirmation.getDialogPane().getScene().getWindow());
            Platform.runLater(() -> StageCentering.positionOnRightmostScreenRightThird(
                    confirmation.getDialogPane().getScene().getWindow()));
        });
        confirmation.setTitle("Esup-DSS-Client");
		confirmation.setHeaderText(I18n.text("association.dissociate.title"));
		confirmation.setGraphic(null);
		applyButtonStyles(confirmation.getDialogPane());
		confirmation.getDialogPane().lookupButton(dissociate).getStyleClass().add("btn-danger");
		confirmation.getDialogPane().lookupButton(CANCEL).getStyleClass().add("btn-secondary");
		if (confirmation.showAndWait().filter(dissociate::equals).isPresent()) {
			connectionManager.revokeAssociation(association);
		}
	}

	private void confirmForgetAssociation(DssClientAssociation association, javafx.stage.Window owner) {
		ButtonType forget = new ButtonType(I18n.text("association.forget.action"), ButtonBar.ButtonData.OK_DONE);
		Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION,
				I18n.text("association.forget.message", association.getAssociatedUrl()),
				forget, CANCEL);
		confirmation.initOwner(owner);
        confirmation.setOnShown(event -> {
            AccessKitWindow.attach(confirmation.getDialogPane().getScene().getWindow());
            Platform.runLater(() -> StageCentering.positionOnRightmostScreenRightThird(
                    confirmation.getDialogPane().getScene().getWindow()));
        });
        confirmation.setTitle("Esup-DSS-Client");
		confirmation.setHeaderText(I18n.text("association.forget.title"));
		confirmation.setGraphic(null);
		applyButtonStyles(confirmation.getDialogPane());
		confirmation.getDialogPane().lookupButton(forget).getStyleClass().add("btn-danger");
		confirmation.getDialogPane().lookupButton(CANCEL).getStyleClass().add("btn-secondary");
		if (confirmation.showAndWait().filter(forget::equals).isPresent()) {
			connectionManager.forgetAssociation(association);
		}
	}

	private String statusColor(DssClientConnectionManager.ConnectionStatus status) {
		return switch (status) {
		case CONNECTED -> "#198754";
		case WAITING_APPROVAL -> "#d39e00";
		case CONNECTING, REVOKING -> "#0d6efd";
		case DISCONNECTED, REVOCATION_FAILED, WEBSOCKET_CONFIGURATION_ERROR, WEBSOCKET_REFUSED -> "#dc3545";
		};
	}

	private String statusHelp(DssClientConnectionManager.ConnectionStatus status) {
		return switch (status) {
		case CONNECTED -> I18n.text("association.status.connected.help");
		case WAITING_APPROVAL -> I18n.text("association.status.waiting_approval.help");
		case CONNECTING -> I18n.text("association.status.connecting.help");
		case DISCONNECTED -> I18n.text("association.status.disconnected.help");
		case WEBSOCKET_CONFIGURATION_ERROR, WEBSOCKET_REFUSED -> status.getHelp();
		case REVOKING -> I18n.text("association.status.revoking.help");
		case REVOCATION_FAILED -> I18n.text("association.status.revocation_failed.help");
		};
	}

	private void showPairingDialog(javafx.stage.Window owner) {
		Dialog<String> dialog = new Dialog<>();
        dialog.initOwner(owner);
		dialog.setTitle("Esup-DSS-Client");
		dialog.setHeaderText(I18n.text("association.pair.title"));
		dialog.setGraphic(null);
		dialog.getDialogPane().getButtonTypes().addAll(OK, CANCEL);
		fixDialogSize(dialog);

		Label instruction = new Label(
				I18n.text("association.pair.instruction"));
		instruction.setWrapText(true);
		TextField pairingUrlField = new TextField();
		instruction.setLabelFor(pairingUrlField);
        pairingUrlField.setPromptText("https://signature.exemple.fr/dss-client/pair?code=...");
		pairingUrlField.setMaxWidth(Double.MAX_VALUE);
		pairingUrlField.setPrefHeight(58);
		pairingUrlField.getStyleClass().add("ui-url");
		VBox pairingContent = new VBox(22, instruction, pairingUrlField);
		pairingContent.setPadding(new Insets(12, 4, 4, 4));
		dialog.getDialogPane().setContent(pairingContent);
		applyButtonStyles(dialog.getDialogPane());
		dialog.getDialogPane().lookupButton(OK).getStyleClass().add("btn-primary");
		dialog.getDialogPane().lookupButton(CANCEL).getStyleClass().add("btn-secondary");
		dialog.setResultConverter(button -> button == OK ? pairingUrlField.getText() : null);
		dialog.setOnShown(event -> {
            AccessKitWindow.attach(dialog.getDialogPane().getScene().getWindow());
			Platform.runLater(() -> StageCentering.positionOnRightmostScreenRightThird(
                    dialog.getDialogPane().getScene().getWindow()));
			pairingUrlField.requestFocus();
		});
		Optional<String> pairingUrl = dialog.showAndWait().filter(text -> !text.isBlank());
		pairingUrl.ifPresent(this::pair);
	}

	private void fixDialogSize(Dialog<?> dialog) {
		dialog.setResizable(true);
		javafx.geometry.Rectangle2D bounds = StageCentering.rightmostScreenVisualBounds();
		dialog.getDialogPane().setPrefSize(bounds.getWidth() / 3, bounds.getHeight());
        Window window = dialog.getDialogPane().getScene().getWindow();
        window.addEventHandler(WindowEvent.WINDOW_SHOWING,
                event -> StageCentering.positionOnRightmostScreenRightThird(window));
        window.addEventHandler(WindowEvent.WINDOW_SHOWN,
                event -> StageCentering.positionOnRightmostScreenRightThird(window));
		dialog.getDialogPane().setMinSize(0, 0);
	}

	private void pair(String pairingUrl) {
		CompletableFuture.runAsync(() -> {
			try {
				DssClientPairingService pairingService = new DssClientPairingService(preferences,
						appConfig.getApplicationVersion());
				DssClientPairingService.PairingResponse response = pairingService.pair(pairingUrl);
				String warning = pairingUrl.trim().toLowerCase().startsWith("http://")
						? I18n.text("association.http.warning")
						: "";
				DssClientPromptWindow approvalWindow = new DssClientPromptWindow();
				Platform.runLater(() -> {
					approvalWindow.showApprovalCode(I18n.text("association.approval.title"),
							I18n.text("association.approval.message"),
							response.getApprovalCode(), I18n.text("association.device", response.getDeviceId()) + warning);
					connectionManager.watchApprovalWindow(response.getDeviceId(), approvalWindow);
				});
				connectionManager.refreshConnections();
			} catch (Exception e) {
				promptWindow.showInformation(I18n.text("association.failure.title"), e.getMessage());
			}
		});
	}

	private void applyButtonStyles(javafx.scene.control.DialogPane dialogPane) {
		dialogPane.getStylesheets().add(getClass().getResource("/styles/esupdssclient.css").toExternalForm());
	}
}
