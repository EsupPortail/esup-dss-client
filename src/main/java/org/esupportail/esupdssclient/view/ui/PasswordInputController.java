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
package org.esupportail.esupdssclient.view.ui;

import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.fxml.FXML;
import javafx.fxml.Initializable;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import org.apache.commons.lang3.StringUtils;
import org.esupportail.esupdssclient.flow.StageHelper;
import org.esupportail.esupdssclient.view.core.AbstractUIOperationController;

import java.net.URL;
import java.util.ResourceBundle;

public class PasswordInputController extends AbstractUIOperationController<char[]> implements Initializable {

	@FXML
	private Button ok;

	@FXML
	private Button cancel;

	@FXML
	private Label passwordPrompt;
	
	@FXML
	private PasswordField password;

	@FXML
	private Label pinError;

	private ResourceBundle resourceBundle;
	private final BooleanProperty completed = new SimpleBooleanProperty(false);

	@Override
	public void initialize(URL location, ResourceBundle resources) {
		this.resourceBundle = resources;
		ok.setOnAction(event -> {
			if (completed.get() || password.isDisabled() || password.getText().isEmpty()) {
				event.consume();
				return;
			}
			completed.set(true);
			char[] secret = password.getText().toCharArray();
			password.clear();
			signalEnd(secret);
		});
		ok.setDefaultButton(true);
		cancel.setCancelButton(true);
		password.setOnAction(event -> {
			event.consume();
			ok.fire();
		});
		cancel.setOnAction(event -> {
			if (!completed.get()) {
				completed.set(true);
				signalUserCancel();
			}
		});
		ok.disableProperty().bind(password.textProperty().isEmpty().or(completed));
		password.disableProperty().bind(completed);
		cancel.disableProperty().bind(completed);
	}

	@Override
	public void init(Object... params) {
		StageHelper.getInstance().setTitle((String) params[1], "password.title");
		if (params.length > 2 && params[2] != null) {
			pinError.setText(resourceBundle.getString((String) params[2]));
			pinError.setVisible(true);
			pinError.setManaged(true);
		}
		Platform.runLater(password::requestFocus);
		final String passwordPrompt = (String) params[0];
		if(StringUtils.isNotEmpty(passwordPrompt)) {
			this.passwordPrompt.setText(passwordPrompt);
		}
	}
}
