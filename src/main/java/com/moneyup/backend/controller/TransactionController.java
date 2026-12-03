package com.moneyup.backend.controller;

import com.moneyup.backend.PlaidConnection;
import com.moneyup.backend.Repository.PlaidConnectionRepository;
import com.moneyup.backend.dto.AllTransactionResponse;
import com.moneyup.backend.dto.PlaidWebhookRequest;
import com.moneyup.backend.service.PlaidService;
import com.moneyup.backend.service.PlaidWebhookVerificationService;
import com.moneyup.backend.service.TransactionService;
import com.moneyup.backend.service.TransactionSyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.List;

@RestController
public class TransactionController {
    private static final Logger log = LoggerFactory.getLogger(TransactionController.class);

    private final TransactionService transactionService;
    private final PlaidConnectionRepository plaidConnectionRepository;
    private final TransactionSyncService transactionSyncService;
    private final PlaidWebhookVerificationService webhookVerificationService;
    private final PlaidService plaidService;
    private final JsonMapper jsonMapper;

    public TransactionController(TransactionService transactionService, PlaidConnectionRepository plaidConnectionRepository,
                                 TransactionSyncService transactionSyncService,
                                 PlaidWebhookVerificationService webhookVerificationService, PlaidService plaidService,
                                 JsonMapper jsonMapper) {
        this.transactionService = transactionService;
        this.plaidConnectionRepository = plaidConnectionRepository;
        this.transactionSyncService = transactionSyncService;
        this.webhookVerificationService = webhookVerificationService;
        this.plaidService = plaidService;
        this.jsonMapper = jsonMapper;
    }

    @GetMapping("/api/transactions")
    public ResponseEntity<List<AllTransactionResponse>> getTransaction(Authentication authentication) {
        return ResponseEntity.ok()
                .body(transactionService.getTransactions(authentication.getName()));

    }

    @PostMapping("/api/plaid/webhook")
    public ResponseEntity<Void> updateTransactions(
            @RequestHeader(value = "Plaid-Verification", required = false) String token,
            @RequestBody byte[] rawBody) {
        try {
            if (!webhookVerificationService.verify(token, rawBody)) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
            }
        } catch (IOException exception) {
            log.error("Could not retrieve the Plaid webhook verification key", exception);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }

        PlaidWebhookRequest webhook;
        try {
            webhook = jsonMapper.readValue(rawBody, PlaidWebhookRequest.class);
        } catch (JacksonException exception) {
            return ResponseEntity.badRequest().build();
        }
        if (webhook == null || webhook.webhookType() == null || webhook.webhookCode() == null) {
            return ResponseEntity.badRequest().build();
        }

        if ("ITEM".equals(webhook.webhookType())) {
            recordItemStatus(webhook);
            return ResponseEntity.noContent().build();
        }
        if (!"TRANSACTIONS".equals(webhook.webhookType())
                || !"SYNC_UPDATES_AVAILABLE".equals(webhook.webhookCode())) {
            return ResponseEntity.noContent().build();
        }
        if (webhook.itemId() == null || webhook.itemId().isBlank()) {
            return ResponseEntity.badRequest().build();
        }

        PlaidConnection connection = plaidConnectionRepository.findByItemId(webhook.itemId()).orElse(null);
        if (connection != null) {
            try {
                transactionSyncService.syncTransactions(connection);
                plaidService.refreshAccountsAfterSync(connection.getId()); // @Async: replies to Plaid without waiting
            } catch (IOException exception) {
                log.error("Could not sync transactions for a verified Plaid webhook", exception);
                return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
            }
        }
        return ResponseEntity.noContent().build();
    }

    // Constant log messages: Sentry receives only the template.
    private void recordItemStatus(PlaidWebhookRequest webhook) {
        if (webhook.itemId() == null) return;
        PlaidConnection connection = plaidConnectionRepository.findByItemId(webhook.itemId()).orElse(null);
        if (connection == null) return;

        switch (webhook.webhookCode()) {
            case "ERROR" -> {
                String code = webhook.error() == null ? null : webhook.error().errorCode();
                if (code == null) return;
                plaidConnectionRepository.setErrorCode(connection.getId(), code);
                if ("ITEM_LOGIN_REQUIRED".equals(code)) {
                    log.error("A bank connection needs its owner to log in again: {}", connection.getId());
                } else {
                    log.error("Plaid reported a bank connection error: {} {}", connection.getId(), code);
                }
            }
            case "PENDING_EXPIRATION", "PENDING_DISCONNECT" -> {
                plaidConnectionRepository.setErrorCode(connection.getId(), webhook.webhookCode());
                log.error("A bank connection will stop working unless its owner reconnects: {}", connection.getId());
            }
            case "LOGIN_REPAIRED" -> plaidConnectionRepository.setErrorCode(connection.getId(), null);
            default -> { }
        }
    }

}
