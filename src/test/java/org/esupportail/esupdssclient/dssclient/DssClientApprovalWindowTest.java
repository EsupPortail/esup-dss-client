package org.esupportail.esupdssclient.dssclient;

import javafx.application.Platform;
import javafx.stage.Stage;
import org.junit.BeforeClass;
import org.junit.Test;
import java.lang.reflect.Field;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

public class DssClientApprovalWindowTest {
    @BeforeClass
    public static void startJavaFx() throws Exception {
        CompletableFuture<Void> started = new CompletableFuture<>();
        Runnable ready = () -> {
            Platform.setImplicitExit(false);
            started.complete(null);
        };
        try {
            Platform.startup(ready);
        } catch (IllegalStateException alreadyStarted) {
            Platform.runLater(ready);
        }
        started.get(10, TimeUnit.SECONDS);
    }

    @Test
    public void closesOnlyCodeAndReleasesStageOnUiThread() throws Exception {
        DssClientPromptWindow code = new DssClientPromptWindow();
        DssClientPromptWindow other = new DssClientPromptWindow();
        DssClientPromptWindow information = new DssClientPromptWindow();
        java.util.concurrent.atomic.AtomicInteger hidden = new java.util.concurrent.atomic.AtomicInteger();
        code.setOnApprovalHidden(() -> {
            assertTrue(Platform.isFxApplicationThread());
            hidden.incrementAndGet();
        });
        code.showApprovalCode("title", "message", "123456", "details");
        other.showApprovalCode("title", "message", "654321", "details");
        information.showInformation("title", "message");
        onFx(() -> assertTrue(stage(code).isShowing()));
        code.closeApprovalCode();
        code.closeApprovalCode();
        information.closeApprovalCode();
        onFx(() -> {
            assertNull(stage(code));
            assertEquals(1, hidden.get());
            assertTrue(stage(other).isShowing());
            assertTrue(stage(information).isShowing());
            stage(other).hide();
            stage(information).hide();
        });
        other.closeApprovalCode();
        onFx(() -> assertNull(stage(other)));
    }

    private static Stage stage(DssClientPromptWindow window) throws Exception {
        Field field = DssClientPromptWindow.class.getDeclaredField("stage");
        field.setAccessible(true);
        return (Stage) field.get(window);
    }

    private static void onFx(CheckedRunnable action) throws Exception {
        CompletableFuture<Void> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                action.run();
                result.complete(null);
            } catch (Throwable error) {
                result.completeExceptionally(error);
            }
        });
        result.get(15, TimeUnit.SECONDS);
    }

    private interface CheckedRunnable {
        void run() throws Exception;
    }
}
