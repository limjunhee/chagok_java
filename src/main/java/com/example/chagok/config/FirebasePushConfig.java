package com.example.chagok.config;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.FirebaseMessaging;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.util.Optional;

@Slf4j
@Configuration(proxyBeanMethods = false)
public class FirebasePushConfig {

    @Bean(destroyMethod = "delete")
    @Nullable FirebaseApp pushFirebaseApp(@Value("${app.push.firebase.project-id:}") String projectId) {
        if (projectId.isBlank()) {
            return null;
        }

        try {
            FirebaseOptions options = FirebaseOptions.builder()
                    .setProjectId(projectId.trim())
                    .setCredentials(GoogleCredentials.getApplicationDefault())
                    .setConnectTimeout(5_000)
                    .setReadTimeout(10_000)
                    .setWriteTimeout(5_000)
                    .build();
            return FirebaseApp.initializeApp(options, "chagok-member-push");
        } catch (IOException e) {
            log.warn("Member push is disabled because Firebase Application Default Credentials could not be loaded");
            return null;
        }
    }

    @Bean
    @Nullable FirebaseMessaging pushFirebaseMessaging(Optional<FirebaseApp> pushFirebaseApp) {
        return pushFirebaseApp.map(FirebaseMessaging::getInstance).orElse(null);
    }
}
