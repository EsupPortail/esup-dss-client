package org.esupportail.esupdssclient.keystore;

import eu.europa.esig.dss.token.PasswordInputCallback;
import eu.europa.esig.dss.token.SignatureTokenConnection;
import org.esupportail.esupdssclient.api.ConfiguredKeystore;
import org.esupportail.esupdssclient.api.KeystoreType;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.security.KeyStore;

import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.*;

public class KeystoreConnectionTest {
    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void asksOnceWhilePkcs12ConnectionRemainsOpen() throws Exception {
        char[] password = "test-password".toCharArray();
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        keyStore.load(null, password);
        File file = temporaryFolder.newFile("test.p12");
        try (FileOutputStream fileOutputStream = new FileOutputStream(file)) {
            keyStore.store(fileOutputStream, password);
        }
        ConfiguredKeystore configuredKeystore = new ConfiguredKeystore();
        configuredKeystore.setUrl(file.toURI().toURL().toString());
        configuredKeystore.setType(KeystoreType.PKCS12);
        PasswordInputCallback callback = mock(PasswordInputCallback.class);
        when(callback.getPassword()).thenReturn(password);
        SignatureTokenConnection signatureTokenConnection =
                new KeystoreProductAdapter(temporaryFolder.getRoot()).connect(null, configuredKeystore, callback);
        try {
            assertTrue(signatureTokenConnection.getKeys().isEmpty());
            assertTrue(signatureTokenConnection.getKeys().isEmpty());
            verify(callback).getPassword();
            signatureTokenConnection.close();
            assertTrue(signatureTokenConnection.getKeys().isEmpty());
            verify(callback, times(2)).getPassword();
        } finally {
            signatureTokenConnection.close();
        }
    }
}
