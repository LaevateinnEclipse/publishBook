package com.ghost.publishing.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "ghost")
public record GhostProps(String masterKey, String uploadsDir, String backupDir, String pgBin,
                         String dbHost, int dbPort, String dbName, String dbUser, String dbPassword,
                         int backupKeepDays, boolean demoData, String demoPassword,
                         String adminEmail, String adminPassword) {
}
