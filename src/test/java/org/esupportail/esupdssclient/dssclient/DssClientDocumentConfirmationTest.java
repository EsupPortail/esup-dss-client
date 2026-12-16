package org.esupportail.esupdssclient.dssclient;

import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.esupportail.esupdssclient.StandaloneUIDisplay;
import org.esupportail.esupdssclient.i18n.I18n;
import org.junit.BeforeClass;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class DssClientDocumentConfirmationTest {

	@BeforeClass
	public static void startToolkit() throws Exception {
		DssClientAccessibilityTest.startToolkit();
	}

    @Test
    public void reopeningSigningWindowResetsPreviousPositionAndDimensions() throws Exception {
        AtomicReference<StandaloneUIDisplay> display = new AtomicReference<>();
        AtomicReference<Stage> window = new AtomicReference<>();
        onFx(() -> {
            StandaloneUIDisplay uiDisplay = new StandaloneUIDisplay();
            display.set(uiDisplay);
            Field field = StandaloneUIDisplay.class.getDeclaredField("blockingStage");
            field.setAccessible(true);
            window.set((Stage) field.get(uiDisplay));
            uiDisplay.startDssClientSigningSession();
        });
        try {
            onFx(() -> {
                Stage stage = window.get();
                stage.show();
                stage.hide();
                stage.setX(25);
                stage.setY(35);
                stage.setWidth(600);
                stage.setHeight(400);
                stage.show();
                javafx.geometry.Rectangle2D bounds = javafx.stage.Screen.getScreens().stream()
                        .max(java.util.Comparator.comparingDouble(screen -> screen.getBounds().getMaxX()))
                        .get().getVisualBounds();
                assertEquals(bounds.getWidth() / 3, stage.getWidth(), 2);
                assertEquals(bounds.getHeight(), stage.getHeight(), 2);
                assertEquals(bounds.getMaxX(), stage.getX() + stage.getWidth(), 2);
                assertEquals(bounds.getMinY(), stage.getY(), 2);
            });
        } finally {
            onFx(() -> display.get().finishDssClientSigningSession());
        }
    }

	@Test
	public void confirmationShowsOrderedSelectableFingerprintsAndCanBeCancelled() throws Exception {
		AtomicReference<StandaloneUIDisplay> display = new AtomicReference<>();
		AtomicReference<Stage> stage = new AtomicReference<>();
		onFx(() -> {
			StandaloneUIDisplay uiDisplay = new StandaloneUIDisplay();
			display.set(uiDisplay);
			Field field = StandaloneUIDisplay.class.getDeclaredField("blockingStage");
			field.setAccessible(true);
			stage.set((Stage) field.get(uiDisplay));
			uiDisplay.startDssClientSigningSession();
			uiDisplay.setDssClientDeadline(System.nanoTime() + TimeUnit.SECONDS.toNanos(300));
		});
		CompletableFuture<Boolean> result = new CompletableFuture<>();
		Thread confirmation = new Thread(() -> {
			try {
				result.complete(display.get().confirmDssClientSignature(List.of(List.of(
						new DssClientDocument("convention.pdf", "a".repeat(64)),
						new DssClientDocument("annexe.pdf", "b".repeat(64))),
						List.of(new DssClientDocument("other.pdf", "c".repeat(64)))), "https://signature.example.org"));
			} catch (Throwable error) {
				result.completeExceptionally(error);
			}
		}, "document-confirmation-test");
		confirmation.setDaemon(true);
		confirmation.start();
		try {
			AtomicBoolean shown = new AtomicBoolean();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (!shown.get() && System.nanoTime() < deadline) {
				onFx(() -> shown.set(stage.get().getScene().lookup("#signing-documents") != null));
				if (!shown.get()) {
					Thread.sleep(20);
				}
			}
			assertTrue("Confirmation did not open", shown.get());
			onFx(() -> {
				stage.get().getScene().getRoot().applyCss();
				stage.get().getScene().getRoot().layout();
				Label count = (Label) stage.get().getScene().lookup("#signing-document-count");
				assertEquals(I18n.text("signing.documents.count", 2, 3), count.getText());
				assertEquals(I18n.text("signing.completed", 0, 2),
						((Label) stage.get().getScene().lookup("#signing-completed")).getText());
				Label instruction = (Label) stage.get().getScene().lookup("#signing-instruction");
				assertEquals(I18n.text("signing.instruction.review"), instruction.getText());
				assertTrue(instruction.isWrapText());
				VBox list = (VBox) stage.get().getScene().lookup("#signing-documents");
				assertEquals(2, list.getChildren().size());
				for (int index = 0; index < 2; index++) {
					VBox group = (VBox) list.getChildren().get(0);
					VBox row = (VBox) group.getChildren().get(index + 1);
					Label name = (Label) row.getChildren().get(0);
					Label label = (Label) row.getChildren().get(1);
					TextField fingerprint = (TextField) row.getChildren().get(2);
					if (index == 0) {
						assertEquals("convention.pdf", name.getText());
						assertEquals("a".repeat(64), fingerprint.getText());
					} else {
						assertEquals("annexe.pdf", name.getText());
						assertEquals("b".repeat(64), fingerprint.getText());
					}
					assertFalse(fingerprint.isEditable());
					assertSame(fingerprint, label.getLabelFor());
					fingerprint.selectAll();
					assertEquals(fingerprint.getText(), fingerprint.getSelectedText());
				}
				VBox secondGroup = (VBox) list.getChildren().get(1);
				assertEquals(I18n.text("signing.documents.group", 2), ((Label) secondGroup.getChildren().get(0)).getText());
				VBox thirdFile = (VBox) secondGroup.getChildren().get(1);
				assertEquals("other.pdf", ((Label) thirdFile.getChildren().get(0)).getText());
				assertEquals("c".repeat(64), ((TextField) thirdFile.getChildren().get(2)).getText());
				snapshot(stage.get(), "review");
			});
			display.get().setDssClientSigningStep(StandaloneUIDisplay.DssClientSigningStep.CERTIFICATE);
			onFx(() -> assertEquals(I18n.text("signing.completed", 0, 2),
					((Label) stage.get().getScene().lookup("#signing-completed")).getText()));
			display.get().updateDssClientSignatureProgress(1, 2);
			display.get().setDssClientSigningStep(StandaloneUIDisplay.DssClientSigningStep.SIGNATURE);
			onFx(() -> {
				Label pending = (Label) stage.get().getScene().lookup("#signing-pin-status");
				assertEquals(I18n.text("signing.pin.pending"), pending.getText());
				assertTrue(pending.isVisible());
				assertTrue(pending.isManaged());
			});
			org.esupportail.esupdssclient.api.EsupDSSClientPasswordInputCallback callback =
					(org.esupportail.esupdssclient.api.EsupDSSClientPasswordInputCallback) display.get().getPasswordInputCallback();
			callback.setPinStatus(new org.esupportail.esupdssclient.api.PinStatus(3,
					org.esupportail.esupdssclient.api.PinStatus.State.UNKNOWN));
			onFx(() -> {
				assertEquals(I18n.text("signing.completed", 1, 2),
						((Label) stage.get().getScene().lookup("#signing-completed")).getText());
				assertEquals(I18n.text("signing.pin.remaining", 3),
						((Label) stage.get().getScene().lookup("#signing-pin-status")).getText());
			});
			assertTrue(callback.retryPin(new org.esupportail.esupdssclient.api.PinStatus(3,
					org.esupportail.esupdssclient.api.PinStatus.State.UNKNOWN)));
			onFx(() -> assertTrue(((Label) stage.get().getScene().lookup("#signing-pin-status"))
					.getStyle().contains("#b42318")));
			callback.setPinStatus(new org.esupportail.esupdssclient.api.PinStatus(null,
					org.esupportail.esupdssclient.api.PinStatus.State.FINAL_TRY));
			onFx(() -> assertEquals(I18n.text("signing.pin.final_try"),
					((Label) stage.get().getScene().lookup("#signing-pin-status")).getText()));
			callback.setPinStatus(new org.esupportail.esupdssclient.api.PinStatus(null,
					org.esupportail.esupdssclient.api.PinStatus.State.UNKNOWN));
			onFx(() -> {
				Label pinStatus = (Label) stage.get().getScene().lookup("#signing-pin-status");
				assertEquals(I18n.text("signing.pin.unavailable"), pinStatus.getText());
				assertTrue(pinStatus.isVisible());
				assertTrue(pinStatus.isManaged());
			});
			Thread.sleep(450);
			onFx(() -> {
				TextField fingerprint = (TextField) stage.get().getScene().getRoot().lookupAll(".text-field").iterator().next();
				assertEquals(64, fingerprint.getSelectedText().length());
				((Button) stage.get().getScene().lookup("#signing-cancel")).fire();
			});
			assertFalse(result.get(5, TimeUnit.SECONDS));
		} finally {
			onFx(() -> {
				Button cancel = (Button) stage.get().getScene().lookup("#signing-cancel");
				if (cancel != null) {
					cancel.fire();
				}
				display.get().finishDssClientSigningSession();
			});
			confirmation.interrupt();
		}
	}

	@Test
	public void largeSignatureListScrollsWithoutGrowingWindow() throws Exception {
		AtomicReference<StandaloneUIDisplay> display = new AtomicReference<>();
		AtomicReference<Stage> stage = new AtomicReference<>();
		onFx(() -> {
			StandaloneUIDisplay uiDisplay = new StandaloneUIDisplay();
			display.set(uiDisplay);
			Field field = StandaloneUIDisplay.class.getDeclaredField("blockingStage");
			field.setAccessible(true);
			stage.set((Stage) field.get(uiDisplay));
			uiDisplay.startDssClientSigningSession();
		});
		AtomicReference<Double> windowHeight = new AtomicReference<>();
		AtomicReference<Double> windowWidth = new AtomicReference<>();
		onFx(() -> {
			windowHeight.set(stage.get().getHeight());
			windowWidth.set(stage.get().getWidth());
		});
		List<List<DssClientDocument>> documents = java.util.Collections.nCopies(100,
				List.of(new DssClientDocument("document.pdf", "a".repeat(64))));
		CompletableFuture<Boolean> result = CompletableFuture.supplyAsync(() -> {
			try {
				return display.get().confirmDssClientSignature(documents, "https://signature.example.org");
			} catch (InterruptedException error) {
				throw new RuntimeException(error);
			}
		});
		try {
			AtomicBoolean shown = new AtomicBoolean();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
			while (!shown.get() && System.nanoTime() < deadline) {
				onFx(() -> shown.set(stage.get().getScene().lookup("#signing-document-scroll") != null));
				if (!shown.get()) {
					Thread.sleep(20);
				}
			}
			assertTrue(shown.get());
			onFx(() -> {
				stage.get().getScene().getRoot().applyCss();
				stage.get().getScene().getRoot().layout();
				javafx.scene.control.ScrollPane scroll = (javafx.scene.control.ScrollPane) stage.get().getScene().lookup("#signing-document-scroll");
				assertTrue(scroll.getHeight() <= 360);
				assertTrue(scroll.getViewportBounds().getHeight() > 0);
				assertTrue(scroll.getContent().getLayoutBounds().getHeight() > scroll.getViewportBounds().getHeight());
				scroll.setVvalue(1);
				assertEquals(1, scroll.getVvalue(), 0.001);
				assertEquals(windowHeight.get(), stage.get().getHeight(), 1);
				assertEquals(windowWidth.get(), stage.get().getWidth(), 1);
				Button confirm = (Button) stage.get().getScene().lookup("#signing-confirm");
				assertTrue(confirm.localToScene(confirm.getBoundsInLocal()).getMaxY() <= stage.get().getScene().getHeight());
				((Button) stage.get().getScene().lookup("#signing-cancel")).fire();
			});
			assertFalse(result.get(5, TimeUnit.SECONDS));
		} finally {
			onFx(() -> display.get().finishDssClientSigningSession());
		}
	}

	@Test
	public void documentTranslationsExistInEverySupportedLanguage() {
		for (Locale locale : List.of(Locale.ENGLISH, Locale.FRENCH, Locale.forLanguageTag("es"))) {
			ResourceBundle bundle = ResourceBundle.getBundle("bundles/api", locale);
			for (String key : List.of("count", "sha256", "explanation", "invalid", "group")) {
				assertFalse(bundle.getString("signing.documents." + key).isBlank());
			}
		}
	}

	private void snapshot(Stage stage, String name) throws Exception {
		stage.getScene().getRoot().applyCss();
		stage.getScene().getRoot().layout();
		java.nio.file.Path directory = java.nio.file.Path.of("target", "wss-captures");
		java.nio.file.Files.createDirectories(directory);
		javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(
				stage.getScene().snapshot(null), null), "png", directory.resolve(name + ".png").toFile());
	}

	@Test
	public void capturesCertificateAndPinViews() throws Exception {
		CompletableFuture<Void> captured = new CompletableFuture<>();
		onFx(() -> {
			StandaloneUIDisplay display = new StandaloneUIDisplay();
			display.startDssClientSigningSession();
			display.setDssClientDeadline(System.nanoTime() + TimeUnit.SECONDS.toNanos(280));
			Field field = StandaloneUIDisplay.class.getDeclaredField("blockingStage");
			field.setAccessible(true);
			Stage stage = (Stage) field.get(display);
			java.lang.reflect.Method show = StandaloneUIDisplay.class.getDeclaredMethod("display", javafx.scene.Parent.class, boolean.class);
			show.setAccessible(true);
			javafx.fxml.FXMLLoader loader = new javafx.fxml.FXMLLoader(getClass().getResource("/fxml/product-selection.fxml"), I18n.bundle("bundles/api"));
			javafx.scene.Parent certificate = loader.load();
			org.esupportail.esupdssclient.api.EsupDSSClientAPI api = org.mockito.Mockito.mock(org.esupportail.esupdssclient.api.EsupDSSClientAPI.class);
			org.esupportail.esupdssclient.api.AppConfig config = new org.esupportail.esupdssclient.api.AppConfig();
			config.setApplicationName("Esup-DSS-Client");
			org.mockito.Mockito.when(api.getAppConfig()).thenReturn(config);
			org.esupportail.esupdssclient.api.OpenSC product = new org.esupportail.esupdssclient.api.OpenSC("OpenSC", true);
			org.mockito.Mockito.when(api.getLabel(product)).thenReturn(product.getLabel());
			((org.esupportail.esupdssclient.view.ui.ProductSelectionController) loader.getController()).init("esup-signature", null, List.of(product), api);
			display.setDssClientSigningStep(StandaloneUIDisplay.DssClientSigningStep.CERTIFICATE);
			show.invoke(display, certificate, true);
			javafx.animation.PauseTransition settled = new javafx.animation.PauseTransition(javafx.util.Duration.millis(250));
			settled.setOnFinished(event -> {
				try {
					stage.getScene().getRoot().applyCss();
					stage.getScene().getRoot().layout();
                    javafx.geometry.Rectangle2D screenBounds = javafx.stage.Screen.getScreens().stream()
                            .max(java.util.Comparator.comparingDouble(screen -> screen.getBounds().getMaxX()))
                            .get().getVisualBounds();
                    assertEquals(screenBounds.getMaxX(), stage.getX() + stage.getWidth(), 2.0);
                    assertEquals(screenBounds.getMinY(), stage.getY(), 2.0);
					assertNull(((javafx.scene.layout.BorderPane) certificate).getTop());
					Label completed = (Label) stage.getScene().lookup("#signing-completed");
					assertFalse(completed.getFont().getStyle().contains("Bold"));
					Button next = (Button) stage.getScene().lookup("#select");
					double buttonWidth = next.getWidth();
					double buttonHeight = next.getHeight();
					assertTrue(buttonHeight >= 46);
					javafx.geometry.Insets borderInsets = next.getInsets();
					next.requestFocus();
					stage.getScene().getRoot().applyCss();
					stage.getScene().getRoot().layout();
					assertEquals(buttonWidth, next.getWidth(), 0.01);
					assertEquals(buttonHeight, next.getHeight(), 0.01);
					assertEquals(borderInsets, next.getInsets());
					assertEquals(javafx.scene.paint.Color.web("#F8FAFC"), ((javafx.scene.layout.Region) stage.getScene().getRoot()).getBackground().getFills().get(0).getFill());
					snapshot(stage, "certificate");
					javafx.geometry.Rectangle2D bounds = javafx.stage.Screen.getPrimary().getVisualBounds();
					assertEquals(bounds.getWidth() / 3, stage.getWidth(), 1);
					assertEquals(bounds.getHeight(), stage.getHeight(), 1);
					double width = stage.getWidth();
					double height = stage.getHeight();
					display.setDssClientSigningStep(StandaloneUIDisplay.DssClientSigningStep.SIGNATURE);
					javafx.fxml.FXMLLoader pinLoader = new javafx.fxml.FXMLLoader(getClass().getResource("/fxml/password-input.fxml"), I18n.bundle("bundles/api"));
					javafx.scene.Parent pin = pinLoader.load();
					((org.esupportail.esupdssclient.view.ui.PasswordInputController) pinLoader.getController())
							.init(null, "Esup-DSS-Client", "signing.pin.incorrect");
					show.invoke(display, pin, true);
					Platform.runLater(() -> {
						try {
							assertEquals(width, stage.getWidth(), 0.01);
							assertEquals(height, stage.getHeight(), 0.01);
							Label pinError = (Label) stage.getScene().lookup("#pin-error");
							javafx.scene.control.PasswordField passwordField = (javafx.scene.control.PasswordField) stage.getScene().lookup("#password");
							assertEquals(I18n.text("signing.pin.incorrect"), pinError.getText());
							assertTrue(pinError.isVisible());
							assertTrue(pinError.getStyle().contains("#b42318"));
							assertTrue(passwordField.getText().isEmpty());
							assertTrue(pinError.localToScene(pinError.getBoundsInLocal()).getMinY()
									>= passwordField.localToScene(passwordField.getBoundsInLocal()).getMaxY());
							snapshot(stage, "signature");
							captured.complete(null);
						} catch (Throwable error) { captured.completeExceptionally(error); }
						display.finishDssClientSigningSession();
					});
				} catch (Throwable error) { captured.completeExceptionally(error); }
			});
			settled.play();
		});
		captured.get(10, TimeUnit.SECONDS);
	}

	@Test
	@SuppressWarnings("unchecked")
	public void pinCanOnlyBeSubmittedOnceByButtonOrEnter() throws Exception {
		onFx(() -> {
			for (boolean enterFirst : new boolean[] { false, true }) {
				javafx.fxml.FXMLLoader loader = new javafx.fxml.FXMLLoader(getClass().getResource("/fxml/password-input.fxml"), I18n.bundle("bundles/api"));
				javafx.scene.Parent view = loader.load();
				org.esupportail.esupdssclient.view.core.UIOperation<char[]> operation = org.mockito.Mockito.mock(org.esupportail.esupdssclient.view.core.UIOperation.class);
				((org.esupportail.esupdssclient.view.ui.PasswordInputController) loader.getController()).setUIOperation(operation);
				javafx.scene.control.PasswordField field = (javafx.scene.control.PasswordField) view.lookup("#password");
				Button submit = (Button) view.lookup("#ok");
				Button cancel = (Button) view.lookup("#cancel");
				field.setText("1234");
				if (enterFirst) {
					field.getOnAction().handle(new javafx.event.ActionEvent());
				} else {
					submit.fire();
				}
				// Simulate even already queued events, bypassing disabled controls.
				submit.getOnAction().handle(new javafx.event.ActionEvent());
				field.getOnAction().handle(new javafx.event.ActionEvent());
				cancel.getOnAction().handle(new javafx.event.ActionEvent());
				org.mockito.Mockito.verify(operation, org.mockito.Mockito.times(1)).signalEnd(org.mockito.ArgumentMatchers.any(char[].class));
				org.mockito.Mockito.verify(operation, org.mockito.Mockito.never()).signalUserCancel();
				assertTrue(field.isDisabled());
				assertTrue(field.getText().isEmpty());
				assertTrue(submit.isDisabled());
				assertTrue(cancel.isDisabled());
			}
		});
	}

	@Test
	@SuppressWarnings("unchecked")
	public void emptyPinAndRepeatedCancellationCannotSubmitASecret() throws Exception {
		onFx(() -> {
			javafx.fxml.FXMLLoader loader = new javafx.fxml.FXMLLoader(getClass().getResource("/fxml/password-input.fxml"), I18n.bundle("bundles/api"));
			javafx.scene.Parent view = loader.load();
			org.esupportail.esupdssclient.view.core.UIOperation<char[]> operation = org.mockito.Mockito.mock(org.esupportail.esupdssclient.view.core.UIOperation.class);
			((org.esupportail.esupdssclient.view.ui.PasswordInputController) loader.getController()).setUIOperation(operation);
			javafx.scene.control.PasswordField field = (javafx.scene.control.PasswordField) view.lookup("#password");
			field.getOnAction().handle(new javafx.event.ActionEvent());
			Button cancel = (Button) view.lookup("#cancel");
			cancel.getOnAction().handle(new javafx.event.ActionEvent());
			cancel.getOnAction().handle(new javafx.event.ActionEvent());
			org.mockito.Mockito.verify(operation, org.mockito.Mockito.times(1)).signalUserCancel();
			org.mockito.Mockito.verify(operation, org.mockito.Mockito.never()).signalEnd(org.mockito.ArgumentMatchers.any(char[].class));
		});
	}

	@Test
	@SuppressWarnings({"rawtypes", "unchecked"})
	public void passwordDuringCertificateSelectionUsesSignatureStepTexts() throws Exception {
		Field configField = org.esupportail.esupdssclient.EsupDSSClientLauncher.class.getDeclaredField("config");
		configField.setAccessible(true);
		Object previousConfig = configField.get(null);
		org.esupportail.esupdssclient.api.AppConfig appConfig = new org.esupportail.esupdssclient.api.AppConfig();
		appConfig.setApplicationName("Esup-DSS-Client");
		configField.set(null, appConfig);
		AtomicReference<StandaloneUIDisplay> display = new AtomicReference<>();
		AtomicReference<Stage> stage = new AtomicReference<>();
		try {
			onFx(() -> {
				StandaloneUIDisplay uiDisplay = new StandaloneUIDisplay();
				display.set(uiDisplay);
				Field field = StandaloneUIDisplay.class.getDeclaredField("blockingStage");
				field.setAccessible(true);
				stage.set((Stage) field.get(uiDisplay));
				uiDisplay.startDssClientSigningSession();
				uiDisplay.setDssClientSigningStep(StandaloneUIDisplay.DssClientSigningStep.CERTIFICATE);
			});
			org.esupportail.esupdssclient.api.flow.OperationFactory operationFactory =
					org.mockito.Mockito.mock(org.esupportail.esupdssclient.api.flow.OperationFactory.class);
			org.esupportail.esupdssclient.api.flow.Operation operation =
					org.mockito.Mockito.mock(org.esupportail.esupdssclient.api.flow.Operation.class);
			org.mockito.Mockito.when(operationFactory.getOperation(org.mockito.ArgumentMatchers.any(),
					org.mockito.ArgumentMatchers.any(Object[].class))).thenReturn(operation);
			org.mockito.Mockito.when(operation.perform()).thenAnswer(invocation -> {
				onFx(() -> {
					Label instruction = (Label) stage.get().getScene().lookup("#signing-instruction");
					assertEquals(I18n.text("signing.instruction.secret"), instruction.getText());
					javafx.scene.Parent activeStep = (javafx.scene.Parent) stage.get().getScene().lookup(".wss-step-active");
					Label stepNumber = (Label) activeStep.getChildrenUnmodifiable().get(0);
					assertEquals("3", stepNumber.getText());
				});
				return new org.esupportail.esupdssclient.api.flow.OperationResult<>("test".toCharArray());
			});
			display.get().setOperationFactory(operationFactory);
			Runnable passwordRequested = org.mockito.Mockito.mock(Runnable.class);
			display.get().setDssClientPasswordRequested(passwordRequested);
			assertArrayEquals("test".toCharArray(), display.get().getPasswordInputCallback().getPassword());
			org.mockito.Mockito.verify(passwordRequested).run();
			display.get().setDssClientPasswordRequested(null);
			assertArrayEquals("test".toCharArray(), display.get().getPasswordInputCallback().getPassword());
			org.mockito.Mockito.verifyNoMoreInteractions(passwordRequested);
			onFx(() -> {
				Label instruction = (Label) stage.get().getScene().lookup("#signing-instruction");
				assertEquals(I18n.text("signing.instruction.wait"), instruction.getText());
			});
		} finally {
			configField.set(null, previousConfig);
			if (display.get() != null) {
				onFx(() -> display.get().finishDssClientSigningSession());
			}
		}
	}


	private void onFx(CheckedRunnable action) throws Exception {
		CompletableFuture<Void> done = new CompletableFuture<>();
		Platform.runLater(() -> {
			try {
				action.run();
				done.complete(null);
			} catch (Throwable error) {
				done.completeExceptionally(error);
			}
		});
		done.get(10, TimeUnit.SECONDS);
	}

	private interface CheckedRunnable {
		void run() throws Exception;
	}
}
