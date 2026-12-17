package org.esupportail.esupdssclient.dssclient;

import com.google.gson.*;
import eu.europa.esig.dss.enumerations.*;
import eu.europa.esig.dss.model.SignatureValue;
import eu.europa.esig.dss.model.ToBeSigned;
import eu.europa.esig.dss.model.x509.CertificateToken;
import eu.europa.esig.dss.token.*;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.stage.Stage;
import org.esupportail.esupdssclient.*;
import org.esupportail.esupdssclient.api.*;
import org.esupportail.esupdssclient.api.flow.*;
import org.esupportail.esupdssclient.flow.BasicFlowRegistry;
import org.esupportail.esupdssclient.flow.operation.BasicOperationFactory;
import org.esupportail.esupdssclient.i18n.I18n;
import org.junit.BeforeClass;
import org.junit.Test;
import java.lang.reflect.Field;
import java.net.http.WebSocket;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** Real WSS coordinator, InternalAPI, flows, FXML and JavaFX controls; only the hardware is simulated. */
public class LocalSigningViewTest {
    @BeforeClass public static void toolkit() throws Exception { DssClientAccessibilityTest.startToolkit(); }

    @Test public void auxiliaryWindowsStaySeparateDuringSigning() throws Exception {
        Fixture fixture = new Fixture();
        Stage auxiliary = (Stage) field(StandaloneUIDisplay.class, "nonBlockingStage").get(fixture.uiDisplay);
        try {
            fixture.start();
            fixture.waitFx(() -> !fixture.node("#secret").isDisabled());
            Parent signingSurface = fixture.stage.getScene().getRoot();
            Object documents = fixture.node("#documents");
            for (String view : List.of("about", "preferences", "manage-keystores")) {
                fixture.onFx(() -> {
                    javafx.fxml.FXMLLoader loader = new javafx.fxml.FXMLLoader(
                            getClass().getResource("/fxml/" + view + ".fxml"), I18n.bundle());
                    Parent panel = loader.load();
                    org.esupportail.esupdssclient.view.core.NonBlockingUIOperation operation =
                            mock(org.esupportail.esupdssclient.view.core.NonBlockingUIOperation.class);
                    when(operation.getRoot()).thenReturn(panel);
                    fixture.uiDisplay.display(operation);
                });
                fixture.waitFx(auxiliary::isShowing);
                fixture.onFx(() -> {
                    assertSame(signingSurface, fixture.stage.getScene().getRoot());
                    assertSame(documents, fixture.node("#documents"));
                    assertNotNull(fixture.node("#localSigningRoot"));
                    assertTrue(fixture.stage.isShowing());
                    assertFalse(fixture.node("#secret").isDisabled());
                    assertTrue(fixture.button("#sign").isDisabled());
                    assertNull(auxiliary.getScene().getRoot().lookup("#localSigningRoot"));
                    assertEquals("Esup-DSS-Client", auxiliary.getTitle());
                    fixture.uiDisplay.close(false);
                });
                fixture.waitFx(() -> !auxiliary.isShowing());
                fixture.onFx(() -> {
                    assertTrue(fixture.stage.isShowing());
                    assertSame(documents, fixture.node("#documents"));
                    assertFalse(fixture.node("#secret").isDisabled());
                });
            }
        } finally {
            fixture.onFx(auxiliary::hide);
            fixture.close();
        }
    }

    @Test public void fingerprintsCopyExactly() throws Exception {
        Fixture fixture = new Fixture();
        try {
            fixture.documents = "[[{\"name\":\"" + "Document avec un nom très long — ".repeat(5)
                    + ".pdf\",\"sha256\":\"" + "a".repeat(64)
                    + "\"},{\"name\":\"Annexe.pdf\",\"sha256\":\"" + "b".repeat(64) + "\"}]]";
            fixture.start();
            fixture.waitFx(() -> !fixture.node("#secret").isDisabled());
            fixture.onFx(() -> {
                assertEquals("Esup-DSS-Client", fixture.stage.getTitle());
                assertEquals(I18n.text("signing.local.sign"), fixture.button("#sign").getText());
                TextField fingerprint = (TextField) fixture.node("#documents").lookup(".local-signing-fingerprint");
                assertFalse(fingerprint.isEditable());
                assertTrue(fingerprint.getText().contains("aaaa aaaa"));
                assertFalse(fingerprint.getText().contains("\n"));
                assertEquals(79, fingerprint.getText().length());
                fingerprint.selectAll();
                fingerprint.copy();
                assertEquals("a".repeat(64), javafx.scene.input.Clipboard.getSystemClipboard().getString());
                ((Label) fixture.node("#pin-error")).setText(I18n.text("signing.pin.incorrect"));
                Label deadline = (Label) fixture.node("#deadline");
                deadline.setText(I18n.text("signing.local.remaining", "00:50"));
                deadline.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("urgent"), true);
                fixture.stage.getScene().getRoot().applyCss();
                fixture.stage.getScene().getRoot().layout();
                assertEquals(0, fingerprint.getBackground().getFills().get(0).getRadii().getTopLeftHorizontalRadius(), 0);
                assertEquals(0, fingerprint.getBorder().getStrokes().get(0).getRadii().getTopLeftHorizontalRadius(), 0);
                javafx.scene.text.Text measured = new javafx.scene.text.Text(fingerprint.getText());
                measured.setFont(fingerprint.getFont());
                assertTrue(measured.getLayoutBounds().getWidth() <= fingerprint.getWidth()
                        - fingerprint.getInsets().getLeft() - fingerprint.getInsets().getRight());
                assertTrue(fingerprint.getFont().getSize() <= 12);
                Path capture = Paths.get("target", "wss-captures", "local-compact.png");
                Files.createDirectories(capture.getParent());
                javax.imageio.ImageIO.write(javafx.embed.swing.SwingFXUtils.fromFXImage(
                        fixture.stage.getScene().snapshot(null), null), "png", capture.toFile());
            });
        } finally { fixture.close(); }
    }

    @Test public void unlockSelectConsentSignAndFinalizeInSameView() throws Exception {
        runSigning(false);
    }

    @Test public void serverFailureClosesView() throws Exception {
        runSigning(true);
    }

    @Test public void lateServerFailureClosesViewAfterDisconnectedFinalization() throws Exception {
        runSigning(true, true);
    }

    private void runSigning(boolean failed) throws Exception { runSigning(failed, false); }

    @Test public void partialServerResultStaysInBackground() throws Exception {
        runSigning(false, false, "PARTIALLY_SUCCEEDED", "[0]");
    }

    @Test public void cancelledServerResultStaysInBackground() throws Exception {
        runSigning(false, false, "CANCELLED", "[]");
    }

    private void runSigning(boolean failed, boolean disconnected) throws Exception {
        String status = "SUCCEEDED";
        String indexes = "[0]";
        if (failed) { status = "FAILED"; indexes = "[]"; }
        runSigning(failed, disconnected, status, indexes);
    }

    private void runSigning(boolean failed, boolean disconnected, String status, String finalizedIndexes) throws Exception {
        Fixture fixture = new Fixture();
        try {
            if ("PARTIALLY_SUCCEEDED".equals(status)) {
                fixture.documents = "[" + fixture.documents.substring(1, fixture.documents.length() - 1) + ","
                        + fixture.documents.substring(1, fixture.documents.length() - 1) + "]";
            }
            fixture.start();
            fixture.waitFx(() -> fixture.node("#secret").isVisible() && !fixture.node("#secret").isDisabled());
            Parent surface = fixture.stage.getScene().getRoot().lookup("#localSigningRoot").getParent();
            Object documents = fixture.node("#documents");
            fixture.onFx(() -> {
                assertFalse(fixture.hasMessage("certificate_response"));
                assertSame(fixture.node("#secret"), fixture.stage.getScene().getFocusOwner());
                assertTrue(fixture.button("#sign").isDisabled());
                assertNoNavigation(fixture.stage.getScene().getRoot());
                fixture.capture("deverrouillage", failed);
                ((PasswordField) fixture.node("#secret")).setText("wrong");
                fixture.button("#sign").fire();
            });
            fixture.waitFx(() -> ((Label) fixture.node("#pin-error")).getText().contains(I18n.text("signing.pin.incorrect"))
                    && !fixture.node("#secret").isDisabled());
            fixture.onFx(() -> {
                assertEquals("", ((PasswordField) fixture.node("#secret")).getText());
                assertSame(fixture.node("#secret"), fixture.stage.getScene().getFocusOwner());
                assertEquals(I18n.text("signing.pin.remaining", 2), ((Label) fixture.node("#pinStatus")).getText());
                ((PasswordField) fixture.node("#secret")).setText("1234");
                fixture.button("#sign").fire();
            });
            fixture.waitFx(() -> fixture.node("#certificateSelect").isVisible());
            fixture.onFx(() -> {
                @SuppressWarnings("unchecked") ComboBox<CertificateToken> list = (ComboBox<CertificateToken>) fixture.node("#certificateSelect");
                assertEquals(2, list.getItems().size());
                assertTrue(fixture.button("#sign").isDisabled());
                list.getSelectionModel().select(1);
            });
            fixture.waitFx(() -> !fixture.button("#sign").isDisabled());
            fixture.onFx(() -> {
                assertSame(documents, fixture.node("#documents"));
                assertSame(surface, fixture.node("#localSigningRoot").getParent());
                assertFalse(fixture.hasMessage("certificate_response"));
                assertEquals("", ((PasswordField) fixture.node("#secret")).getText());
                assertNoNavigation(fixture.stage.getScene().getRoot());
                ComboBox<?> displayed = (ComboBox<?>) fixture.node("#certificateSelect");
                assertNotSame(fixture.secondKey, displayed.getItems().get(0));
                assertFalse(fixture.node("#secretArea").isVisible());
                assertFalse(fixture.node("#secretArea").isManaged());
                assertEquals(I18n.text("signing.pin.remaining", 2), ((Label) fixture.node("#pinStatus")).getText());
                assertTrue(fixture.node("#secret").isDisabled());
                assertSame(fixture.node("#sign"), fixture.stage.getScene().getFocusOwner());
                fixture.stage.getScene().getRoot().applyCss();
                fixture.stage.getScene().getRoot().layout();
                javafx.geometry.Bounds documentBounds = fixture.node("#documents").localToScene(fixture.node("#documents").getLayoutBounds());
                javafx.geometry.Bounds certificateBounds = fixture.node("#certificates").localToScene(fixture.node("#certificates").getLayoutBounds());
                ScrollPane documentsScroll = (ScrollPane) fixture.node("#documentsScroll");
                assertFalse(isInside(fixture.node("#secret"), documentsScroll));
                assertFalse(isInside(fixture.node("#certificateSelect"), documentsScroll));
                double fixedY = certificateBounds.getMinY();
                documentsScroll.setVvalue(1);
                fixture.stage.getScene().getRoot().layout();
                assertEquals(fixedY, fixture.node("#certificates").localToScene(fixture.node("#certificates").getLayoutBounds()).getMinY(), 0.01);
                javafx.geometry.Rectangle2D bounds = javafx.stage.Screen.getScreens().stream()
                        .max(java.util.Comparator.comparingDouble(screen -> screen.getBounds().getMaxX())).get().getVisualBounds();
                assertEquals(bounds.getWidth() / 3, fixture.stage.getWidth(), 2);
                assertEquals(bounds.getHeight(), fixture.stage.getHeight(), 2);
                assertEquals(bounds.getMaxX(), fixture.stage.getX() + fixture.stage.getWidth(), 2);
                assertTrue("Documents must use the available width", documentBounds.getWidth() > fixture.stage.getScene().getWidth() * 0.8);
                fixture.capture("certificat-pret", failed);
                fixture.button("#sign").fire();
                fixture.button("#sign").fire();
            });
            fixture.waitFor(() -> fixture.hasMessage("certificate_response"));
            assertEquals(1, fixture.countMessages("certificate_response"));
            String data = "\"dW4=\"";
            int expected = 1;
            if ("PARTIALLY_SUCCEEDED".equals(status)) { data = "[\"dW4=\",\"ZGV1eA==\"]"; expected = 2; }
            fixture.send("{\"type\":\"sign_request\",\"sessionId\":\"session\",\"correlationId\":\"sign\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"dataToSign\":" + data + ",\"digestAlgo\":\"SHA256\",\"documents\":" + fixture.documents + "}");
            fixture.waitFor(() -> fixture.hasMessage("sign_response"));
            fixture.waitFx(() -> !fixture.stage.isShowing());
            assertFalse(fixture.hasMessage("session_result_ack"));
            verify(fixture.token, times(expected)).sign(any(ToBeSigned.class), any(DigestAlgorithm.class), same(fixture.secondKey));
            verify(fixture.token, atLeastOnce()).close();
            if (disconnected) {
                WebSocket socket = (WebSocket) field(DssClientWebSocketService.class, "webSocket").get(fixture.service);
                fixture.service.onClose(socket, 1006, "test disconnection");
                ExecutorService executor = (ExecutorService) field(DssClientWebSocketService.class, "signingExecutor").get(fixture.service);
                executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
                fixture.waitFx(() -> !fixture.stage.isShowing());
                field(DssClientWebSocketService.class, "webSocket").set(fixture.service, socket);
                field(DssClientWebSocketService.class, "authenticated").set(fixture.service, true);
                field(DssClientWebSocketService.class, "localSigningNegotiated").set(fixture.service, true);
            }
            String result = status;
            String indexes = finalizedIndexes;
            fixture.send("{\"type\":\"session_result\",\"sessionId\":\"session\",\"correlationId\":\"result\",\"status\":\"" + result + "\",\"finalizedIndexes\":" + indexes + "}");
            fixture.waitFor(() -> fixture.hasMessage("session_result_ack"));
            fixture.waitFx(() -> !fixture.stage.isShowing());
        } finally { fixture.close(); }
    }

    @Test public void cancellationWhileUnlockingClearsSecretAndNeverRequestsCertificate() throws Exception {
        Fixture fixture = new Fixture();
        try {
            fixture.start();
            fixture.waitFx(() -> !fixture.node("#secret").isDisabled());
            fixture.onFx(() -> {
                ((PasswordField) fixture.node("#secret")).setText("unsubmitted");
                fixture.button("#cancel").fire();
            });
            fixture.waitFx(() -> !fixture.stage.isShowing());
            assertFalse(fixture.hasMessage("certificate_response"));
            verify(fixture.token, never()).sign(any(ToBeSigned.class), any(DigestAlgorithm.class), any());
        } finally { fixture.close(); }
    }

    @Test public void expirationWhileWaitingForConsentClosesView() throws Exception {
        Fixture fixture = new Fixture();
        try {
            fixture.start();
            fixture.waitFx(() -> !fixture.node("#secret").isDisabled());
            fixture.onFx(() -> {
                ((PasswordField) fixture.node("#secret")).setText("1234");
                fixture.button("#sign").fire();
            });
            fixture.waitFx(() -> fixture.node("#certificateSelect").isVisible());
            fixture.onFx(() -> ((ComboBox<?>) fixture.node("#certificateSelect")).getSelectionModel().selectFirst());
            fixture.waitFx(() -> !fixture.button("#sign").isDisabled());
            Object session = field(DssClientWebSocketService.class, "activeSession").get(fixture.service);
            java.lang.reflect.Method expire = DssClientWebSocketService.class.getDeclaredMethod("expireSession", session.getClass());
            expire.setAccessible(true);
            expire.invoke(fixture.service, session);
            fixture.waitFx(() -> !fixture.stage.isShowing());
            verify(fixture.token, never()).sign(any(ToBeSigned.class), any(DigestAlgorithm.class), any());
            assertFalse(fixture.hasMessage("certificate_response"));
        } finally { fixture.close(); }
    }

    @Test public void emptyPinDisablesSigningUntilEntered() throws Exception {
        singletonCertificateSigning(false);
    }

    @Test public void incorrectPinDuringSigningCanBeRetriedWithSignButton() throws Exception {
        singletonCertificateSigning(true);
    }

    private void singletonCertificateSigning(boolean incorrect) throws Exception {
        Fixture fixture = new Fixture(false, 1, true);
        try {
            fixture.documents = "[[{\"name\":\"Document.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"}]]";
            fixture.start();
            fixture.waitFx(() -> fixture.node("#secretArea").isVisible() && !fixture.node("#secret").isDisabled());
            Object documents = fixture.node("#documents");
            fixture.onFx(() -> {
                assertEquals(I18n.text("signing.local.sign.document"), fixture.button("#sign").getText());
                assertTrue(fixture.node("#secretArea").isVisible());
                assertFalse(fixture.node("#certificateSelect").isVisible());
                assertFalse(fixture.node("#certificateSelect").isManaged());
                assertFalse(fixture.node("#certificates").isVisible());
                assertFalse(fixture.node("#certificates").isManaged());
                assertNull(fixture.node("#certificateIdentity"));
                assertFalse(fixture.node("#secret").isDisabled());
                assertSame(fixture.node("#secret"), fixture.stage.getScene().getFocusOwner());
                assertNull(fixture.node("#unlock"));
                PasswordField secret = (PasswordField) fixture.node("#secret");
                assertEquals("", secret.getText());
                assertTrue(fixture.button("#sign").isDisabled());
                fixture.button("#sign").fire();
                assertFalse(fixture.hasMessage("certificate_response"));
                secret.setText("1234");
                assertFalse(fixture.button("#sign").isDisabled());
                secret.clear();
                assertTrue(fixture.button("#sign").isDisabled());
                String pin = "1234";
                if (incorrect) { pin = "wrong"; }
                secret.setText(pin);
                assertFalse(fixture.button("#sign").isDisabled());
                assertNoNavigation(fixture.stage.getScene().getRoot());
                fixture.button("#sign").fire();
            });
            fixture.waitFor(() -> fixture.hasMessage("certificate_response"));
            fixture.send("{\"type\":\"sign_request\",\"sessionId\":\"session\",\"correlationId\":\"sign\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"dataToSign\":\"dW4=\",\"digestAlgo\":\"SHA256\",\"documents\":" + fixture.documents + "}");
            if (incorrect) {
                fixture.waitFx(() -> fixture.node("#secretArea").isVisible() && !fixture.node("#secret").isDisabled());
                fixture.onFx(() -> {
                    assertSame(documents, fixture.node("#documents"));
                    assertTrue(fixture.button("#sign").isDisabled());
                    if (incorrect) {
                        assertEquals(I18n.text("signing.pin.incorrect"), ((Label) fixture.node("#pin-error")).getText());
                    }
                    ((PasswordField) fixture.node("#secret")).setText("1234");
                    assertFalse(fixture.button("#sign").isDisabled());
                    fixture.button("#sign").fire();
                    fixture.button("#sign").fire();
                });
            }
            fixture.waitFor(() -> fixture.hasMessage("sign_response"));
            verify(fixture.token, times(1)).sign(any(ToBeSigned.class), any(DigestAlgorithm.class), any());
            assertEquals(1, fixture.countMessages("sign_response"));
            fixture.waitFx(() -> !fixture.stage.isShowing());
        } finally { fixture.close(); }
    }

    @Test public void terminalPinErrorClosesViewAndReportsFailureToWeb() throws Exception {
        terminalCertificateFailureClosesView(new PinRetryException("signing.pin.too_many", new Exception()));
    }

    @Test public void missingCardClosesViewAndReportsFailureToWeb() throws Exception {
        terminalCertificateFailureClosesView(new org.esupportail.esupdssclient.opensc.OpenSCNoKeyException("No signing card"));
    }

    private void terminalCertificateFailureClosesView(RuntimeException failure) throws Exception {
        Fixture fixture = new Fixture();
        try {
            doThrow(failure).when(fixture.token).getKeys();
            fixture.start();
            fixture.waitFor(() -> fixture.hasMessage("error"));
            fixture.waitFx(() -> !fixture.stage.isShowing());
            assertFalse(fixture.hasMessage("certificate_response"));
            verify(fixture.token, atLeastOnce()).close();
        } finally { fixture.close(); }
    }

    @Test public void actualPkcs12BatchPromptsOnceAndClosesAfterSucceeded() throws Exception {
        runActualPkcs12Batch(false);
    }

    @Test public void actualPkcs12BatchClosesEvenIfUiCleanupThrowsAfterAck() throws Exception {
        runActualPkcs12Batch(true);
    }

    @Test public void nullableDiscoverySessionMustNotPreventCloseAfterResultAck() throws Exception {
        runActualPkcs12Batch(false, true);
    }

    private void runActualPkcs12Batch(boolean cleanupFails) throws Exception {
        runActualPkcs12Batch(cleanupFails, false);
    }

    @Test public void actualPkcs12WithMultipleCertificatesKeepsExplicitCertificateConsent() throws Exception {
        runActualPkcs12Batch(false, false, true);
    }

    private void runActualPkcs12Batch(boolean cleanupFails, boolean nullableDiscovery) throws Exception {
        runActualPkcs12Batch(cleanupFails, nullableDiscovery, false);
    }

    private void runActualPkcs12Batch(boolean cleanupFails, boolean nullableDiscovery, boolean multipleCertificates) throws Exception {
        Fixture fixture = new Fixture();
        Path temporaryDirectory = Files.createTempDirectory("local-signing-p12-");
        try {
            java.security.KeyPairGenerator generator = java.security.KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            java.security.KeyPair pair = generator.generateKeyPair();
            CertificateToken certificate = fixture.certificate("P12 Regression", 31, pair);
            java.security.KeyStore keyStore = java.security.KeyStore.getInstance("PKCS12");
            char[] password = new char[] {'1','2','3','4'};
            keyStore.load(null, password);
            keyStore.setKeyEntry("signing", pair.getPrivate(), password, new java.security.cert.Certificate[] {certificate.getCertificate()});
            if (multipleCertificates) {
                java.security.KeyPair otherPair = generator.generateKeyPair();
                CertificateToken otherCertificate = fixture.certificate("P12 Alternative", 32, otherPair);
                keyStore.setKeyEntry("alternative", otherPair.getPrivate(), password,
                        new java.security.cert.Certificate[] {otherCertificate.getCertificate()});
            }
            Path p12 = temporaryDirectory.resolve("regression.p12");
            try (java.io.OutputStream output = Files.newOutputStream(p12)) { keyStore.store(output, password); }
            Arrays.fill(password, '\0');
            ConfiguredKeystore configuredKeystore = new ConfiguredKeystore();
            configuredKeystore.setUrl(p12.toUri().toString());
            configuredKeystore.setType(KeystoreType.PKCS12);
            fixture.product = configuredKeystore;
            org.esupportail.esupdssclient.keystore.KeystoreProductAdapter adapter = spy(
                    new org.esupportail.esupdssclient.keystore.KeystoreProductAdapter(temporaryDirectory.toFile()));
            doReturn(List.of(configuredKeystore)).when(adapter).detectProducts();
            AtomicInteger prompts = new AtomicInteger();
            org.esupportail.esupdssclient.keystore.KeystoreProductAdapter delegate =
                    new org.esupportail.esupdssclient.keystore.KeystoreProductAdapter(temporaryDirectory.toFile());
            doAnswer(invocation -> {
                PasswordInputCallback input = invocation.getArgument(2);
                return delegate.connect(invocation.getArgument(0), invocation.getArgument(1), () -> {
                    prompts.incrementAndGet();
                    return input.getPassword();
                });
            }).when(adapter).connect(any(), same(configuredKeystore), any(PasswordInputCallback.class));
            fixture.internalAPI.registerProductAdapter(adapter);
            if (nullableDiscovery) {
                fixture.send("{\"type\":\"local_modes_request\",\"correlationId\":\"discovery-without-session\",\"sessionId\":null}");
                ExecutorService executor = (ExecutorService) field(DssClientWebSocketService.class, "signingExecutor").get(fixture.service);
                executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            }
            fixture.documents = "[" + fixture.documents.substring(1, fixture.documents.length() - 1) + ","
                    + fixture.documents.substring(1, fixture.documents.length() - 1) + "]";
            fixture.start();
            fixture.waitFx(() -> !fixture.node("#secret").isDisabled());
            fixture.onFx(() -> {
                ((PasswordField) fixture.node("#secret")).setText("1234");
                fixture.button("#sign").fire();
            });
            if (multipleCertificates) {
                fixture.waitFx(() -> fixture.node("#certificateSelect").isVisible());
                fixture.onFx(() -> {
                    assertFalse(fixture.hasMessage("certificate_response"));
                    assertTrue(fixture.button("#sign").isDisabled());
                    ((ComboBox<?>) fixture.node("#certificateSelect")).getSelectionModel().select(1);
                });
                fixture.waitFx(() -> !fixture.button("#sign").isDisabled());
                fixture.onFx(() -> {
                    assertFalse(fixture.hasMessage("certificate_response"));
                    fixture.button("#sign").fire();
                });
            }
            // Single-certificate P12: the first explicit click is sufficient, without a synthetic second click.
            fixture.waitFor(() -> fixture.hasMessage("certificate_response"));
            fixture.onFx(() -> {
                assertFalse(fixture.node("#secretArea").isManaged());
                assertTrue(fixture.node("#secret").isDisabled());
                assertTrue(fixture.button("#sign").isDisabled());
                fixture.button("#sign").fire();
            });
            assertEquals(1, fixture.countMessages("certificate_response"));
            assertEquals(1, prompts.get());
            if (cleanupFails) {
                fixture.onFx(() -> {
                    Field controllerField = field(StandaloneUIDisplay.class, "localSigningController");
                    org.esupportail.esupdssclient.view.ui.LocalSigningController controller =
                            spy((org.esupportail.esupdssclient.view.ui.LocalSigningController) controllerField.get(fixture.uiDisplay));
                    doThrow(new IllegalStateException("simulated terminal UI cleanup failure")).when(controller).cancelPending();
                    controllerField.set(fixture.uiDisplay, controller);
                });
            }
            fixture.signatureSend = new CompletableFuture<>();
            fixture.send("{\"type\":\"sign_request\",\"sessionId\":\"session\",\"correlationId\":\"sign\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"dataToSign\":[\"dW4=\",\"ZGV1eA==\"],\"digestAlgo\":\"SHA256\",\"documents\":" + fixture.documents + "}");
            fixture.waitFor(() -> fixture.hasMessage("sign_response"));
            assertEquals(1, prompts.get());
            fixture.onFx(() -> assertTrue(fixture.stage.isShowing()));
            WebSocket socket = (WebSocket) field(DssClientWebSocketService.class, "webSocket").get(fixture.service);
            fixture.signatureSend.complete(socket);
            fixture.waitFx(() -> !fixture.stage.isShowing());
            assertFalse(fixture.hasMessage("session_result_ack"));
            fixture.send("{\"type\":\"session_result\",\"sessionId\":\"session\",\"correlationId\":\"result\",\"status\":\"SUCCEEDED\",\"finalizedIndexes\":[0,1]}");
            fixture.waitFor(() -> fixture.hasMessage("session_result_ack"));
            fixture.waitFx(() -> !fixture.stage.isShowing());
        } finally {
            fixture.close();
            try (java.util.stream.Stream<Path> paths = Files.walk(temporaryDirectory)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) { Files.deleteIfExists(path); }
            }
        }
    }

    @Test public void failedSignResponseSendDoesNotPretendThatWindowWasSuccessfullyClosed() throws Exception {
        Fixture fixture = new Fixture(false, 1, false);
        try {
            fixture.start();
            fixture.waitFx(() -> !fixture.node("#secret").isDisabled());
            fixture.onFx(() -> {
                ((PasswordField) fixture.node("#secret")).setText("1234");
                fixture.button("#sign").fire();
            });
            fixture.waitFor(() -> fixture.hasMessage("certificate_response"));
            fixture.signatureSend = new CompletableFuture<>();
            fixture.send("{\"type\":\"sign_request\",\"sessionId\":\"session\",\"correlationId\":\"sign\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"dataToSign\":\"dW4=\",\"digestAlgo\":\"SHA256\",\"documents\":" + fixture.documents + "}");
            fixture.waitFor(() -> fixture.hasMessage("sign_response"));
            fixture.onFx(() -> assertTrue(fixture.stage.isShowing()));
            fixture.signatureSend.completeExceptionally(new java.io.IOException("test send failure"));
            fixture.waitFx(() -> ((Label) fixture.node("#error")).getText().equals(I18n.text("signing.local.unknown")));
            fixture.onFx(() -> {
                assertTrue(fixture.stage.isShowing());
                assertTrue(fixture.button("#sign").isDisabled());
            });
            assertFalse(fixture.hasMessage("session_result_ack"));
            Field cleaning = field(DssClientWebSocketService.class, "cleaningSession");
            assertTrue("The outcome window must retain ownership", cleaning.getBoolean(fixture.service));
            fixture.onFx(() -> fixture.button("#cancel").fire());
            fixture.waitFx(() -> !fixture.stage.isShowing());
            ExecutorService executor = (ExecutorService) field(DssClientWebSocketService.class, "signingExecutor").get(fixture.service);
            executor.submit(() -> { }).get(5, TimeUnit.SECONDS);
            assertFalse("Ownership is released after worker and window cleanup", cleaning.getBoolean(fixture.service));
        } finally { fixture.close(); }
    }

    private static void assertNoNavigation(Parent root) {
        for (javafx.scene.Node node : root.lookupAll(".button")) {
            Button button = (Button) node;
            assertNotEquals(I18n.text("button.next"), button.getText());
            assertNotEquals(I18n.text("button.back"), button.getText());
        }
    }

    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static final class Fixture implements AutoCloseable {
        private StandaloneUIDisplay uiDisplay;
        private Stage stage;
        private final InternalAPI internalAPI;
        private final DssClientWebSocketService service;
        private final SignatureTokenConnection token = mock(SignatureTokenConnection.class);
        private final DSSPrivateKeyEntry secondKey;
        private final List<JsonObject> messages = new CopyOnWriteArrayList<>();
        private CompletableFuture<WebSocket> signatureSend;
        private String documents = "[[{\"name\":\"Convention de stage.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"},{\"name\":\"Annexe pédagogique.pdf\",\"sha256\":\"" + "b".repeat(64) + "\"}]]";
        private final DssClientAssociation association = new DssClientAssociation("https://signature.universite.example", "device", "test-secret", "wss://signature.universite.example/ws");
        private Product product = new OpenSC("test", true);

        private Fixture() throws Exception { this(true, 2, false); }

        private Fixture(boolean unlockRequired, int keyCount, boolean signingPassword) throws Exception {
            onFx(() -> {
                uiDisplay = new StandaloneUIDisplay();
                stage = (Stage) field(StandaloneUIDisplay.class, "blockingStage").get(uiDisplay);
            });
            AppConfig appConfig = mock(AppConfig.class);
            when(appConfig.getConnectionsCacheMaxSize()).thenReturn(10);
            when(appConfig.isEnablePopUps()).thenReturn(true);
            when(appConfig.getApplicationName()).thenReturn("Esup-DSS-Client");
            BasicOperationFactory basicOperationFactory = new BasicOperationFactory();
            basicOperationFactory.setDisplay(uiDisplay);
            uiDisplay.setOperationFactory(basicOperationFactory);
            internalAPI = new InternalAPI(uiDisplay, null, new BasicFlowRegistry(), basicOperationFactory, appConfig);
            ProductAdapter productAdapter = mock(ProductAdapter.class);
            doReturn(List.of(product)).when(productAdapter).detectProducts();
            when(productAdapter.accept(product)).thenReturn(true);
            when(productAdapter.getConfigurationOperation(internalAPI, product)).thenReturn(factory -> new OperationResult<>(product));
            when(productAdapter.getSaveOperation(internalAPI, product)).thenReturn(factory -> new OperationResult<>(true));
            AtomicReference<EsupDSSClientPasswordInputCallback> callback = new AtomicReference<>();
            when(productAdapter.connect(eq(internalAPI), same(product), any(PasswordInputCallback.class))).thenAnswer(invocation -> {
                callback.set((EsupDSSClientPasswordInputCallback) invocation.getArgument(2));
                return token;
            });
            CertificateToken firstCertificate = certificate("Alice Martin — démonstration", 1);
            CertificateToken secondCertificate = certificate("Camille Dubois — démonstration", 2);
            DSSPrivateKeyEntry firstKey = mock(DSSPrivateKeyEntry.class);
            secondKey = mock(DSSPrivateKeyEntry.class);
            when(firstKey.getCertificate()).thenReturn(firstCertificate);
            when(secondKey.getCertificate()).thenReturn(secondCertificate);
            when(firstKey.getCertificateChain()).thenReturn(new CertificateToken[] {firstCertificate});
            when(secondKey.getCertificateChain()).thenReturn(new CertificateToken[] {secondCertificate});
            AtomicBoolean unlocked = new AtomicBoolean(!unlockRequired);
            when(token.getKeys()).thenAnswer(invocation -> {
                if (!unlocked.get()) {
                    EsupDSSClientPasswordInputCallback input = callback.get();
                    input.setPinStatus(new PinStatus(3, PinStatus.State.UNKNOWN));
                    char[] pin = input.getPassword();
                    if (!Arrays.equals(pin, new char[] {'1','2','3','4'})) {
                        Arrays.fill(pin, '\0');
                        input.retryPin(new PinStatus(2, PinStatus.State.COUNT_LOW));
                        input.setPinStatus(new PinStatus(2, PinStatus.State.COUNT_LOW));
                        pin = input.getPassword();
                    }
                    assertArrayEquals(new char[] {'1','2','3','4'}, pin);
                    Arrays.fill(pin, '\0');
                    unlocked.set(true);
                }
                                if (keyCount == 1) { return new ArrayList<>(List.of(firstKey)); }
                return new ArrayList<>(List.of(firstKey, secondKey));
            });
            when(token.sign(any(ToBeSigned.class), any(DigestAlgorithm.class), any())).thenAnswer(invocation -> {
                if (signingPassword) {
                    char[] pin = callback.get().getPassword();
                    if (!Arrays.equals(pin, new char[] {'1','2','3','4'})) {
                        Arrays.fill(pin, '\0');
                        callback.get().retryPin(new PinStatus(2, PinStatus.State.COUNT_LOW));
                        pin = callback.get().getPassword();
                    }
                    assertArrayEquals(new char[] {'1','2','3','4'}, pin);
                    Arrays.fill(pin, '\0');
                }
                return new SignatureValue(SignatureAlgorithm.RSA_SHA256, new byte[] {1,2,3});
            });
            internalAPI.registerProductAdapter(productAdapter);
            WebSocket socket = mock(WebSocket.class);
            when(socket.sendText(any(), anyBoolean())).thenAnswer(invocation -> {
                JsonObject message = JsonParser.parseString(invocation.getArgument(0).toString()).getAsJsonObject();
                messages.add(message);
                if ("sign_response".equals(message.get("type").getAsString()) && signatureSend != null) { return signatureSend; }
                return CompletableFuture.completedFuture(socket);
            });
            service = new DssClientWebSocketService(internalAPI, association, uiDisplay, new DssClientSigningCoordinator(), state -> {}, () -> {});
            field(DssClientWebSocketService.class, "webSocket").set(service, socket);
            field(DssClientWebSocketService.class, "authenticated").set(service, true);
            field(DssClientWebSocketService.class, "localSigningNegotiated").set(service, true);
        }
        private CertificateToken certificate(String name, int serial) throws Exception {
            java.security.KeyPairGenerator keyPairGenerator = java.security.KeyPairGenerator.getInstance("RSA");
            keyPairGenerator.initialize(2048);
            java.security.KeyPair keyPair = keyPairGenerator.generateKeyPair();
            return certificate(name, serial, keyPair);
        }

        private CertificateToken certificate(String name, int serial, java.security.KeyPair keyPair) throws Exception {
            org.bouncycastle.asn1.x500.X500Name issuer = new org.bouncycastle.asn1.x500.X500Name("CN=Université Exemple - tests");
            org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder builder = new org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder(
                    issuer, java.math.BigInteger.valueOf(serial), Date.from(java.time.Instant.parse("2025-01-01T00:00:00Z")),
                    Date.from(java.time.Instant.parse("2030-12-31T23:59:59Z")),
                    new org.bouncycastle.asn1.x500.X500Name("CN=" + name), keyPair.getPublic());
            builder.addExtension(org.bouncycastle.asn1.x509.Extension.keyUsage, true,
                    new org.bouncycastle.asn1.x509.KeyUsage(org.bouncycastle.asn1.x509.KeyUsage.digitalSignature
                            | org.bouncycastle.asn1.x509.KeyUsage.nonRepudiation));
            org.bouncycastle.operator.ContentSigner signer = new org.bouncycastle.operator.jcajce.JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate());
            return new CertificateToken(new org.bouncycastle.cert.jcajce.JcaX509CertificateConverter().getCertificate(builder.build(signer)));
        }

        private void start() {
            String modeId = new LocalSigningModes(internalAPI, association).id(product);
            send("{\"type\":\"certificate_request\",\"sessionId\":\"session\",\"correlationId\":\"certificate\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,\"selectedMode\":{\"inventoryId\":\"i\",\"modeId\":\"" + modeId + "\"},\"documents\":" + documents + "}");
        }
        private void send(String json) {
            try { service.onText((WebSocket) field(DssClientWebSocketService.class, "webSocket").get(service), json, true); }
            catch (Exception exception) { throw new RuntimeException(exception); }
        }
        private boolean hasMessage(String type) { return countMessages(type) > 0; }
        private long countMessages(String type) { return messages.stream().filter(message -> type.equals(message.get("type").getAsString())).count(); }
        private javafx.scene.Node node(String selector) { return stage.getScene().lookup(selector); }
        private Button button(String selector) { return (Button) node(selector); }
        private void waitFx(BooleanSupplier condition) throws Exception {
            AtomicBoolean done = new AtomicBoolean();
            waitFor(() -> {
                try { onFx(() -> {
                    if (stage.getScene().lookup("#localSigningRoot") == null && stage.isShowing()) { done.set(false); return; }
                    try { done.set(condition.getAsBoolean()); }
                    catch (NullPointerException notYetLoaded) { done.set(false); }
                }); }
                catch (Exception exception) { throw new RuntimeException(exception); }
                return done.get();
            });
        }
        private void waitFor(BooleanSupplier condition) throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline) {
                if (condition.getAsBoolean()) { return; }
                Thread.sleep(20);
            }
            fail("Timed out waiting for signing interaction; messages=" + messages.stream().map(message -> message.get("type").getAsString()).toList());
        }
        private void onFx(CheckedRunnable action) throws Exception {
            CompletableFuture<Void> done = new CompletableFuture<>();
            Platform.runLater(() -> {
                try { action.run(); done.complete(null); }
                catch (Throwable failure) { done.completeExceptionally(failure); }
            });
            done.get(10, TimeUnit.SECONDS);
        }
        private void capture(String name, boolean skip) throws Exception {
            if (skip || !Boolean.getBoolean("localSigning.capture")) { return; }
            stage.getScene().getRoot().applyCss();
            stage.getScene().getRoot().layout();
            javafx.scene.image.WritableImage snapshot = stage.getScene().snapshot(null);
            java.awt.image.BufferedImage image = new java.awt.image.BufferedImage((int) snapshot.getWidth(), (int) snapshot.getHeight(), java.awt.image.BufferedImage.TYPE_INT_ARGB);
            int[] pixels = new int[(int) snapshot.getWidth() * (int) snapshot.getHeight()];
            snapshot.getPixelReader().getPixels(0, 0, image.getWidth(), image.getHeight(), javafx.scene.image.PixelFormat.getIntArgbInstance(), pixels, 0, image.getWidth());
            image.setRGB(0, 0, image.getWidth(), image.getHeight(), pixels, 0, image.getWidth());
            Path directory = Paths.get("docs", "captures");
            Files.createDirectories(directory);
            javax.imageio.ImageIO.write(image, "png", directory.resolve(name + ".png").toFile());
        }
        @Override public void close() throws Exception {
            service.stop();
            ExecutorService executor = (ExecutorService) field(DssClientWebSocketService.class, "signingExecutor").get(service);
            executor.awaitTermination(5, TimeUnit.SECONDS);
            onFx(() -> uiDisplay.finishDssClientSigningSession());
        }
    }
    private static boolean isInside(javafx.scene.Node node, Parent parent) {
        javafx.scene.Node current = node;
        while (current != null) {
            if (current == parent) { return true; }
            current = current.getParent();
        }
        return false;
    }
    private interface CheckedRunnable { void run() throws Exception; }
}
