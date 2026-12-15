package org.esupportail.esupdssclient;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import org.junit.BeforeClass;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class EsupDSSClientPreLoaderTest {

	@BeforeClass
	public static void startJavaFx() throws Exception {
		StageCenteringTest.startJavaFx();
	}

	@Test
	public void splashShowsVersionInBottomRightWithoutApplicationStyles() throws Exception {
		FutureTask<Void> task = new FutureTask<>(() -> {
			StackPane root = new EsupDSSClientPreLoader().createSplashContent("2.0.0-test");
			Scene scene = new Scene(root, 700, 300);
			root.applyCss();
			root.layout();
			Label version = (Label) root.lookup("#splash-version");
			assertEquals("2.0.0-test", version.getText());
			assertEquals(Pos.BOTTOM_RIGHT, StackPane.getAlignment(version));
			assertTrue(version.getBoundsInParent().getMinX() > 350);
			assertTrue(version.getBoundsInParent().getMinY() > 250);
			assertTrue(scene.getStylesheets().isEmpty());
			assertEquals(Color.WHITE, root.getBackground().getFills().get(0).getFill());
			Path capture = Path.of("target", "wss-captures", "splash.png");
			Files.createDirectories(capture.getParent());
			javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(scene.snapshot(null), null),
					"png", capture.toFile());
			return null;
		});
		Platform.runLater(task);
		task.get(10, TimeUnit.SECONDS);
	}
}
