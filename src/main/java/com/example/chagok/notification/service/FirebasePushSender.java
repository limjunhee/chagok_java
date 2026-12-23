package com.example.chagok.notification.service;

import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class FirebasePushSender {

    private final Optional<FirebaseMessaging> firebaseMessaging;

    public boolean isEnabled() {
        return firebaseMessaging.isPresent();
    }

    public SendResult send(Message message) {
        if (firebaseMessaging.isEmpty()) {
            return SendResult.DISABLED;
        }

        try {
            firebaseMessaging.get().send(message);
            return SendResult.ACCEPTED;
        } catch (FirebaseMessagingException e) {
            SendResult result = classifyFailure(e);
            if (result != SendResult.UNREGISTERED) {
                log.warn("FCM send returned {} (messaging code={}, error code={})",
                        result, e.getMessagingErrorCode(), e.getErrorCode());
            }
            return result;
        }
    }

    private SendResult classifyFailure(FirebaseMessagingException failure) {
        return switch (failure.getMessagingErrorCode()) {
            case UNREGISTERED -> SendResult.UNREGISTERED;
            case QUOTA_EXCEEDED, INTERNAL, UNAVAILABLE -> SendResult.TEMPORARY_FAILURE;
            case null -> switch (failure.getErrorCode()) {
                case DEADLINE_EXCEEDED, INTERNAL, RESOURCE_EXHAUSTED,
                     UNAVAILABLE, UNKNOWN -> SendResult.TEMPORARY_FAILURE;
                default -> SendResult.FAILED;
            };
            default -> SendResult.FAILED;
        };
    }

    public enum SendResult {
        ACCEPTED,
        UNREGISTERED,
        TEMPORARY_FAILURE,
        FAILED,
        DISABLED
    }
}
