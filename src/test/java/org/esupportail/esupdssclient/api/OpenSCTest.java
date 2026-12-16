package org.esupportail.esupdssclient.api;

import org.esupportail.esupdssclient.i18n.I18n;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class OpenSCTest {
    @Test
    public void labelDoesNotIncludeVersionOrCompilerDetails() {
        assertEquals(I18n.text("product.opensc"), new OpenSC("OpenSC 0.26.1 [gcc 14.2.0]", true).getLabel());
        assertEquals(I18n.text("product.opensc"), new OpenSC(null, true).getLabel());
    }

    @Test
    public void unavailableProductKeepsItsDetectionStatus() {
        assertEquals(I18n.text("product.opensc.unavailable"), new OpenSC(null, false).getLabel());
    }
}
