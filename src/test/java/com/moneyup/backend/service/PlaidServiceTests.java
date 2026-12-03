package com.moneyup.backend.service;

import com.moneyup.backend.Accounts;
import com.moneyup.backend.PlaidConnection;
import com.moneyup.backend.Repository.AccountsRepository;
import com.moneyup.backend.Repository.PlaidConnectionRepository;
import com.moneyup.backend.Repository.UserRepository;
import com.moneyup.backend.User;
import com.plaid.client.model.*;
import com.plaid.client.request.PlaidApi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.web.server.ResponseStatusException;
import retrofit2.Call;
import retrofit2.Response;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PlaidServiceTests {
    private PlaidApi api;
    private UserRepository users;
    private PlaidConnectionRepository connections;
    private AccountsRepository accounts;
    private AccountSnapshotService snapshots;
    private TextEncryptor encryptor;
    private PlaidService service;
    private User user;
    private TransactionSyncService transactionSync;


    @BeforeEach
    void setup() {
        api = mock(PlaidApi.class);
        users = mock(UserRepository.class);
        connections = mock(PlaidConnectionRepository.class);
        accounts = mock(AccountsRepository.class);
        snapshots = mock(AccountSnapshotService.class);
        encryptor = Encryptors.delux("test-secret-used-only-for-unit-tests", "0011223344556677");
        transactionSync = mock(TransactionSyncService.class);
        service = new PlaidService(api, users, connections, encryptor, accounts, snapshots, transactionSync,
                new DataCache(users, connections),
                "https://example.test/api/plaid/webhook");
        user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername("alice");
        when(users.findByPrincipal("alice")).thenReturn(Optional.of(user));
    }

    @Test
    @SuppressWarnings("unchecked")
    void failedAccountRefreshRecordsPlaidsErrorCode() throws IOException {
        PlaidConnection broken = connection("item-broken");
        Call<AccountsGetResponse> call = mock(Call.class);
        when(api.accountsGet(any())).thenReturn(call);
        when(call.execute()).thenReturn(Response.error(400, okhttp3.ResponseBody.create(
                "{\"error_code\": \"ITEM_LOGIN_REQUIRED\"}", okhttp3.MediaType.get("application/json"))));

        assertThrows(IOException.class, () -> service.refreshAccounts(broken, user));

        verify(connections).setErrorCode(broken.getId(), "ITEM_LOGIN_REQUIRED");
        verifyNoInteractions(snapshots);
    }

    @Test
    void anotherUsersConnectionCannotBeReconnected() {
        PlaidConnection other = connection("item-other");
        other.setUserId(UUID.randomUUID());
        when(connections.findById(other.getId())).thenReturn(Optional.of(other));

        assertThrows(ResponseStatusException.class, () -> service.createUpdateLinkToken("alice", other.getId()));
        assertThrows(ResponseStatusException.class, () -> service.completeReconnect("alice", other.getId()));
        verifyNoInteractions(api, snapshots, transactionSync);
    }

    @Test
    void staleRefreshAsksForDayOldConnectionsAndCarriesOnPastAFailure() {
        PlaidConnection first = connection("item-one");
        PlaidConnection second = connection("item-two");
        var cutoff = ArgumentCaptor.forClass(java.time.Instant.class);
        when(connections.findByAccountsLastFetchedAtIsNullOrAccountsLastFetchedAtBefore(cutoff.capture()))
                .thenReturn(List.of(first, second));

        assertDoesNotThrow(() -> service.refreshStaleAccounts()); // neither id resolves, so both refreshes fail

        verify(connections).findById(first.getId());
        verify(connections).findById(second.getId());
        assertEquals(24, java.time.Duration.between(cutoff.getValue(), java.time.Instant.now()).toHours());
    }

    @Test
    void noConnectionsReturnsAnEmptyListWithoutCallingPlaid() {
        when(connections.findAllByUserId(user.getId())).thenReturn(List.of());

        assertEquals(List.of(), service.getAccounts("alice"));
        verifyNoInteractions(api, accounts, snapshots);
    }

    @Test
    void cachedReadPreservesConnectionsWithTheSameBankNameAndNullBalances() {
        PlaidConnection first = connection("item-one");
        PlaidConnection second = connection("item-two");
        Accounts firstAccount = account(first, "Daily checking");
        Accounts secondAccount = account(second, "Bills checking");
        secondAccount.setCurrentBalance(null);
        secondAccount.setAvailableBalance(null);
        secondAccount.setSubtype(null);
        when(connections.findAllByUserId(user.getId())).thenReturn(List.of(first, second));
        when(accounts.findAllByPlaidConnectionIdInAndActiveTrueOrderByNameAsc(anyCollection()))
                .thenReturn(List.of(firstAccount, secondAccount));

        var result = service.getAccounts("alice");

        assertEquals(2, result.size());
        assertTrue(result.stream().allMatch(connection -> connection.institutionName().equals("Same bank")));
        assertEquals(2, result.stream().mapToInt(connection -> connection.accounts().size()).sum());
        var missingBalance = result.stream().flatMap(connection -> connection.accounts().stream())
                .filter(account -> account.name().equals("Bills checking")).findFirst().orElseThrow();
        assertNull(missingBalance.currentBalance());
        assertNull(missingBalance.subtype());
        verify(accounts).findAllByPlaidConnectionIdInAndActiveTrueOrderByNameAsc(
                argThat(ids -> ids.size() == 2 && ids.contains(first.getId()) && ids.contains(second.getId())));
        verifyNoInteractions(api, snapshots);
    }

    @Test
    void refreshDecryptsTheTokenAndPassesTheOwnerToSnapshotStorage() throws Exception {
        PlaidConnection connection = connection("item-one");
        AccountsGetResponse response = new AccountsGetResponse().accounts(List.of());
        Call<AccountsGetResponse> call = success(response);
        when(api.accountsGet(any())).thenReturn(call);

        service.refreshAccounts(connection, user);

        verify(api).accountsGet(argThat(request -> "access-test".equals(request.getAccessToken())));
        verify(snapshots).saveSnapshot(connection.getId(), user.getId(), response);
    }

    @Test
    void refreshAfterSyncSwallowsProviderFailures() throws Exception {
        PlaidConnection connection = connection("item-one");
        connection.setUserId(user.getId());
        when(connections.findById(connection.getId())).thenReturn(Optional.of(connection));
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        Call<AccountsGetResponse> call = mock(Call.class);
        when(call.execute()).thenThrow(new IOException("Plaid down"));
        when(api.accountsGet(any())).thenReturn(call);

        assertDoesNotThrow(() -> service.refreshAccountsAfterSync(connection.getId()));
        verifyNoInteractions(snapshots);
    }

    @Test
    void dataVersionChangesWithTheSyncCursorAndNeverContainsIt() {
        PlaidConnection connection = connection("item-one");
        connection.setCursor("secret-cursor-1");
        when(connections.findAllByUserId(user.getId())).thenReturn(List.of(connection));
        String before = service.getDataVersion("alice");
        connection.setCursor("secret-cursor-2");

        assertNotEquals(before, service.getDataVersion("alice"));
        assertFalse(before.contains("cursor"));
    }

    @Test
    void missingInstitutionNameIsResolvedBeforeSavingAccounts() throws Exception {
        PlaidConnection connection = connection("item-one");
        connection.setInstitutionName(null);
        AccountsGetResponse response = new AccountsGetResponse().accounts(List.of())
                .item(new Item().itemId("item-one").institutionId("institution-one"));
        Call<AccountsGetResponse> accountsCall = success(response);
        Call<InstitutionsGetByIdResponse> institutionCall = success(new InstitutionsGetByIdResponse()
                .institution(new Institution().institutionId("institution-one").name("Example bank")));
        when(api.accountsGet(any())).thenReturn(accountsCall);
        when(api.institutionsGetById(any())).thenReturn(institutionCall);

        service.refreshAccounts(connection, user);

        verify(api).institutionsGetById(argThat(request -> "institution-one".equals(request.getInstitutionId())
                && request.getCountryCodes().equals(List.of(CountryCode.US))));
        verify(snapshots).saveSnapshot(eq(connection.getId()), eq(user.getId()),
                argThat(snapshot -> "Example bank".equals(snapshot.getItem().getInstitutionName())));
    }

    @Test
    void aSavedBankNameDoesNotRequireAnotherInstitutionLookup() throws Exception {
        PlaidConnection connection = connection("item-one");
        connection.setInstitutionId("institution-one");
        AccountsGetResponse response = new AccountsGetResponse().accounts(List.of())
                .item(new Item().itemId("item-one").institutionId("institution-one").institutionName(" "));
        Call<AccountsGetResponse> call = success(response);
        when(api.accountsGet(any())).thenReturn(call);

        service.refreshAccounts(connection, user);

        verify(api, never()).institutionsGetById(any());
        assertEquals("Same bank", response.getItem().getInstitutionName());
        verify(snapshots).saveSnapshot(connection.getId(), user.getId(), response);
    }

    @Test
    void anInstitutionLookupFailureDoesNotDiscardTheAccountSnapshot() throws Exception {
        PlaidConnection connection = connection("item-one");
        connection.setInstitutionName(null);
        AccountsGetResponse response = new AccountsGetResponse().accounts(List.of())
                .item(new Item().itemId("item-one").institutionId("institution-one"));
        Call<AccountsGetResponse> accountsCall = success(response);
        Call<InstitutionsGetByIdResponse> failed = call();
        when(failed.execute()).thenThrow(new IOException("Institution API unavailable"));
        when(api.accountsGet(any())).thenReturn(accountsCall);
        when(api.institutionsGetById(any())).thenReturn(failed);

        service.refreshAccounts(connection, user);

        verify(snapshots).saveSnapshot(connection.getId(), user.getId(), response);
    }

    @Test
    void missingInstitutionIdentifiersDoNotPreventSavingAccounts() throws Exception {
        PlaidConnection connection = connection("item-one");
        connection.setInstitutionName(null);
        AccountsGetResponse response = new AccountsGetResponse().accounts(List.of())
                .item(new Item().itemId("item-one"));
        Call<AccountsGetResponse> call = success(response);
        when(api.accountsGet(any())).thenReturn(call);

        service.refreshAccounts(connection, user);

        verify(api, never()).institutionsGetById(any());
        verify(snapshots).saveSnapshot(connection.getId(), user.getId(), response);
    }

    @Test
    void anEmptyPlaidResponseDoesNotOverwriteTheSavedSnapshot() throws Exception {
        PlaidConnection connection = connection("item-one");
        Call<AccountsGetResponse> call = success(null);
        when(api.accountsGet(any())).thenReturn(call);

        assertThrows(IOException.class, () -> service.refreshAccounts(connection, user));
        verifyNoInteractions(accounts, snapshots);
    }

    @Test
    void tokenExchangeSavesCredentialsAndAccountsBeforeSyncingOnlyTheNewConnection() throws Exception {
        UUID savedId = stubSuccessfulTokenExchange();
        AccountsGetResponse snapshot = new AccountsGetResponse().accounts(List.of());
        Call<AccountsGetResponse> accountsCall = success(snapshot);
        when(api.accountsGet(any())).thenReturn(accountsCall);

        var result = service.swapPublicToken("public-test", "alice");

        assertEquals(savedId, result.connectionId());
        assertTrue(result.initialized());
        ArgumentCaptor<PlaidConnection> savedConnection = ArgumentCaptor.forClass(PlaidConnection.class);
        InOrder order = inOrder(connections, api, snapshots, transactionSync);
        order.verify(connections).save(savedConnection.capture());
        order.verify(api).accountsGet(argThat(request -> "access-test".equals(request.getAccessToken())));
        order.verify(snapshots).saveSnapshot(savedId, user.getId(), snapshot);
        order.verify(transactionSync).syncTransactions(same(savedConnection.getValue()));
        verify(connections, never()).findAllByUserId(any());
        verifyNoInteractions(accounts);
    }

    @Test
    void anAccountFetchFailureReturnsTheSavedConnectionWithoutStartingSync() throws Exception {
        UUID savedId = stubSuccessfulTokenExchange();
        Call<AccountsGetResponse> failed = call();
        when(failed.execute()).thenThrow(new IOException("Accounts unavailable"));
        when(api.accountsGet(any())).thenReturn(failed);

        var result = service.swapPublicToken("public-test", "alice");

        assertEquals(savedId, result.connectionId());
        assertFalse(result.initialized());
        verify(connections, times(1)).save(any());
        verifyNoInteractions(accounts, snapshots, transactionSync);
    }

    @Test
    void aSyncFailureReturnsTheSavedConnectionAfterSavingItsAccounts() throws Exception {
        UUID savedId = stubSuccessfulTokenExchange();
        AccountsGetResponse snapshot = new AccountsGetResponse().accounts(List.of());
        Call<AccountsGetResponse> accountsCall = success(snapshot);
        when(api.accountsGet(any())).thenReturn(accountsCall);
        doThrow(new IOException("Transactions unavailable")).when(transactionSync).syncTransactions(any());

        var result = service.swapPublicToken("public-test", "alice");

        assertEquals(savedId, result.connectionId());
        assertFalse(result.initialized());
        InOrder order = inOrder(snapshots, transactionSync);
        order.verify(snapshots).saveSnapshot(savedId, user.getId(), snapshot);
        order.verify(transactionSync).syncTransactions(argThat(connection -> savedId.equals(connection.getId())));
        verify(connections, times(1)).save(any());
    }

    @Test
    void anExchangeFailureStillThrowsBeforeSavingAConnection() throws Exception {
        Call<ItemPublicTokenExchangeResponse> failed = call();
        when(failed.execute()).thenThrow(new IOException("Exchange unavailable"));
        when(api.itemPublicTokenExchange(any())).thenReturn(failed);

        assertThrows(IOException.class, () -> service.swapPublicToken("public-test", "alice"));

        verifyNoInteractions(connections, accounts, snapshots, transactionSync);
    }

    @Test
    void anUnknownUserIsRejectedBeforeExchangingTheOneTimeToken() {
        assertThrows(ResponseStatusException.class, () -> service.swapPublicToken("public-test", "unknown"));
        verifyNoInteractions(api, connections, accounts, snapshots, transactionSync);
    }

    private UUID stubSuccessfulTokenExchange() throws IOException {
        var response = new ItemPublicTokenExchangeResponse().accessToken("access-test").itemId("item-one");
        Call<ItemPublicTokenExchangeResponse> call = success(response);
        when(api.itemPublicTokenExchange(any())).thenReturn(call);
        UUID savedId = UUID.randomUUID();
        when(connections.save(any())).thenAnswer(invocation -> {
            PlaidConnection connection = invocation.getArgument(0);
            assertEquals(user.getId(), connection.getUserId());
            assertEquals("item-one", connection.getItemId());
            assertNotEquals("access-test", connection.getAccessTokenEncrypted());
            assertEquals("access-test", encryptor.decrypt(connection.getAccessTokenEncrypted()));
            connection.setId(savedId);
            return connection;
        });

        return savedId;
    }

    private PlaidConnection connection(String itemId) {
        PlaidConnection connection = new PlaidConnection();
        connection.setId(UUID.randomUUID());
        connection.setUserId(user.getId());
        connection.setItemId(itemId);
        connection.setInstitutionName("Same bank");
        connection.setAccessTokenEncrypted(encryptor.encrypt("access-test"));
        return connection;
    }

    private Accounts account(PlaidConnection connection, String name) {
        Accounts account = new Accounts();
        account.setId(UUID.randomUUID());
        account.setPlaidConnectionId(connection.getId());
        account.setName(name);
        account.setSubtype("checking");
        account.setCurrentBalance(new BigDecimal("123.45"));
        account.setIsoCurrencyCode("USD");
        return account;
    }

    @SuppressWarnings("unchecked")
    private static <T> Call<T> call() { return mock(Call.class); }

    private static <T> Call<T> success(T body) throws IOException {
        Call<T> call = call();
        when(call.execute()).thenReturn(Response.success(body));
        return call;
    }
}
