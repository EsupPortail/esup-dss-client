package org.esupportail.esupdssclient.flow;

import org.esupportail.esupdssclient.api.AppConfig;
import org.esupportail.esupdssclient.api.EsupDSSClientAPI;
import org.esupportail.esupdssclient.api.Execution;
import org.esupportail.esupdssclient.api.PinRetryException;
import org.esupportail.esupdssclient.api.flow.Operation;
import org.esupportail.esupdssclient.api.flow.OperationFactory;
import org.esupportail.esupdssclient.view.core.UIDisplay;
import org.esupportail.esupdssclient.view.core.UIOperation;
import org.junit.Test;

import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.*;

public class PinRetryFeedbackTest {
    @Test
    public void reportsPinLimitWithoutGenericIncidentDialogEvenWhenWrapped() {
        EsupDSSClientAPI api = mock(EsupDSSClientAPI.class);
        AppConfig config = new AppConfig();
        config.setApplicationName("Esup-DSS-Client");
        config.setEnablePopUps(true);
        config.setEnableIncidentReport(true);
        when(api.getAppConfig()).thenReturn(config);
        OperationFactory factory = mock(OperationFactory.class);
        Operation<?> message = mock(Operation.class);
        doReturn(message).when(factory).getOperation(UIOperation.class, "/fxml/message.fxml",
                "signing.pin.too_many", "Esup-DSS-Client");
        Flow<Void, Void> flow = new Flow<Void, Void>(mock(UIDisplay.class), api) {
            @Override
            protected Execution<Void> process(EsupDSSClientAPI currentApi, Void input) {
                return null;
            }
        };
        flow.setOperationFactory(factory);
        Exception failure = new Exception(new PinRetryException("signing.pin.too_many", new Exception()));
        assertSame(failure, flow.handleException(failure));
        verify(factory).getOperation(UIOperation.class, "/fxml/message.fxml", "signing.pin.too_many", "Esup-DSS-Client");
        verifyNoMoreInteractions(factory);
        verify(message).perform();
    }
}
