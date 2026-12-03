package com.moneyup.backend;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "plaid_connection")
public class PlaidConnection {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Getter
    @Setter
    private UUID id;

    @Getter
    @Setter
    @Column(name = "user_id",  nullable = false)
    private UUID userId;

    @Getter
    @Setter
    @Column(name = "item_id", nullable = false)
    private String itemId;

    @Getter
    @Setter
    @Column(name = "access_token_encrypted", nullable = false)
    private String accessTokenEncrypted;

    @Getter
    @Setter
    @Column(name = "institution_id", columnDefinition = "text")
    private String institutionId;

    @Getter
    @Setter
    @Column(name = "institution_name", columnDefinition = "text")
    private String institutionName;

    @Getter
    @Setter
    @Column(name = "accounts_last_fetched_at")
    private Instant accountsLastFetchedAt;

    @Column(name = "cursor")
    @Getter
    @Setter
    private String cursor;

    /** Plaid code for a login or account problem; null when healthy. */
    @Getter
    @Setter
    @Column(name = "error_code", columnDefinition = "text")
    private String errorCode;

    @Getter
    @Setter
    @Column(name = "transactions_synced_at")
    private Instant transactionsSyncedAt;

    @Getter
    @Setter
    @Column(name = "transactions_failed_at")
    private Instant transactionsFailedAt;
}
