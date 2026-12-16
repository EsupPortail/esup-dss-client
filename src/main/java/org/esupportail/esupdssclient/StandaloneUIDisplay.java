/**
 * © Nowina Solutions, 2015-2016
 *
 * Concédée sous licence EUPL, version 1.1 ou – dès leur approbation par la Commission européenne - versions ultérieures de l’EUPL (la «Licence»).
 * Vous ne pouvez utiliser la présente œuvre que conformément à la Licence.
 * Vous pouvez obtenir une copie de la Licence à l’adresse suivante:
 *
 * http://ec.europa.eu/idabc/eupl5
 *
 * Sauf obligation légale ou contractuelle écrite, le logiciel distribué sous la Licence est distribué «en l’état»,
 * SANS GARANTIES OU CONDITIONS QUELLES QU’ELLES SOIENT, expresses ou implicites.
 * Consultez la Licence pour les autorisations et les restrictions linguistiques spécifiques relevant de la Licence.
 */
package org.esupportail.esupdssclient;

import org.esupportail.esupdssclient.api.PinStatus;
import org.esupportail.esupdssclient.accessibility.AccessKitWindow;
import eu.europa.esig.dss.token.PasswordInputCallback;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.event.EventHandler;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import org.esupportail.esupdssclient.dssclient.DssClientDocument;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;
import org.esupportail.esupdssclient.api.EsupDSSClientPasswordInputCallback;
import org.esupportail.esupdssclient.api.MessageDisplayCallback;
import org.esupportail.esupdssclient.api.flow.BasicOperationStatus;
import org.esupportail.esupdssclient.api.flow.OperationFactory;
import org.esupportail.esupdssclient.api.flow.OperationResult;
import org.esupportail.esupdssclient.flow.StageHelper;
import org.esupportail.esupdssclient.view.core.ExtensionFilter;
import org.esupportail.esupdssclient.view.core.NonBlockingUIOperation;
import org.esupportail.esupdssclient.view.core.UIDisplay;
import org.esupportail.esupdssclient.view.core.UIOperation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import org.esupportail.esupdssclient.i18n.I18n;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Implementation of {@link UIDisplay} used for standalone mode.
 *
 * @author Jean Lepropre (jean.lepropre@nowina.lu)
 */
public class StandaloneUIDisplay implements UIDisplay {

	private static final Logger logger = LoggerFactory.getLogger(StandaloneUIDisplay.class.getName());

	private Stage blockingStage;
	private Stage nonBlockingStage;
	private BorderPane blockingContainer;
	private BorderPane nonBlockingContainer;
	private UIOperation<?> currentBlockingOperation;
	private OperationFactory operationFactory;
	private volatile boolean dssClientSigningSessionActive;
	private volatile DssClientSigningStep dssClientSigningStep;
	
	public StandaloneUIDisplay() {
        AccessKitWindow.install();
		this.blockingContainer = new BorderPane();
		this.nonBlockingContainer = new BorderPane();
		this.blockingStage = createStage(true, null, blockingContainer);
		this.nonBlockingStage = createStage(false, null, nonBlockingContainer);
	}

	private final ThreadLocal<java.util.function.BooleanSupplier> dssClientCancellation = new ThreadLocal<>();

	public void setDssClientCancellation(java.util.function.BooleanSupplier cancellation) {
		if (cancellation == null) {
			dssClientCancellation.remove();
		} else {
			dssClientCancellation.set(cancellation);
		}
	}

	private final ThreadLocal<Runnable> dssClientPasswordRequested = new ThreadLocal<>();

	@Override
	public Runnable getDssClientPasswordRequested() {
		return dssClientPasswordRequested.get();
	}

	@Override
	public void setDssClientPasswordRequested(Runnable passwordRequested) {
		if (passwordRequested == null) {
			dssClientPasswordRequested.remove();
		} else {
			dssClientPasswordRequested.set(passwordRequested);
		}
	}

	private void display(Parent panel, boolean blockingOperation) {
		java.util.function.BooleanSupplier cancellation = dssClientCancellation.get();
		logger.info("Display " + panel + " in display " + this + " from Thread " + Thread.currentThread().getName());
		Platform.runLater(() -> {
			if (cancellation != null && cancellation.getAsBoolean()) {
				return;
			}
			boolean useBlockingWindow = blockingOperation || dssClientSigningSessionActive;
			Stage stage = useBlockingWindow ? blockingStage : nonBlockingStage;
			BorderPane container = useBlockingWindow ? blockingContainer : nonBlockingContainer;
			logger.info("Display " + panel + " in display " + this + " from Thread " + Thread.currentThread().getName());
			logger.info("Loading ui " + panel + " in Stage " + stage);
			if (dssClientSigningSessionActive) {
				if (panel instanceof javafx.scene.layout.Region) {
					((javafx.scene.layout.Region) panel).setPrefHeight(javafx.scene.layout.Region.USE_COMPUTED_SIZE);
				}
				configureDssClientPrimaryAction(panel);
				if (panel instanceof BorderPane borderPane && "product-selection".equals(panel.getId())) {
					borderPane.setTop(null);
				}
			}
			container.setCenter(panel);
			stage.setTitle(StageHelper.getInstance().getTitle());
			configureDefaultCloseRequest(stage, useBlockingWindow);
			if (!dssClientSigningSessionActive) {
				stage.sizeToScene();
			}
			stage.show();
			if (!dssClientSigningSessionActive) {
				StageCentering.ensureVisible(stage);
			}
			stage.toFront();
			StageHelper.getInstance().setTitle("", null);
		});
	}

	private Stage createStage(final boolean blockingStage, String title, BorderPane container) {
		final Stage newStage = new Stage();
		newStage.setTitle(title);
		newStage.setAlwaysOnTop(true);
		Scene scene = new Scene(container);
		scene.getStylesheets().add(this.getClass().getResource("/styles/esupdssclient.css").toString());
		newStage.setScene(scene);
		configureDefaultCloseRequest(newStage, blockingStage);
		newStage.setOnShown(new EventHandler<WindowEvent>() {
			@Override
			public void handle(WindowEvent event) {
				if (!(blockingStage && dssClientSigningSessionActive)) {
					StageCentering.centerOnPointerScreen(newStage);
				}
			}
		});
		return newStage;
	}

	private void configureDefaultCloseRequest(Stage stage, boolean blockingStage) {
		stage.setOnCloseRequest((e) -> {
			logger.info("Closing stage " + stage + " from " + Thread.currentThread().getName());
			stage.hide();
			e.consume();

			if (blockingStage && (currentBlockingOperation != null)) {
				currentBlockingOperation.signalUserCancel();
			}
		});
	}

	@Override
	public void close(final boolean blockingOperation) {
		if (dssClientSigningSessionActive) {
			logger.info("Keep DSS client signing window open while its session is active");
			return;
		}
		Platform.runLater(() -> {
			Stage oldStage = (blockingOperation) ? blockingStage : nonBlockingStage;
			logger.info("Hide stage " + oldStage);
			oldStage.hide();
		});
	}

	public <T> void displayAndWaitUIOperation(final UIOperation<T> operation) {
		display(operation.getRoot(), true);
		waitForUser(operation);
	}

	/**
	 * Starts a WSS signing session. All subsequent DSS UI operations reuse the
	 * blocking stage until {@link #finishDssClientSigningSession()} is called.
	 */
	private volatile long dssClientDeadlineNanos;
	private javafx.animation.Timeline dssClientTimeline;
	private CountDownLatch dssClientConfirmationLatch;

	public void setDssClientDeadline(long deadlineNanos) {
		dssClientDeadlineNanos = deadlineNanos;
		Platform.runLater(() -> {
			if (dssClientTimeline != null) {
				dssClientTimeline.stop();
			}
			dssClientTimeline = new javafx.animation.Timeline(new javafx.animation.KeyFrame(
					javafx.util.Duration.millis(200), event -> {
				if (dssClientSigningSessionActive && dssClientSigningStep != null) {
					updateDssClientCountdown();
					if (System.nanoTime() >= dssClientDeadlineNanos && blockingContainer.getCenter() != null) {
						blockingContainer.getCenter().setDisable(true);
					}
				}
			}));
			dssClientTimeline.setCycleCount(javafx.animation.Animation.INDEFINITE);
			dssClientTimeline.play();
		});
	}

	public void clearDssClientDeadline() {
		dssClientDeadlineNanos = 0;
		Platform.runLater(() -> {
			if (dssClientTimeline != null) {
				dssClientTimeline.stop();
			}
			if (dssClientSigningSessionActive && dssClientSigningStep != null) {
				blockingContainer.setTop(createDssClientStepper(dssClientSigningStep));
			}
		});
	}

	public void startDssClientSigningSession() {
		dssClientSigningSessionActive = true;
		Platform.runLater(() -> {
			dssClientCompleted = 0;
			dssClientTotal = 0;
			pinStatus = null;
			dssClientPinFailure = false;
			dssClientWaiting = false;
			blockingStage.setResizable(true);
			StageCentering.positionOnRightmostScreenRightThird(blockingStage);
			blockingContainer.getStyleClass().add("wss-window");
		});
		setDssClientSigningStep(DssClientSigningStep.CONFIRMATION);
	}

	public void setDssClientSigningStep(DssClientSigningStep step) {
		dssClientSigningStep = step;
		if (!dssClientSigningSessionActive) {
			return;
		}
		Platform.runLater(() -> {
			if (dssClientSigningSessionActive) {
				blockingContainer.setTop(createDssClientStepper(dssClientSigningStep));
			}
		});
	}

	public void finishDssClientSigningSession() {
		clearDssClientDeadline();
		dssClientSigningSessionActive = false;
		dssClientSigningStep = null;
		Platform.runLater(() -> {
			if (dssClientConfirmationLatch != null) {
				dssClientConfirmationLatch.countDown();
				dssClientConfirmationLatch = null;
			}
			if (currentBlockingOperation != null) {
				currentBlockingOperation.signalUserCancel();
			}
			blockingContainer.getStyleClass().remove("wss-window");
			blockingContainer.setTop(null);
			blockingContainer.setCenter(null);
			blockingStage.hide();
			blockingStage.setResizable(true);
		});
	}

	private Label dssClientCountdown;
	private int dssClientCompleted;
	private int dssClientTotal;
	private PinStatus pinStatus;
	private boolean dssClientPinFailure;
	private boolean dssClientWaiting;

	public void updateDssClientSignatureProgress(int completed, int total) {
		Platform.runLater(() -> {
			dssClientCompleted = completed;
			dssClientTotal = total;
			refreshDssClientHeader();
		});
	}

	private void refreshDssClientHeader() {
		if (dssClientSigningSessionActive && dssClientSigningStep != null) {
			blockingContainer.setTop(createDssClientStepper(dssClientSigningStep));
		}
	}

	private void updateDssClientCountdown() {
		if (dssClientCountdown == null) {
			return;
		}
		dssClientCountdown.setVisible(dssClientDeadlineNanos != 0);
		dssClientCountdown.setManaged(dssClientDeadlineNanos != 0);
		long remaining = Math.max(0, dssClientDeadlineNanos - System.nanoTime());
		long seconds = (remaining + 999_999_999L) / 1_000_000_000L;
		dssClientCountdown.setText(I18n.text("signing.remaining", seconds));
	}

	private VBox createDssClientStepper(DssClientSigningStep currentStep) {
		HBox stepper = new HBox(8);
		stepper.setPadding(new Insets(12, 18, 8, 18));
		stepper.setAlignment(Pos.CENTER_LEFT);
		List<String> steps = List.of(I18n.text("signing.step.review"), I18n.text("signing.step.certificate"), I18n.text("signing.step.signature"));
		for (int index = 0; index < steps.size(); index++) {
			Label number = new Label(Integer.toString(index + 1));
			number.getStyleClass().add("wss-step-number");
			Label label = new Label(steps.get(index).replaceFirst("^\\d+\\.\\s*", ""));
			HBox item = new HBox(6, number, label);
			item.setAlignment(Pos.CENTER_LEFT);
			item.getStyleClass().add("wss-step");
			if (index + 1 == currentStep.getOrder()) {
				item.getStyleClass().add("wss-step-active");
			}
			stepper.getChildren().add(item);
		}
		dssClientCountdown = new Label();
		dssClientCountdown.setId("wss-countdown");
		dssClientCountdown.getStyleClass().add("wss-secondary");
		updateDssClientCountdown();
		Label completed = new Label(I18n.text("signing.completed", dssClientCompleted, dssClientTotal));
		completed.setId("signing-completed");
		String instructionKey = "signing.instruction.review";
		if (currentStep == DssClientSigningStep.CERTIFICATE) {
			instructionKey = "signing.instruction.certificate";
		} else if (currentStep == DssClientSigningStep.SIGNATURE) {
			instructionKey = "signing.instruction.secret";
			if (dssClientWaiting) {
				instructionKey = "signing.instruction.wait";
			}
		}
		Label instruction = new Label(I18n.text(instructionKey));
		instruction.setId("signing-instruction");
		instruction.setWrapText(true);
		instruction.setMaxWidth(Double.MAX_VALUE);
		instruction.setStyle("-fx-font-weight: bold;");
		Label pin = new Label();
		pin.setId("signing-pin-status");
		pin.setWrapText(true);
		if (currentStep == DssClientSigningStep.SIGNATURE) {
			if (pinStatus == null) {
				pin.setText(I18n.text("signing.pin.pending"));
			} else {
				pin.setText(I18n.text("signing.pin.unavailable"));
			}
		}
		if (pinStatus != null && pinStatus.getRemaining() != null) {
			pin.setText(I18n.text("signing.pin.remaining", pinStatus.getRemaining()));
		} else if (pinStatus != null && pinStatus.getState() != PinStatus.State.UNKNOWN) {
			pin.setText(I18n.text("signing.pin." + pinStatus.getState().name().toLowerCase(java.util.Locale.ROOT)));
		}
		pin.setVisible(!pin.getText().isEmpty());
		pin.setManaged(pin.isVisible());
		if (dssClientPinFailure || pinStatus != null && (Integer.valueOf(1).equals(pinStatus.getRemaining())
				|| pinStatus.getState() != PinStatus.State.UNKNOWN)) {
			pin.setStyle("-fx-text-fill: #b42318;");
		}
		VBox header = new VBox(8, stepper, dssClientCountdown, completed, instruction, pin);
		header.setPadding(new Insets(0, 14, 8, 14));
		return header;
	}

	private void configureDssClientPrimaryAction(Parent panel) {
		if (!(panel instanceof BorderPane borderPane) || borderPane.getBottom() == null) {
			return;
		}
		Button primaryAction = findPrimaryAction(borderPane.getBottom());
		if (primaryAction == null) {
			return;
		}
		primaryAction.setText(dssClientSigningStep.getButtonLabel());
		primaryAction.getStyleClass().removeAll("btn-default", "btn-secondary", "btn-primary", "btn-danger", "btn-info");
		if (!primaryAction.getStyleClass().contains("btn-success")) {
			primaryAction.getStyleClass().add("btn-success");
		}
		if (primaryAction.getParent() instanceof HBox actions) {
			actions.setAlignment(Pos.CENTER_RIGHT);
			installDssClientProgressFeedback(primaryAction, actions);
		}
	}

	private void installDssClientProgressFeedback(Button primaryAction, HBox actions) {
		AtomicBoolean processing = new AtomicBoolean(false);
		ProgressIndicator progress = new ProgressIndicator();
		progress.getStyleClass().add("dss-client-progress");
		progress.setPrefSize(20, 20);
		progress.setMinSize(20, 20);
		progress.setMaxSize(20, 20);
		progress.setVisible(false);
		progress.setAccessibleText(I18n.text("signing.processing"));
		int buttonIndex = actions.getChildren().indexOf(primaryAction);
		if (buttonIndex >= 0) {
			actions.getChildren().add(buttonIndex, progress);
		}
		primaryAction.addEventFilter(ActionEvent.ACTION, event -> {
			if (dssClientDeadlineNanos != 0 && System.nanoTime() >= dssClientDeadlineNanos
					|| !processing.compareAndSet(false, true)) {
				event.consume();
				return;
			}
			if (!primaryAction.disableProperty().isBound()) {
				primaryAction.setDisable(true);
			}
			progress.setVisible(true);
		});
	}

	private Button findPrimaryAction(Node node) {
		if (node instanceof Button button && isDssClientPrimaryAction(button.getId())) {
			return button;
		}
		if (node instanceof Parent parent) {
			for (Node child : parent.getChildrenUnmodifiable()) {
				Button button = findPrimaryAction(child);
				if (button != null) {
					return button;
				}
			}
		}
		return null;
	}

	private boolean isDssClientPrimaryAction(String buttonId) {
		return "select".equals(buttonId) || "ok".equals(buttonId) || "store".equals(buttonId);
	}

	private <T> void waitForUser(UIOperation<T> operation) {
		try {
			logger.info("Wait on Thread " + Thread.currentThread().getName());
			currentBlockingOperation = operation;
			java.util.function.BooleanSupplier cancellation = dssClientCancellation.get();
			if (cancellation != null && cancellation.getAsBoolean()) {
				operation.signalUserCancel();
			}
			operation.waitEnd();
			currentBlockingOperation = null;
		} catch (InterruptedException e) {
			throw new RuntimeException(e);
		}
	}

	private final class FlowPasswordCallback implements EsupDSSClientPasswordInputCallback {
		
		private String passwordPrompt;
		private volatile String pinErrorKey;
		
		public FlowPasswordCallback() {
			this.passwordPrompt = null;
		}
		
		@Override
		public void setPinStatus(PinStatus status) {
			Platform.runLater(() -> {
				pinStatus = status;
				if (Integer.valueOf(1).equals(status.getRemaining()) || status.getState() == PinStatus.State.FINAL_TRY) {
					if (pinErrorKey == null) {
						pinErrorKey = "signing.pin.last_warning";
					}
					Node errorNode = blockingContainer.lookup("#pin-error");
					if (errorNode instanceof Label error) {
						error.setText(I18n.text(pinErrorKey));
						error.setVisible(true);
						error.setManaged(true);
					}
				}
				refreshDssClientHeader();
			});
		}

		@Override
		public void resetPinError() {
			pinErrorKey = null;
		}

		@Override
		public boolean retryPin(PinStatus status) {
			pinErrorKey = "signing.pin.incorrect";
			if (Integer.valueOf(1).equals(status.getRemaining()) || status.getState() == PinStatus.State.FINAL_TRY) {
				pinErrorKey = "signing.pin.incorrect.last";
			}
			Platform.runLater(() -> {
				dssClientPinFailure = true;
				refreshDssClientHeader();
			});
			return true;
		}

		@Override
		public char[] getPassword() {
			logger.info("Request password");
			Runnable passwordRequested = dssClientPasswordRequested.get();
			if (passwordRequested != null) {
				passwordRequested.run();
			}
			Platform.runLater(() -> {
				if (dssClientSigningSessionActive) {
					dssClientSigningStep = DssClientSigningStep.SIGNATURE;
				}
				dssClientWaiting = false;
				refreshDssClientHeader();
			});
			@SuppressWarnings("unchecked")
			final OperationResult<Object> passwordResult = StandaloneUIDisplay.this.operationFactory.getOperation(
					UIOperation.class, "/fxml/password-input.fxml", passwordPrompt, EsupDSSClientLauncher.getConfig().getApplicationName(), pinErrorKey).perform();
			if(passwordResult.getStatus().equals(BasicOperationStatus.SUCCESS)) {
				Platform.runLater(() -> {
					dssClientWaiting = true;
					refreshDssClientHeader();
				});
				return (char[]) passwordResult.getResult();
			} else if(passwordResult.getStatus().equals(BasicOperationStatus.USER_CANCEL)) {
				throw new CancelledOperationException();
			} else if(passwordResult.getStatus().equals(BasicOperationStatus.EXCEPTION)) {
				final Exception e = passwordResult.getException();
				if(e instanceof RuntimeException) {
					// Throw exception as is
					throw (RuntimeException) e;
				} else {
					// Wrap in a runtime exception
					throw new EsupDSSClientException(e);
				}
			} else {
				throw new IllegalArgumentException("Not managed operation status: " + passwordResult.getStatus().getCode());
			}
		}

		@Override
		public void setPasswordPrompt(String passwordPrompt) {
			this.passwordPrompt = passwordPrompt;
		}
	}

	@Override
	public PasswordInputCallback getPasswordInputCallback() {
		return new FlowPasswordCallback();
	}
	
	private final class FlowMessageDisplayCallback implements MessageDisplayCallback {
		@Override
		public void display(Message message) {
			if(Message.INPUT_PINPAD.equals(message)) {
				StandaloneUIDisplay.this.operationFactory.getOperation(
						NonBlockingUIOperation.class, "/fxml/message-no-button.fxml",
						"message.display.callback." + message.name().toLowerCase().replace('_', '.'),
						EsupDSSClientLauncher.getConfig().getApplicationName()).perform();
			} else {
				StandaloneUIDisplay.this.operationFactory.getOperation(
					NonBlockingUIOperation.class, "/fxml/message.fxml",
					"message.display.callback." + message.name().toLowerCase().replace('_', '.'),
					EsupDSSClientLauncher.getConfig().getApplicationName()).perform();
			}
		}

		@Override
		public void dispose() {
			StandaloneUIDisplay.this.close(false);
		}
	}
	
	@Override
	public MessageDisplayCallback getMessageDisplayCallback() {
		return new FlowMessageDisplayCallback();
	}

	@Override
	public File displayFileChooser(ExtensionFilter... extensionFilters) {
		final FileChooser fileChooser = new FileChooser();
		fileChooser.setTitle(I18n.bundle("bundles/api").getString("fileChooser.title.openResourceFile"));
		fileChooser.getExtensionFilters().addAll(toJavaFXExtensionFilters(extensionFilters));
		return fileChooser.showOpenDialog(blockingStage);
	}

	public boolean confirmDssClientSignature(List<List<DssClientDocument>> documents, String origin) throws InterruptedException {
		CountDownLatch latch = new CountDownLatch(1);
		AtomicBoolean accepted = new AtomicBoolean(false);
		AtomicBoolean completed = new AtomicBoolean(false);
		Platform.runLater(() -> {
			if (!dssClientSigningSessionActive) {
				latch.countDown();
				return;
			}
			dssClientConfirmationLatch = latch;
			BorderPane root = new BorderPane();
			root.setMinWidth(420);
			VBox content = new VBox(12);
			content.setPadding(new Insets(18));

			dssClientTotal = documents.size();
			refreshDssClientHeader();
			int fileCount = documents.stream().mapToInt(List::size).sum();
			Label count = new Label(I18n.text("signing.documents.count", documents.size(), fileCount));
			count.setId("signing-document-count");
			VBox documentList = new VBox(10);
			documentList.setId("signing-documents");
			for (int index = 0; index < documents.size(); index++) {
				VBox groupList = new VBox(8);
				Label groupTitle = new Label(I18n.text("signing.documents.group", index + 1));
				groupList.getStyleClass().add("wss-document-card");
				groupList.getChildren().add(groupTitle);
				for (DssClientDocument document : documents.get(index)) {
					Label name = new Label(document.getName());
					name.setWrapText(true);
					name.getStyleClass().add("wss-document-name");
					TextField fingerprint = new TextField(document.getSha256());
					fingerprint.setEditable(false);
					fingerprint.setStyle("-fx-font-family: monospace;");
					fingerprint.setPrefColumnCount(64);
					Label fingerprintLabel = new Label(I18n.text("signing.documents.sha256"));
					fingerprintLabel.setLabelFor(fingerprint);
					fingerprint.setAccessibleText(document.getName() + " — " + fingerprintLabel.getText());
					groupList.getChildren().add(new VBox(4, name, fingerprintLabel, fingerprint));
				}
				documentList.getChildren().add(groupList);
			}
			ScrollPane documentScroll = new ScrollPane(documentList);
			documentScroll.setId("signing-document-scroll");
			documentScroll.setFitToWidth(true);
			documentScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
			documentScroll.setMinHeight(0);
			documentScroll.setMaxHeight(360);
			documentScroll.setPrefViewportHeight(Math.min(360, 110 * fileCount + 40 * documents.size()));
			VBox.setVgrow(documentScroll, javafx.scene.layout.Priority.ALWAYS);
			Label provenance = new Label(I18n.text("signing.origin", origin == null ? "esup-signature" : origin));
			provenance.setWrapText(true);

			Button cancel = new Button(I18n.text("button.cancel"));
			Button confirm = new Button(DssClientSigningStep.CONFIRMATION.getButtonLabel());
			confirm.setId("signing-confirm");
			cancel.setId("signing-cancel");
			cancel.getStyleClass().add("btn-secondary");
			confirm.getStyleClass().add("btn-success");
			cancel.setCancelButton(true);
			confirm.setDefaultButton(true);
			cancel.setOnAction(event -> finishDssClientConfirmation(false, accepted, completed, latch));
			confirm.setOnAction(event -> finishDssClientConfirmation(true, accepted, completed, latch));

			HBox actions = new HBox(10, cancel, confirm);
			actions.getStyleClass().add("btn-container");
			actions.setAlignment(Pos.CENTER_RIGHT);
			installDssClientProgressFeedback(confirm, actions);
			content.getChildren().addAll(provenance, count, documentScroll);
			root.setCenter(content);
			root.setBottom(actions);

			blockingContainer.setCenter(root);
			blockingStage.setTitle("Esup-DSS-Client");
			blockingStage.setOnCloseRequest(event -> {
				event.consume();
				finishDssClientConfirmation(false, accepted, completed, latch);
			});
			if (!dssClientSigningSessionActive) {
				blockingStage.sizeToScene();
			}
			blockingStage.show();
			blockingStage.toFront();
		});
		latch.await();
		return accepted.get();
	}

	private void finishDssClientConfirmation(boolean value, AtomicBoolean accepted, AtomicBoolean completed, CountDownLatch latch) {
		if (completed.compareAndSet(false, true)) {
			accepted.set(value);
			latch.countDown();
		}
	}

	public enum DssClientSigningStep {
		CERTIFICATE(2, "button.next"),
		CONFIRMATION(1, "button.next"),
		SIGNATURE(3, "button.finish");

		private final int order;
		private final String buttonLabel;

		DssClientSigningStep(int order, String buttonLabel) {
			this.order = order;
			this.buttonLabel = buttonLabel;
		}

		public int getOrder() {
			return order;
		}

		public String getButtonLabel() {
			return I18n.text(buttonLabel);
		}
	}
	
	private FileChooser.ExtensionFilter[] toJavaFXExtensionFilters(ExtensionFilter... extensionFilters) {
		final FileChooser.ExtensionFilter[] result = new FileChooser.ExtensionFilter[extensionFilters.length];
		int i = 0;
		for(final ExtensionFilter extensionFilter : extensionFilters) {
			result[i++] = new FileChooser.ExtensionFilter(extensionFilter.getDescription(), extensionFilter.getExtensions());
		}
		return result;
	}
	
	public void setOperationFactory(final OperationFactory operationFactory) {
		this.operationFactory = operationFactory;
	}

	@Override
	public void display(NonBlockingUIOperation operation) {
		display(operation.getRoot(), false);
	}
}
