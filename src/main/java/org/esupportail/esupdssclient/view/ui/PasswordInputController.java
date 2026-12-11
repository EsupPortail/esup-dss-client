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

import javafx.event.ActionEvent;
import javafx.event.EventHandler;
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

	@Override
	public void initialize(URL location, ResourceBundle resources) {
		EventHandler<ActionEvent> handler = event -> signalEnd(password.getText().toCharArray());
		ok.setOnAction(handler);
        ok.setDefaultButton(true);
        cancel.setCancelButton(true);
		password.setOnAction(handler);
		cancel.setOnAction(e -> signalUserCancel());
		ok.disableProperty().bind(password.textProperty().isEmpty());
	}

	@Override
	public void init(Object... params) {
		StageHelper.getInstance().setTitle((String) params[1], "password.title");
		final String passwordPrompt = (String) params[0];
		if(StringUtils.isNotEmpty(passwordPrompt)) {
			this.passwordPrompt.setText(passwordPrompt);
		}
	}
}
