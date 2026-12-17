package org.esupportail.esupdssclient;

import javafx.scene.Parent;
import javafx.fxml.FXMLLoader;
import org.esupportail.esupdssclient.i18n.I18n;
import org.esupportail.esupdssclient.view.core.NonBlockingUIOperation;
import java.util.concurrent.atomic.AtomicReference;
import java.io.IOException;
import org.mockito.Mockito;
import javafx.application.Platform;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.esupportail.esupdssclient.dssclient.DssClientPromptWindow;
import org.junit.BeforeClass;
import org.junit.Test;

import java.awt.GraphicsEnvironment;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeFalse;

public class StageCenteringTest {

	@BeforeClass
	public static void startJavaFx() throws Exception {
		assumeFalse("Requires a display (run with xvfb-run on CI)", GraphicsEnvironment.isHeadless());
		CountDownLatch ready = new CountDownLatch(1);
		try {
			Platform.startup(ready::countDown);
		} catch (IllegalStateException alreadyStarted) {
			Platform.runLater(ready::countDown);
		}
		assertTrue(ready.await(15, TimeUnit.SECONDS));
		Platform.setImplicitExit(false);
	}

	@Test
	public void positionsWindowOnRightmostScreenRightThird() throws Exception {
		onFxThread(() -> {
			Stage stage = newStage();
			try {
				Rectangle2D bounds = Screen.getScreens().stream()
						.max(java.util.Comparator.comparingDouble(screen -> screen.getBounds().getMaxX()))
						.get().getVisualBounds();
				StageCentering.positionOnRightmostScreenRightThird(stage);
				stage.setOnShown(event -> StageCentering.positionOnRightmostScreenRightThird(stage));
				stage.show();
				assertEquals(bounds.getMaxX() - bounds.getWidth() / 3, stage.getX(), 0.01);
				assertEquals(bounds.getMinY(), stage.getY(), 0.01);
				assertEquals(bounds.getWidth() / 3, stage.getWidth(), 0.01);
				assertEquals(bounds.getHeight(), stage.getHeight(), 0.01);
				assertTrue(stage.isResizable());
			} finally {
				stage.close();
			}
		});
	}

	@Test
	public void centersAnOffScreenWindowAfterShowing() throws Exception {
		onFxThread(() -> {
			Stage stage = newStage();
			try {
				stage.setX(-10000);
				stage.setY(-10000);
				stage.setOnShown(event -> StageCentering.centerOnPointerScreen(stage));
				stage.show();
				assertVisible(stage);
			} finally {
				stage.close();
			}
		});
	}

	@Test
	public void rescuesAReusedWindowAndPreservesAVisiblePosition() throws Exception {
		onFxThread(() -> {
			Stage stage = newStage();
			try {
				stage.show();
				stage.setX(100000);
				stage.setY(100000);
				StageCentering.ensureVisible(stage);
				assertVisible(stage);
				double x = stage.getX();
				double y = stage.getY();
				StageCentering.ensureVisible(stage);
				assertEquals(x, stage.getX(), 0.01);
				assertEquals(y, stage.getY(), 0.01);
				stage.hide();
				stage.setX(-10000);
				stage.show();
				StageCentering.ensureVisible(stage);
				assertVisible(stage);
			} finally {
				stage.close();
			}
		});
	}

	@Test
	public void positionsInformationWindowOnRightOnEveryOpening() throws Exception {
		DssClientPromptWindow promptWindow = new DssClientPromptWindow();
		for (int opening = 0; opening < 2; opening++) {
			promptWindow.showInformation("Test", "Information");
			onFxThread(() -> {
				Window window = Window.getWindows().stream().filter(candidate -> candidate.isShowing() && candidate instanceof Stage
						&& "Esup-DSS-Client".equals(((Stage) candidate).getTitle())).findFirst().get();
				try {
					Rectangle2D bounds = Screen.getScreens().stream()
							.max(java.util.Comparator.comparingDouble(screen -> screen.getBounds().getMaxX()))
							.get().getVisualBounds();
					assertEquals(bounds.getMaxX() - bounds.getWidth() / 3, window.getX(), 1.0);
					assertEquals(bounds.getMinY(), window.getY(), 1.0);
					assertEquals(bounds.getWidth() / 3, window.getWidth(), 1.0);
					assertEquals(bounds.getHeight(), window.getHeight(), 1.0);
					window.setX(-10000);
				} finally {
					window.hide();
				}
			});
		}
	}

	@Test
	public void positionsAboutWindowOnFirstOpening() throws Exception {
		AtomicReference<Parent> rootReference = new AtomicReference<>();
		onFxThread(() -> {
			try {
				FXMLLoader loader = new FXMLLoader(
						getClass().getResource("/fxml/about.fxml"),
						I18n.bundle("bundles/api"));
				Parent root = loader.load();
				rootReference.set(root);
				NonBlockingUIOperation operation =
						Mockito.mock(NonBlockingUIOperation.class);
				Mockito.when(operation.getRoot()).thenReturn(root);
				new StandaloneUIDisplay().display(operation);
			} catch (IOException exception) {
				throw new RuntimeException(exception);
			}
		});
		onFxThread(() -> {
			Window window = rootReference.get().getScene().getWindow();
			try {
				Rectangle2D bounds = Screen.getScreens().stream()
						.max(java.util.Comparator.comparingDouble(screen -> screen.getBounds().getMaxX()))
						.get().getVisualBounds();
				assertEquals(bounds.getMaxX() - bounds.getWidth() / 3, window.getX(), 1.0);
				assertEquals(bounds.getMinY(), window.getY(), 1.0);
				assertEquals(bounds.getWidth() / 3, window.getWidth(), 1.0);
				assertEquals(bounds.getHeight(), window.getHeight(), 1.0);
			} finally {
				window.hide();
			}
		});
	}

	private static Stage newStage() {
		Stage stage = new Stage();
		stage.setScene(new Scene(new StackPane(), 300, 200));
		return stage;
	}

	private static void assertVisible(Stage stage) {
		assertTrue("Window must fit in the visible bounds of a screen", Screen.getScreens().stream().anyMatch(screen -> {
			Rectangle2D bounds = screen.getVisualBounds();
			return bounds.contains(stage.getX(), stage.getY(), stage.getWidth(), stage.getHeight());
		}));
	}

	private static void onFxThread(Runnable action) throws Exception {
		FutureTask<Void> task = new FutureTask<>(action, null);
		Platform.runLater(task);
		task.get(15, TimeUnit.SECONDS);
	}
}
