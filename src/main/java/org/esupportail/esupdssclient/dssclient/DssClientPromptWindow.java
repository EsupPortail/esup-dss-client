package org.esupportail.esupdssclient.dssclient;

import org.esupportail.esupdssclient.i18n.I18n;
import org.esupportail.esupdssclient.accessibility.AccessKitWindow;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.esupportail.esupdssclient.StageCentering;

public class DssClientPromptWindow {

	private Stage stage;
	private Runnable onApprovalHidden;
	private boolean approvalCodeVisible;
    private javafx.stage.Window owner;

    public void setOwner(javafx.stage.Window owner) {
        this.owner = owner;
    }

	public void showInformation(String title, String message) {
		Platform.runLater(() -> {
			ensureStage();
			VBox root = baseRoot(title);
			Label messageLabel = new Label(message);
			messageLabel.setWrapText(true);
			Button close = new Button(I18n.text("button.close"));
			close.getStyleClass().add("btn-secondary");
			close.setDefaultButton(true);
            close.setCancelButton(true);
			close.setOnAction(event -> stage.hide());
			stage.setOnCloseRequest(event -> {
				stage.hide();
				event.consume();
			});
			HBox actions = actions(close);
			root.getChildren().addAll(messageLabel, actions);
			refresh(root, title);
		});
	}

	public void setOnApprovalHidden(Runnable onApprovalHidden) {
		this.onApprovalHidden = onApprovalHidden;
	}

	public void closeApprovalCode() {
		Platform.runLater(() -> {
			if (approvalCodeVisible && stage != null) {
				stage.hide();
			}
		});
	}

	public void showApprovalCode(String title, String message, String code, String details) {
		Platform.runLater(() -> {
			ensureStage();
			approvalCodeVisible = true;
			stage.setOnHidden(event -> {
				approvalCodeVisible = false;
				stage = null;
				Runnable callback = onApprovalHidden;
				onApprovalHidden = null;
				if (callback != null) {
					callback.run();
				}
			});
			VBox root = baseRoot(title);
			Label messageLabel = new Label(message);
			messageLabel.setWrapText(true);
			Label codeLabel = new Label(I18n.text("association.code"));
			TextField codeField = approvalCodeField(code);
            codeLabel.setLabelFor(codeField);
			Button copy = new Button(I18n.text("association.code.copy"));
			copy.getStyleClass().add("btn-primary");
			copy.setOnAction(event -> copyToClipboard(code));
			Label detailsLabel = new Label(details);
			detailsLabel.setWrapText(true);
			Button close = new Button(I18n.text("button.close"));
			close.getStyleClass().add("btn-secondary");
			close.setDefaultButton(true);
            close.setCancelButton(true);
			close.setOnAction(event -> stage.hide());
			stage.setOnCloseRequest(event -> {
				stage.hide();
				event.consume();
			});
			HBox codeRow = new HBox(10, codeField, copy);
			codeRow.setAlignment(Pos.CENTER_LEFT);
			root.getChildren().addAll(messageLabel, codeLabel, codeRow, detailsLabel, actions(close));
			refresh(root, title);
			codeField.requestFocus();
			codeField.selectAll();
		});
	}

	private TextField approvalCodeField(String code) {
		TextField codeField = new TextField(code);
		codeField.setEditable(false);
		codeField.setAlignment(Pos.CENTER);
		codeField.setPrefColumnCount(6);
		codeField.setMaxWidth(220);
		codeField.getStyleClass().add("ui-code");
		codeField.setOnMouseClicked(event -> codeField.selectAll());
		return codeField;
	}

	private void copyToClipboard(String value) {
		ClipboardContent content = new ClipboardContent();
		content.putString(value);
		Clipboard.getSystemClipboard().setContent(content);
	}

	private void ensureStage() {
		if (stage == null) {
			stage = new Stage();
            if (owner != null) stage.initOwner(owner);
			stage.setTitle("Esup-DSS-Client");
			stage.setAlwaysOnTop(true);
			stage.setOnShown(event -> StageCentering.positionOnRightmostScreenRightThird(stage));
		}
	}

	private VBox baseRoot(String header) {
		VBox root = new VBox(12);
		root.setPadding(new Insets(18));
		root.setMinWidth(420);
		Label headerLabel = new Label(header);
		headerLabel.getStyleClass().add("ui-heading");
		headerLabel.setWrapText(true);
		root.getChildren().add(headerLabel);
		return root;
	}

	private HBox actions(Button... buttons) {
		HBox actions = new HBox(10, buttons);
		actions.getStyleClass().add("btn-container");
		return actions;
	}

	private void refresh(VBox root, String title) {
		Scene scene = stage.getScene();
		if (scene == null) {
			scene = new Scene(root);
			scene.getStylesheets().add(getClass().getResource("/styles/esupdssclient.css").toExternalForm());
			stage.setScene(scene);
		} else {
			scene.setRoot(root);
		}
		stage.setTitle("Esup-DSS-Client");
		StageCentering.positionOnRightmostScreenRightThird(stage);
		stage.show();
        AccessKitWindow.attach(stage);
		StageCentering.positionOnRightmostScreenRightThird(stage);
		stage.toFront();
	}
}
