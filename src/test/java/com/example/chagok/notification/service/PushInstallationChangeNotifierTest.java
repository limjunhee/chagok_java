package com.example.chagok.notification.service;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

import com.example.chagok.notification.sse.SseService;

class PushInstallationChangeNotifierTest {

    private final SseService sse = mock(SseService.class);
    private final PushInstallationChangeNotifier notifier = new PushInstallationChangeNotifier(sse);

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void waitsForTheMutationToCommitBeforeRequestingARefresh() {
        TransactionSynchronizationManager.initSynchronization();

        notifier.changed();

        verifyNoInteractions(sse);
        TransactionSynchronizationUtils.triggerAfterCommit();
        verify(sse).broadcast("push-installations-changed", "changed");
    }

    @Test
    void rolledBackMutationsDoNotRequestARefresh() {
        TransactionSynchronizationManager.initSynchronization();

        notifier.changed();
        TransactionSynchronizationUtils.triggerAfterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);

        verifyNoInteractions(sse);
    }

    @Test
    void signalsImmediatelyWhenTheRepositoryTransactionHasAlreadyCommitted() {
        notifier.changed();

        verify(sse).broadcast("push-installations-changed", "changed");
    }
}
