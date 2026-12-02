package com.moneyup.backend.service;

import com.moneyup.backend.PlaidConnection;
import com.moneyup.backend.Repository.PlaidConnectionRepository;
import com.plaid.client.model.ItemWebhookUpdateRequest;
import com.plaid.client.request.PlaidApi;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.stereotype.Component;
import retrofit2.Response;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Operator-only one-shot: with --moneyup.sync-all=true, re-point every item's webhook, sync all, then exit. */
@Component
@ConditionalOnProperty(name = "moneyup.sync-all", havingValue = "true")
public class SyncAllRunner implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(SyncAllRunner.class);
    private static final Pattern PLAID_ERROR = Pattern.compile("\"error_(type|code)\"\\s*:\\s*\"([A-Z_]+)\"");

    private final PlaidConnectionRepository connections;
    private final TransactionSyncService syncService;
    private final PlaidApi plaidClient;
    private final TextEncryptor tokenEncryptor;
    private final ConfigurableApplicationContext context;
    private final String webhookUrl;

    public SyncAllRunner(PlaidConnectionRepository connections, TransactionSyncService syncService,
                         PlaidApi plaidClient, TextEncryptor tokenEncryptor, ConfigurableApplicationContext context,
                         @Value("${plaid.webhook}") String webhookUrl) {
        this.connections = connections;
        this.syncService = syncService;
        this.plaidClient = plaidClient;
        this.tokenEncryptor = tokenEncryptor;
        this.context = context;
        this.webhookUrl = webhookUrl;
    }

    @Override
    public void run(ApplicationArguments args) {
        int code = syncAll();
        System.exit(SpringApplication.exit(context, () -> code));
    }

    /** Returns the process exit code: 0 if every connection succeeded, 1 otherwise. */
    int syncAll() {
        var all = connections.findAll();
        int failed = 0;
        for (PlaidConnection connection : all) {
            boolean ok = true;
            try {
                updateWebhook(connection);
            } catch (IOException | RuntimeException e) {
                log.error("Webhook update failed for connection {}: {}", connection.getId(), e.getMessage(), e);
                ok = false; // still try the sync
            }
            try {
                syncService.syncTransactions(connection);
            } catch (IOException | RuntimeException e) {
                log.error("Sync failed for connection {}: {}", connection.getId(), e.getMessage(), e);
                ok = false;
            }
            if (!ok) failed++;
        }
        log.info("Sync-all finished: connections={}, synced={}, failed={}", all.size(), all.size() - failed, failed);
        return failed == 0 ? 0 : 1;
    }

    private void updateWebhook(PlaidConnection connection) throws IOException {
        Response<?> response = plaidClient.itemWebhookUpdate(new ItemWebhookUpdateRequest()
                .accessToken(tokenEncryptor.decrypt(connection.getAccessTokenEncrypted()))
                .webhook(webhookUrl)).execute();
        if (response.isSuccessful()) return;
        StringBuilder detail = new StringBuilder();
        if (response.errorBody() != null) {
            Matcher m = PLAID_ERROR.matcher(response.errorBody().string());
            while (m.find()) detail.append(' ').append(m.group(1)).append('=').append(m.group(2));
        }
        throw new IOException("Plaid HTTP " + response.code() + detail);
    }
}
