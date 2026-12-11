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
