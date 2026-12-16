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
package org.esupportail.esupdssclient.view.core;

import eu.europa.esig.dss.token.PasswordInputCallback;
import eu.europa.esig.dss.token.DSSPrivateKeyEntry;
import org.esupportail.esupdssclient.api.MessageDisplayCallback;

import java.io.File;
import java.util.List;

/**
 * Représente une interface graphique visible par l'utilisateur. On peut demander l'affichage d'un panel spécifique ou montrer des panels pré-définis.
 * 
 */
public interface UIDisplay {

	<T> void displayAndWaitUIOperation(UIOperation<T> operation);

	PasswordInputCallback getPasswordInputCallback();

    default DSSPrivateKeyEntry selectLocalSigningKey(List<DSSPrivateKeyEntry> keys) {
        throw new IllegalStateException("No local signing view");
    }

	/** Callback scoped to the current request thread, propagated by InternalAPI. */
	default Runnable getDssClientPasswordRequested() {
		return null;
	}

	default void setDssClientPasswordRequested(Runnable passwordRequested) {
	}

    default boolean showLocalSigningError(String key) { return false; }

	MessageDisplayCallback getMessageDisplayCallback();
	
	File displayFileChooser(ExtensionFilter...extensionFilters);
	
	void display(NonBlockingUIOperation operation);
	
	void close(boolean blockingOperation);
}
