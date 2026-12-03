package com.moneyup.backend.service;

import com.moneyup.backend.Accounts;
import com.moneyup.backend.PlaidConnection;
import com.moneyup.backend.Repository.AccountsRepository;
import com.moneyup.backend.Repository.PlaidConnectionRepository;
import com.moneyup.backend.Repository.UserRepository;
import com.moneyup.backend.User;
import com.moneyup.backend.dto.AccountResponse;
import com.moneyup.backend.dto.ConnectionSetupResponse;
import com.moneyup.backend.dto.PlaidConnectionResponse;
import com.plaid.client.model.*;
import com.plaid.client.request.PlaidApi;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import retrofit2.Response;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

@Service
public class PlaidService {

    private static final Logger logger = LoggerFactory.getLogger(PlaidService.class);

    private final PlaidApi plaidClient;
    private final UserRepository userRepository;
    private final PlaidConnectionRepository plaidConnectionRepository;
    private final TextEncryptor tokenEncryptor;
    private final AccountsRepository accountsRepository;
    private final AccountSnapshotService accountSnapshotService;
    private final TransactionSyncService transactionSyncService;
    private final DataCache cache;
    private final String webhookUrl;

    public PlaidService(
            PlaidApi plaidClient,
            UserRepository userRepository,
            PlaidConnectionRepository plaidConnectionRepository,
            TextEncryptor tokenEncryptor,
            AccountsRepository accountsRepository,
            AccountSnapshotService accountSnapshotService,
            TransactionSyncService transactionSyncService,
            DataCache cache,
            @Value("${plaid.webhook}") String webhookUrl) {
        this.plaidClient = plaidClient;
        this.userRepository = userRepository;
        this.plaidConnectionRepository = plaidConnectionRepository;
        this.tokenEncryptor = tokenEncryptor;
        this.accountsRepository = accountsRepository;
        this.accountSnapshotService = accountSnapshotService;
        this.transactionSyncService = transactionSyncService;
        this.cache = cache;
        this.webhookUrl = webhookUrl;
    }

    private User getUser(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please log in again."));
    }

    public String createLinkToken(String username) throws IOException {
        User user = getUser(username);

        LinkTokenCreateRequest request = linkTokenRequest(user).products(List.of(Products.TRANSACTIONS));

        Response<LinkTokenCreateResponse> response =
                plaidClient.linkTokenCreate(request).execute();

        LinkTokenCreateResponse body = response.body();

        if (!response.isSuccessful() || body == null) {
            throw new IOException("Plaid Token Creation failed with status: " + response.code());
        }
        return body.getLinkToken();
    }

    /** Link "update mode": the user logs in to the same item again, so there are no products and no token exchange. */
    public String createUpdateLinkToken(String username, UUID connectionId) throws IOException {
        User user = getUser(username);
        PlaidConnection connection = ownedConnection(user, connectionId);

        Response<LinkTokenCreateResponse> response = plaidClient.linkTokenCreate(linkTokenRequest(user)
                .accessToken(tokenEncryptor.decrypt(connection.getAccessTokenEncrypted()))).execute();
        LinkTokenCreateResponse body = response.body();
        if (!response.isSuccessful() || body == null) {
            throw new IOException("Plaid Token Creation failed with status: " + response.code());
        }
        return body.getLinkToken();
    }

    public ConnectionSetupResponse completeReconnect(String username, UUID connectionId) throws IOException {
        User user = getUser(username);
        PlaidConnection connection = ownedConnection(user, connectionId);

        // Ask Plaid rather than trusting the browser that the login is fixed.
        Item item = refreshAccounts(connection, user).getItem();
        if (item == null || item.getError() == null) {
            plaidConnectionRepository.setErrorCode(connectionId, null);
        }
        boolean synced = true;
        try {
            transactionSyncService.syncTransactions(connection);
        } catch (IOException exception) {
            logger.error("Could not sync transactions after reconnecting {}", connectionId, exception);
            synced = false;
        }
        return new ConnectionSetupResponse(connectionId, synced);
    }

    private PlaidConnection ownedConnection(User user, UUID connectionId) {
        return plaidConnectionRepository.findById(connectionId)
                .filter(connection -> connection.getUserId().equals(user.getId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Bank connection not found."));
    }

    private LinkTokenCreateRequest linkTokenRequest(User user) {
        return new LinkTokenCreateRequest()
                .user(new LinkTokenCreateRequestUser().clientUserId(user.getId().toString()))
                .clientName("MoneyUp")
                .countryCodes(List.of(CountryCode.US))
                .language("en")
                .webhook(webhookUrl);
    }

    public ConnectionSetupResponse swapPublicToken(String publicToken, String username) throws IOException {
        User user = getUser(username);

        ItemPublicTokenExchangeRequest request = new ItemPublicTokenExchangeRequest()
                .publicToken(publicToken);

        Response<ItemPublicTokenExchangeResponse> response =
                plaidClient.itemPublicTokenExchange(request).execute();

        ItemPublicTokenExchangeResponse body = response.body();

        if (!response.isSuccessful() || body == null) {
            throw new IOException("Plaid Token exchange failed with status: " + response.code());
        }

        String accessToken = body.getAccessToken();
        String itemId = body.getItemId();

        PlaidConnection plaidConnection = new PlaidConnection();
        plaidConnection.setUserId(user.getId());
        plaidConnection.setItemId(itemId);
        plaidConnection.setAccessTokenEncrypted(tokenEncryptor.encrypt(accessToken));


        PlaidConnection saved = plaidConnectionRepository.save(plaidConnection);
        boolean initialized;
        try {
            initializeConnection(saved, user);
            initialized = true;
        } catch (IOException exception) {
            // Linking succeeded;
            logger.error("Could not initialize saved bank connection {}", saved.getId(), exception);
            initialized = false;
        }

        return new ConnectionSetupResponse(saved.getId(), initialized);
    }

    public void initializeConnection(PlaidConnection plaidConnection, User user) throws IOException {
        refreshAccounts(plaidConnection, user);
        transactionSyncService.syncTransactions(plaidConnection);
    }

    @Transactional(readOnly = true)
    public List<PlaidConnectionResponse> getAccounts(String username) {
        return cache.get(username, "accounts", () -> loadAccounts(username));
    }

    private List<PlaidConnectionResponse> loadAccounts(String username) {
        User user = getUser(username);
        List<PlaidConnection> connections = plaidConnectionRepository.findAllByUserId(user.getId());
        if (connections.isEmpty()) return List.of();

        List<UUID> connectionIds = connections.stream().map(PlaidConnection::getId).toList();
        Map<UUID, List<AccountResponse>> accountsByConnection = new HashMap<>();
        for (Accounts account : accountsRepository.findAllByPlaidConnectionIdInAndActiveTrueOrderByNameAsc(connectionIds)) {
            accountsByConnection.computeIfAbsent(account.getPlaidConnectionId(), ignored -> new ArrayList<>())
                    .add(new AccountResponse(
                            account.getId(), account.getName(), account.getOfficialName(), account.getMask(),
                            account.getType(), account.getSubtype(), account.getCurrentBalance(),
                            account.getAvailableBalance(), account.getIsoCurrencyCode() != null
                                    ? account.getIsoCurrencyCode() : account.getUnofficialCurrencyCode()));
        }
        return connections.stream()
                .map(connection -> new PlaidConnectionResponse(
                        connection.getId(), connection.getInstitutionName(), connection.getAccountsLastFetchedAt(),
                        connection.getErrorCode(), connection.getTransactionsSyncedAt(), connection.getTransactionsFailedAt(),
                        accountsByConnection.getOrDefault(connection.getId(), List.of())))
                .sorted(Comparator.comparing(
                        (PlaidConnectionResponse connection) -> connection.institutionName() == null ? "" : connection.institutionName(),
                        String.CASE_INSENSITIVE_ORDER).thenComparing(connection -> connection.id().toString()))
                .toList();
    }

    public AccountsGetResponse refreshAccounts(PlaidConnection connection, User user) throws IOException {
        AccountsGetRequest request = new AccountsGetRequest()
                .accessToken(tokenEncryptor.decrypt(connection.getAccessTokenEncrypted()));
        Response<AccountsGetResponse> response = plaidClient.accountsGet(request).execute();
        AccountsGetResponse body = response.body();
        if (!response.isSuccessful() || body == null) {
            String code = PlaidErrors.code(response);
            plaidConnectionRepository.setErrorCode(connection.getId(), code != null ? code : "ACCOUNTS_REFRESH_FAILED");
            throw new IOException("Plaid account request failed with status: " + response.code() + " " + code);
        }
        fillInstitutionName(connection, body);
        accountSnapshotService.saveSnapshot(connection.getId(), user.getId(), body);
        return body;
    }

    private void fillInstitutionName(PlaidConnection connection, AccountsGetResponse snapshot) {
        Item item = snapshot.getItem();
        if (item == null || hasText(item.getInstitutionName())) return;

        String institutionId = hasText(item.getInstitutionId()) ? item.getInstitutionId() : connection.getInstitutionId();
        if (!hasText(institutionId)) return;
        if (hasText(connection.getInstitutionName())
                && (connection.getInstitutionId() == null || institutionId.equals(connection.getInstitutionId()))) {
            item.setInstitutionName(connection.getInstitutionName());
            return;
        }

        try {
            Response<InstitutionsGetByIdResponse> response = plaidClient.institutionsGetById(
                    new InstitutionsGetByIdRequest().institutionId(institutionId).countryCodes(List.of(CountryCode.US)))
                    .execute();
            InstitutionsGetByIdResponse body = response.body();
            if (response.isSuccessful() && body != null && body.getInstitution() != null
                    && hasText(body.getInstitution().getName())) {
                item.setInstitutionName(body.getInstitution().getName());
            } else {
                logger.warn("Could not retrieve the bank's display name. HTTP {}", response.code());
            }
        } catch (IOException exception) {
            logger.warn("Could not retrieve the bank's display name", exception);
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    /** Opaque token that changes when this user's synced data changes; the browser polls it instead of Plaid. */
    @Transactional(readOnly = true)
    public String getDataVersion(String username) {
        return cache.version(username);
    }

    /** Quiet banks send no webhook, so refresh any balances older than a day. */
    @Scheduled(initialDelay = 5, fixedDelay = 60, timeUnit = TimeUnit.MINUTES)
    public void refreshStaleAccounts() {
        Instant cutoff = Instant.now().minus(Duration.ofHours(24));
        for (PlaidConnection connection : plaidConnectionRepository
                .findByAccountsLastFetchedAtIsNullOrAccountsLastFetchedAtBefore(cutoff)) {
            refreshAccountsAfterSync(connection.getId()); // direct call, so not @Async: one bank at a time
        }
    }

    /** Keeps balances fresh after a webhook sync. Never throws: a failure here must not fail the sync. */
    @Async
    public void refreshAccountsAfterSync(UUID connectionId) {
        try {
            PlaidConnection connection = plaidConnectionRepository.findById(connectionId).orElseThrow();
            User user = userRepository.findById(connection.getUserId()).orElseThrow();
            refreshAccounts(connection, user);
        } catch (Exception exception) {
            logger.error("Could not refresh accounts for connection {}", connectionId, exception);
        }
    }
}
