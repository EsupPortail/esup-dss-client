package org.esupportail.esupdssclient.dssclient;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import eu.europa.esig.dss.enumerations.EncryptionAlgorithm;
import eu.europa.esig.dss.model.x509.CertificateToken;
import org.esupportail.esupdssclient.EsupDSSClientLauncher;
import org.esupportail.esupdssclient.InternalAPI;
import org.esupportail.esupdssclient.StandaloneUIDisplay;
import org.esupportail.esupdssclient.api.*;
import org.esupportail.esupdssclient.api.flow.*;
import org.esupportail.esupdssclient.flow.Flow;
import org.esupportail.esupdssclient.flow.FlowRegistry;
import org.junit.BeforeClass;
import org.junit.Test;

import java.lang.reflect.Field;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class DssClientSecretContextTest {
    @BeforeClass
    public static void startToolkit() throws Exception {
        DssClientAccessibilityTest.startToolkit();
    }

    @Test
    public void propagatesAcrossExecutorsAndNotifiesOnceBeforeCertificateResponse() throws Exception {
        checkContext(Outcome.SUCCESS);
    }

    @Test
    public void cancellationRejectsLateCallbackAndCleansWorkerContext() throws Exception {
        checkContext(Outcome.CANCEL);
    }

    @Test
    public void failureCleansWorkerContext() throws Exception {
        checkContext(Outcome.ERROR);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void checkContext(Outcome outcome) throws Exception {
        AppConfig appConfig = new AppConfig();
        appConfig.setApplicationName("Esup-DSS-Client");
        Field configField = field(EsupDSSClientLauncher.class, "config");
        Object previousConfig = configField.get(null);
        configField.set(null, appConfig);
        // Bypass the window-creating constructor, but exercise the real thread-local
        // accessors and the real FlowPasswordCallback.getPassword().
        StandaloneUIDisplay uiDisplay = mock(StandaloneUIDisplay.class);
        field(StandaloneUIDisplay.class, "dssClientPasswordRequested").set(uiDisplay, new ThreadLocal<Runnable>());
        when(uiDisplay.getDssClientPasswordRequested()).thenCallRealMethod();
        when(uiDisplay.getPasswordInputCallback()).thenCallRealMethod();
        AtomicReference<Thread> installingThread = new AtomicReference<>();
        AtomicReference<Runnable> savedCallback = new AtomicReference<>();
        doAnswer(invocation -> {
            Runnable callback = invocation.getArgument(0);
            if (callback != null && !InternalAPI.EXECUTOR_THREAD_GROUP.equals(Thread.currentThread().getThreadGroup())) {
                installingThread.set(Thread.currentThread());
                savedCallback.set(callback);
            }
            return invocation.callRealMethod();
        }).when(uiDisplay).setDssClientPasswordRequested(any());
        when(uiDisplay.confirmLocalSigning()).thenReturn(true);
        OperationFactory operationFactory = mock(OperationFactory.class);
        Operation operation = mock(Operation.class);
        when(operationFactory.getOperation(any(), any(Object[].class))).thenReturn(operation);
        when(operation.perform()).thenReturn(new OperationResult<>(new char[0]));
        field(StandaloneUIDisplay.class, "operationFactory").set(uiDisplay, operationFactory);
        FlowRegistry flowRegistry = mock(FlowRegistry.class);
        InternalAPI internalAPI = new InternalAPI(uiDisplay, null, flowRegistry, operationFactory, appConfig);
        ProductAdapter productAdapter = mock(ProductAdapter.class);
        OpenSC product = new OpenSC("test", true);
        doReturn(List.of(product)).when(productAdapter).detectProducts();
        internalAPI.registerProductAdapter(productAdapter);
        DssClientAssociation association = new DssClientAssociation("https://signature.example.org", "device",
                "test-association", "wss://signature.example.org/ws");
        DssClientWebSocketService service = new DssClientWebSocketService(internalAPI, association, uiDisplay,
                new DssClientSigningCoordinator(), status -> {}, () -> {});
        WebSocket webSocket = mock(WebSocket.class);
        List<JsonObject> messages = Collections.synchronizedList(new ArrayList<>());
        when(webSocket.sendText(any(CharSequence.class), anyBoolean())).thenAnswer(invocation -> {
            messages.add(JsonParser.parseString(invocation.getArgument(0).toString()).getAsJsonObject());
            return CompletableFuture.completedFuture(webSocket);
        });
        field(DssClientWebSocketService.class, "webSocket").set(service, webSocket);
        field(DssClientWebSocketService.class, "authenticated").set(service, true);
        field(DssClientWebSocketService.class, "localSigningNegotiated").set(service, true);
        AtomicReference<Thread> passwordThread = new AtomicReference<>();
        AtomicReference<Thread> nextRequestThread = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean nextRequest = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicBoolean followingWssRequest = new java.util.concurrent.atomic.AtomicBoolean();
        CertificateToken certificateToken = mock(CertificateToken.class);
        when(certificateToken.getEncoded()).thenReturn(new byte[0]);
        GetCertificateResponse response = new GetCertificateResponse();
        response.setCertificate(certificateToken);
        response.setCertificateChain(new CertificateToken[0]);
        response.setEncryptionAlgorithm(EncryptionAlgorithm.RSA);
        doAnswer(invocation -> new Flow<GetCertificateRequest, GetCertificateResponse>(uiDisplay, internalAPI) {
            @Override
            protected Execution<GetCertificateResponse> process(EsupDSSClientAPI api, GetCertificateRequest request) {
                if (nextRequest.get()) {
                    nextRequestThread.set(Thread.currentThread());
                    if (!followingWssRequest.get()) {
                        assertNull("No callback may leak into the next request", uiDisplay.getDssClientPasswordRequested());
                    }
                    uiDisplay.getPasswordInputCallback().getPassword();
                    return new Execution<>(response);
                }
                passwordThread.set(Thread.currentThread());
                if (outcome == Outcome.CANCEL) {
                    service.onText(webSocket, "{\"type\":\"cancel_session\",\"sessionId\":\"session-1\"}", true);
                }
                uiDisplay.getPasswordInputCallback().getPassword();
                uiDisplay.getPasswordInputCallback().getPassword();
                if (outcome == Outcome.ERROR) {
                    throw new IllegalStateException("simulated certificate failure");
                }
                if (outcome == Outcome.CANCEL) {
                    return new Execution<>(BasicOperationStatus.USER_CANCEL);
                }
                assertFalse(request.isCloseToken());
                return new Execution<>(response);
            }
        }).when(flowRegistry).getFlow(eq(FlowRegistry.CERTIFICATE_FLOW), same(uiDisplay), same(internalAPI));
        try {
            String certificateRequest = "{\"type\":\"certificate_request\",\"sessionId\":\"session-1\","
                    + "\"correlationId\":\"certificate-1\",\"serverTimeEpochMs\":1000,\"deadlineEpochMs\":301000,"
                    + "\"documents\":[[{\"name\":\"document.pdf\",\"sha256\":\"" + "a".repeat(64) + "\"}]]}";
            JsonObject requestMessage = JsonParser.parseString(certificateRequest).getAsJsonObject();
            JsonObject mode = new JsonObject();
            mode.addProperty("inventoryId", "fixture-inventory");
            mode.addProperty("modeId", new LocalSigningModes(internalAPI, association).id(product));
            requestMessage.add("selectedMode", mode);
            certificateRequest = requestMessage.toString();
            service.onText(webSocket, certificateRequest, true);
            ExecutorService signingExecutor = (ExecutorService) field(DssClientWebSocketService.class, "signingExecutor").get(service);
            signingExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertNotNull(installingThread.get());
            assertNotNull(passwordThread.get());
            assertNotSame(installingThread.get(), passwordThread.get());
            assertEquals(InternalAPI.EXECUTOR_THREAD_GROUP, passwordThread.get().getThreadGroup());
            List<JsonObject> notifications = new ArrayList<>();
            int secretIndex = -1;
            int certificateIndex = -1;
            for (int index = 0; index < messages.size(); index++) {
                JsonObject message = messages.get(index);
                if (message.has("phase") && "unlocking".equals(message.get("phase").getAsString())) {
                    notifications.add(message);
                    secretIndex = index;
                    assertEquals("workflow_progress", message.get("type").getAsString());
                    assertEquals("session-1", message.get("sessionId").getAsString());
                    assertEquals("certificate-1", message.get("correlationId").getAsString());
                    assertEquals(4, message.size());
                }
                if ("certificate_response".equals(message.get("type").getAsString())) {
                    certificateIndex = index;
                }
            }
            if (outcome == Outcome.CANCEL) {
                assertTrue(notifications.isEmpty());
            } else {
                assertEquals(1, notifications.size());
            }
            if (outcome == Outcome.SUCCESS) {
                assertTrue(secretIndex >= 0 && certificateIndex > secretIndex);
            } else {
                assertEquals(-1, certificateIndex);
            }
            int messageCount = messages.size();
            savedCallback.get().run();
            assertEquals(messageCount, messages.size());
            // Reuse the actual InternalAPI worker without a WSS context. This also
            // checks cleanup after both an exception and a cancellation.
            nextRequest.set(true);
            assertTrue(internalAPI.getCertificate(new GetCertificateRequest()).isSuccess());
            assertSame(passwordThread.get(), nextRequestThread.get());

            service.onText(webSocket, "{\"type\":\"cancel_session\",\"sessionId\":\"session-1\"}", true);
            signingExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            followingWssRequest.set(true);
            service.onText(webSocket, certificateRequest.replace("session-1", "session-2")
                    .replace("certificate-1", "certificate-2"), true);
            signingExecutor.submit(() -> {}).get(5, TimeUnit.SECONDS);
            assertSame(passwordThread.get(), nextRequestThread.get());
            int followingNotifications = 0;
            for (JsonObject message : messages) {
                if (message.has("phase") && "unlocking".equals(message.get("phase").getAsString())
                        && "session-2".equals(message.get("sessionId").getAsString())) {
                    followingNotifications++;
                    assertEquals("certificate-2", message.get("correlationId").getAsString());
                }
            }
            assertEquals(1, followingNotifications);
        } finally {
            service.stop();
            ((ExecutorService) field(InternalAPI.class, "executor").get(internalAPI)).shutdownNow();
            configField.set(null, previousConfig);
        }
    }

    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private enum Outcome {
        SUCCESS, CANCEL, ERROR
    }
}
