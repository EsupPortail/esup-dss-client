package org.esupportail.esupdssclient.flow;

import eu.europa.esig.dss.enumerations.SignatureAlgorithm;
import eu.europa.esig.dss.model.x509.CertificateToken;
import eu.europa.esig.dss.token.DSSPrivateKeyEntry;
import eu.europa.esig.dss.token.SignatureTokenConnection;
import org.esupportail.esupdssclient.api.*;
import org.esupportail.esupdssclient.api.flow.*;
import org.esupportail.esupdssclient.flow.operation.*;
import org.esupportail.esupdssclient.view.core.UIDisplay;
import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class GetCertificateFlowTest {

    @Test
    public void retainsConnectionAfterSuccessfulSelection() throws Exception {
        runSelection(false, BasicOperationStatus.SUCCESS, false);
    }

    @Test
    public void closesConnectionWhenRequested() throws Exception {
        runSelection(true, BasicOperationStatus.SUCCESS, true);
    }

    @Test
    public void closesConnectionOnCancelledSelectionEvenWithRetention() throws Exception {
        runSelection(false, BasicOperationStatus.USER_CANCEL, true);
    }

    @Test
    public void closesConnectionOnFailedSelectionEvenWithRetention() throws Exception {
        runSelection(false, BasicOperationStatus.EXCEPTION, true);
    }

    @Test
    public void explicitProductTakesPrecedenceOverApplicationDefault() throws Exception {
        runSelection(false, BasicOperationStatus.SUCCESS, false, true);
    }

    private void runSelection(boolean closeToken, BasicOperationStatus selectionStatus, boolean closed) throws Exception {
        runSelection(closeToken, selectionStatus, closed, false);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void runSelection(boolean closeToken, BasicOperationStatus selectionStatus, boolean closed, boolean explicitProduct) throws Exception {
        EsupDSSClientAPI api = mock(EsupDSSClientAPI.class);
        AppConfig appConfig = mock(AppConfig.class);
        ConfiguredKeystore configuredKeystore = new ConfiguredKeystore();
        configuredKeystore.setType(KeystoreType.PKCS12);
        when(api.getAppConfig()).thenReturn(appConfig);
        when(appConfig.getDefaultProduct()).thenReturn(configuredKeystore);
        SignatureTokenConnection signatureTokenConnection = mock(SignatureTokenConnection.class);
        ProductAdapter productAdapter = mock(ProductAdapter.class);
        DSSPrivateKeyEntry key = mock(DSSPrivateKeyEntry.class);
        CertificateToken certificateToken = mock(CertificateToken.class);
        when(key.getCertificate()).thenReturn(certificateToken);
        when(certificateToken.getSignatureAlgorithm()).thenReturn(SignatureAlgorithm.RSA_SHA256);
        TokenId tokenId = new TokenId();
        Map<TokenOperationResultKey, Object> values = new HashMap<>();
        values.put(TokenOperationResultKey.TOKEN_ID, tokenId);
        values.put(TokenOperationResultKey.SELECTED_PRODUCT, configuredKeystore);
        values.put(TokenOperationResultKey.SELECTED_PRODUCT_ADAPTER, productAdapter);
        values.put(TokenOperationResultKey.ADVANCED_CREATION, false);
        OperationFactory operationFactory = mock(OperationFactory.class);
        when(operationFactory.getOperation(any(), any(Object[].class))).thenAnswer(invocation -> {
            Class<?> type = invocation.getArgument(0);
            OperationResult result = new OperationResult(BasicOperationStatus.SUCCESS);
            if (type == GetMatchingProductAdaptersOperation.class || type == ConfigureProductOperation.class) {
                result = new OperationResult(Arrays.asList(mock(Match.class)));
            } else if (type == CreateTokenOperation.class) {
                result = new OperationResult(values);
            } else if (type == GetTokenConnectionOperation.class) {
                result = new OperationResult(signatureTokenConnection);
            } else if (type == SelectPrivateKeyOperation.class) {
                if (selectionStatus == BasicOperationStatus.SUCCESS) {
                    result = new OperationResult(key);
                } else if (selectionStatus == BasicOperationStatus.EXCEPTION) {
                    result = new OperationResult(new IllegalStateException("selection failed"));
                } else {
                    result = new OperationResult(selectionStatus);
                }
            }
            Operation operation = mock(Operation.class);
            when(operation.perform()).thenReturn(result);
            return operation;
        });
        GetCertificateFlow flow = new GetCertificateFlow(mock(UIDisplay.class), api);
        flow.setOperationFactory(operationFactory);
        GetCertificateRequest request = new GetCertificateRequest();
        request.setCloseToken(closeToken);
        if (explicitProduct) { request.setSelectedProduct(configuredKeystore); }
        Execution<GetCertificateResponse> execution;
        try {
            execution = flow.process(api, request);
        } catch (IllegalStateException e) {
            assertEquals(BasicOperationStatus.EXCEPTION, selectionStatus);
            verify(signatureTokenConnection).close();
            return;
        }
        assertEquals(selectionStatus == BasicOperationStatus.SUCCESS, execution.isSuccess());
        if (explicitProduct) { verify(appConfig, never()).getDefaultProduct(); }
        if (closed) {
            verify(signatureTokenConnection).close();
        } else {
            verify(signatureTokenConnection, never()).close();
            assertSame(tokenId, execution.getResponse().getTokenId());
        }
    }
}
