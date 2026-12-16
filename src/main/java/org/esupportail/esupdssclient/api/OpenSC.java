package org.esupportail.esupdssclient.api;

import org.esupportail.esupdssclient.i18n.I18n;

public class OpenSC implements Product {

    private String version;
    private boolean enabled = true;

    public OpenSC() {
        super();
    }

    public OpenSC(String version, boolean enabled) {
        this.version = version;
        this.enabled = enabled;
    }

    public String getLabel() {
        if (enabled) {
            return I18n.text("product.opensc");
        } else {
            return I18n.text("product.opensc.unavailable");
        }
    }

    public String getVersion() {
        return version;
    }

    @Override
    public boolean isEnabled() {
        return enabled;
    }
}
