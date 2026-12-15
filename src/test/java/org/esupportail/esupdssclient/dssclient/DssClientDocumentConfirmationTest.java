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
					javafx.scene.Parent pin = javafx.fxml.FXMLLoader.load(getClass().getResource("/fxml/password-input.fxml"), I18n.bundle("bundles/api"));
					show.invoke(display, pin, true);
					Platform.runLater(() -> {
						try {
							assertEquals(width, stage.getWidth(), 0.01);
							assertEquals(height, stage.getHeight(), 0.01);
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
