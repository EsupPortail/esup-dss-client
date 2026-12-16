package org.esupportail.esupdssclient.api;

import eu.europa.esig.dss.model.DSSException;

/** A PIN failure for which the user must end the current signing session. */
public class PinRetryException extends DSSException {
    private final String messageKey;

    public PinRetryException(String messageKey, Throwable cause) {
        super(messageKey, cause);
        this.messageKey = messageKey;
    }

    public String getMessageKey() {
        return messageKey;
    }
}
