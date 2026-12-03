package com.moneyup.backend.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.moneyup.backend.PlaidConnection;
import com.moneyup.backend.Repository.PlaidConnectionRepository;
import com.moneyup.backend.Repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;

/**
 * Per-user cache for read-heavy pages. The key includes the synced-data version, so Plaid syncs invalidate it on
 * their own; writes call {@link #evict}. shortcut: in-process, single instance only; use a shared store if scaled out.
 */
@Component
public class DataCache {
    private final UserRepository users;
    private final PlaidConnectionRepository connections;
    // Short expiry bounds how long a read that raced a write can keep an old answer; size is entries, not bytes.
    private final Cache<List<String>, Object> cache = Caffeine.newBuilder()
            .maximumSize(500).expireAfterWrite(Duration.ofMinutes(2)).build();

    public DataCache(UserRepository users, PlaidConnectionRepository connections) {
        this.users = users;
        this.connections = connections;
    }

    /** Opaque token that changes when this user's synced data changes. */
    public String version(String username) {
        var user = users.findByUsername(username).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please log in again."));
        List<String> parts = connections.findAllByUserId(user.getId()).stream()
                .sorted(Comparator.comparing((PlaidConnection c) -> c.getId().toString()))
                .map(c -> c.getId() + "|" + c.getCursor() + "|" + c.getAccountsLastFetchedAt()
                        + "|" + c.getErrorCode() + "|" + c.getTransactionsFailedAt())
                .toList();
        return Integer.toHexString(parts.hashCode()); // shortcut: 32-bit hash, a collision only serves one stale page
    }

    /** {@code page} must also encode anything else the result depends on (ids, the current date). */
    @SuppressWarnings("unchecked")
    public <T> T get(String username, String page, Supplier<T> loader) {
        return (T) cache.get(List.of(username, version(username), page), key -> loader.get());
    }

    /** Drops the user's cached pages; after commit when inside a transaction, so readers can't re-cache old data. */
    public void evict(String username) {
        Runnable drop = () -> cache.asMap().keySet().removeIf(key -> key.get(0).equals(username));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { drop.run(); }
            });
        } else {
            drop.run();
        }
    }
}
