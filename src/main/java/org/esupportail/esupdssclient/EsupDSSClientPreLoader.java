/**
 * © Nowina Solutions, 2015-2015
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

import org.esupportail.esupdssclient.accessibility.AccessKitWindow;
import javafx.animation.PauseTransition;
import javafx.application.Preloader;
import javafx.event.EventHandler;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Alert.AlertType;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.WindowEvent;
import javafx.util.Duration;
import org.esupportail.esupdssclient.api.AppConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.*;
import java.io.InputStream;
import java.text.MessageFormat;
import java.util.ResourceBundle;
import org.esupportail.esupdssclient.i18n.I18n;

/**
 * JavaFX {@link Preloader} used to display and log error messages during JavaFX startup.
 *
 * @author Jean Lepropre (jean.lepropre@nowina.lu)
 */
public class EsupDSSClientPreLoader extends Preloader {

	private static final Logger logger = LoggerFactory.getLogger(EsupDSSClientPreLoader.class);
	private final ResourceBundle resourceBundle;
	
	public EsupDSSClientPreLoader() {
		super();
		resourceBundle = I18n.bundle("bundles/api");
	}

	private AppConfig getConfig() {
		return EsupDSSClientLauncher.getConfig();
	}
	
	@Override
	public void handleApplicationNotification(PreloaderNotification info) {
		if(info instanceof PreloaderMessage) {
			final PreloaderMessage preloaderMessage = (PreloaderMessage) info;
			logger.warn("PreLoaderMessage: type = " + preloaderMessage.getMessageType() + ", title = " + preloaderMessage.getTitle()
				+", header = " + preloaderMessage.getHeaderText() + ", content = " + preloaderMessage.getContentText());

			final Alert alert = new Alert(preloaderMessage.getMessageType());
			alert.getDialogPane().getStylesheets().add(getClass().getResource("/styles/esupdssclient.css").toExternalForm());
			alert.setTitle("Esup-DSS-Client");
			alert.setHeaderText(preloaderMessage.getHeaderText());
			alert.setContentText(preloaderMessage.getContentText());
			alert.setOnShown(event -> StageCentering.positionOnRightmostScreenRightThird(alert.getDialogPane().getScene().getWindow()));
			alert.showAndWait();
		} else {
			logger.error("Unknown preloader notification class: " + info.getClass().getName());
		}
	}
	
	@Override
	public void start(Stage primaryStage) throws Exception {
        AccessKitWindow.install();
		if(getConfig().isShowSplashScreen()) {
			String version = EsupDSSClientLauncher.getProperties().getProperty("display_version");
			if (version == null || version.isBlank()) {
				version = getConfig().getApplicationVersion();
			}
			final StackPane background = createSplashContent(version);
			final Scene splashScene = new Scene(background, 700, 300);
			primaryStage.setTitle("Esup-DSS-Client");
			primaryStage.setScene(splashScene);
			primaryStage.initStyle(StageStyle.UNDECORATED);
			primaryStage.setOnShown(event -> StageCentering.centerOnPointerScreen(primaryStage));
			primaryStage.show();
			final PauseTransition delay = new PauseTransition(Duration.seconds(3));
			delay.setOnFinished(event -> primaryStage.close());
			delay.play();
		}
    }

	StackPane createSplashContent(String version) throws java.io.IOException {
		final ImageView splash;
		try (InputStream inputStream = EsupDSSClientPreLoader.class.getResourceAsStream("/images/logo.png")) {
			splash = new ImageView(new Image(inputStream));
		}
		final javafx.scene.control.Label versionLabel = new javafx.scene.control.Label(version);
		versionLabel.setId("splash-version");
		versionLabel.setStyle("-fx-text-fill: #6c757d; -fx-font-size: 11pt;");
		StackPane.setAlignment(versionLabel, javafx.geometry.Pos.BOTTOM_RIGHT);
		StackPane.setMargin(versionLabel, new javafx.geometry.Insets(0, 14, 12, 0));
		final StackPane background = new StackPane(splash, versionLabel);
		background.setStyle("-fx-background-color: white;");
		return background;
	}

	@Override
	public boolean handleErrorNotification(ErrorNotification info) {
		// Log error messages
		logger.error("An error has occurred during startup", info.getCause());
		
		// Display dialog
		final Alert alert = new Alert(AlertType.WARNING);
		alert.getDialogPane().getStylesheets().add(getClass().getResource("/styles/esupdssclient.css").toExternalForm());
		alert.setTitle("Esup-DSS-Client");
		alert.setHeaderText(MessageFormat.format(resourceBundle.getString("preloader.error.occurred"), getConfig().getApplicationName()));
		alert.setContentText(resourceBundle.getString("contact.application.provider"));
		
		alert.setOnShown(event -> StageCentering.positionOnRightmostScreenRightThird(alert.getDialogPane().getScene().getWindow()));
		alert.showAndWait();
		return true;
	}
	
	/**
	 * POJO that holds information about a message that must be displayed by {@link EsupDSSClientPreLoader}.
	 *
	 * @author Jean Lepropre (jean.lepropre@nowina.lu)
	 */
	static class PreloaderMessage implements PreloaderNotification {
		private final AlertType messageType;
		private final String title;
		private final String headerText;
		private final String contentText;
		
		public PreloaderMessage(AlertType messageType, String title, String headerText, String contentText) {
			super();
			this.messageType = messageType;
			this.title = title;
			this.headerText = headerText;
			this.contentText = contentText;
		}

		public AlertType getMessageType() {
			return messageType;
		}

		public String getTitle() {
			return title;
		}

		public String getHeaderText() {
			return headerText;
		}

		public String getContentText() {
			return contentText;
		}
	}
}
