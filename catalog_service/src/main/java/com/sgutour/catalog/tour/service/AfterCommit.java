package com.sgutour.catalog.tour.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Slf4j
public final class AfterCommit {

    private AfterCommit() {}

    public static void run(Runnable action, String failureMessage) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            runSafely(action, failureMessage);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                runSafely(action, failureMessage);
            }
        });
    }

    public static void onRollback(String message) {
        onRollback(null, message);
    }

    public static void onRollback(Runnable recovery, String failureMessage) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_ROLLED_BACK) {
                    return;
                }
                if (recovery == null) {
                    log.warn(failureMessage);
                } else {
                    runSafely(recovery, failureMessage);
                }
            }
        });
    }

    private static void runSafely(Runnable action, String failureMessage) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            log.warn("{}: {}", failureMessage, failure.toString());
        }
    }
}
