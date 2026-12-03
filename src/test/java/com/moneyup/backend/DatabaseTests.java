package com.moneyup.backend;

import com.moneyup.backend.Repository.*;
import com.moneyup.backend.dto.BudgetRequest;
import com.moneyup.backend.dto.BudgetResponse;
import com.moneyup.backend.dto.SignupRequest;
import com.moneyup.backend.service.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

// Real services, real commits: no test-level @Transactional, which would hide constraint failures.
// Each test makes its own users, so nothing is cleaned up.
class DatabaseTests extends PostgresTest {

	private static final String PASSWORD = "old-password-123";

	@Autowired UserService userService;
	@Autowired BudgetService budgetService;
	@Autowired ProfileService profileService;
	@Autowired PasswordResetService resetService;
	@Autowired UserRepository users;
	@Autowired PlaidConnectionRepository connections;
	@Autowired AccountsRepository accounts;
	@Autowired TransactionRepository transactions;
	@Autowired PasswordEncoder passwordEncoder;
	@Autowired FindByIndexNameSessionRepository<? extends Session> sessions;
	@Autowired JdbcTemplate jdbc;
	@MockitoBean EmailNotificationSender sender;

	@Test
	void settingTheDefaultSwapsItAndRefreshesTheCachedList() {
		User user = newUser();
		UUID account = newAccount(user);
		UUID a = newBudget(user, "a", account);
		UUID b = newBudget(user, "b", account);
		assertEquals(List.of("a"), listedDefaults(user)); // also fills the cache

		budgetService.setDefault(b, principal(user));

		assertEquals(List.of("b"), storedDefaults(user));
		assertEquals(List.of("b"), listedDefaults(user));

		// Back to the older row: a single-UPDATE swap only breaks the unique index in this direction.
		budgetService.setDefault(a, principal(user));
		assertEquals(List.of("a"), storedDefaults(user));
	}

	@Test
	void deletingTheDefaultPromotesTheNextByName() {
		User user = newUser();
		UUID account = newAccount(user);
		UUID c = newBudget(user, "c", account); // first created, so the default
		UUID b = newBudget(user, "b", account);
		UUID a = newBudget(user, "a", account);

		budgetService.deleteBudget(b, principal(user));
		assertEquals(List.of("c"), storedDefaults(user));

		budgetService.deleteBudget(c, principal(user));
		assertEquals(List.of("a"), storedDefaults(user));

		budgetService.deleteBudget(a, principal(user));
		assertEquals(List.of(), storedDefaults(user));
	}

	@Test
	void deletingAnAccountCascadesToEverythingItOwns() throws Exception {
		User user = newUser();
		User other = newUser();
		for (User u : List.of(user, other)) {
			UUID account = newAccount(u);
			UUID budget = newBudget(u, "a", account);
			budgetService.setExcluded(budget, transactions.findAllByAccountId(account).getFirst().getId(), true, principal(u));
			profileService.setPicture(principal(u), "image/png", new byte[]{1});
			resetService.requestReset(u.getEmail());
			logIn(sessions, principal(u));
		}
		List<Integer> everything = Collections.nCopies(10, 1);
		UUID[] mine = childIds(user); // looked up first: after the delete a join would hide orphans
		UUID[] theirs = childIds(other);
		assertEquals(everything, ownedRows(user, mine));

		profileService.deleteAccount(principal(user), PASSWORD);

		assertEquals(Collections.nCopies(10, 0), ownedRows(user, mine));
		assertEquals(everything, ownedRows(other, theirs));
	}

	@Test
	void emailCaseDoesNotMatter() throws Exception {
		User user = newUser();
		SignupRequest again = new SignupRequest();
		again.setUsername("x" + user.getUsername());
		again.setEmail(user.getEmail().toUpperCase());
		again.setPassword(PASSWORD);
		assertThrows(ResponseStatusException.class, () -> userService.registerUser(again));

		String mixed = "Mixed" + principal(user) + "@Example.COM";
		profileService.update(principal(user), user.getUsername(), mixed);
		User stored = users.findById(user.getId()).orElseThrow();
		assertEquals(mixed.toLowerCase(), stored.getEmail());

		resetService.requestReset(mixed.toUpperCase());
		emailedToken(stored); // sent to the stored address
	}

	@Test
	void resetTokenWorksOnceAndLogsOutSessions() throws Exception {
		User user = newUser();
		logIn(sessions, principal(user));
		resetService.requestReset(user.getEmail());
		String replaced = emailedToken(user);
		clearInvocations(sender);
		resetService.requestReset(user.getEmail());
		String token = emailedToken(user);
		assertEquals(1, count("select count(*) from app.password_reset_token where user_id = ?", user.getId()));
		assertThrows(ResponseStatusException.class, () -> resetService.reset(replaced, "new-password-123"));

		resetService.reset(token, "new-password-123");

		assertTrue(passwordEncoder.matches("new-password-123", users.findById(user.getId()).orElseThrow().getPasswordHash()));
		assertEquals(1, count("select count(*) from app.password_reset_token where user_id = ? and used_at is not null", user.getId()));
		assertEquals(0, count("select count(*) from app.spring_session where principal_name = ?", principal(user)));
		assertThrows(ResponseStatusException.class, () -> resetService.reset(token, "third-password-123"));
	}

	@Test
	void expiredResetTokenIsRejected() throws Exception {
		User user = newUser();
		resetService.requestReset(user.getEmail());
		String token = emailedToken(user);
		jdbc.update("update app.password_reset_token set expires_at = now() - interval '1 second' where user_id = ?", user.getId());

		assertThrows(ResponseStatusException.class, () -> resetService.reset(token, "new-password-123"));
		assertTrue(passwordEncoder.matches(PASSWORD, users.findById(user.getId()).orElseThrow().getPasswordHash()));
	}

	@Test
	void principalLookupFindsByIdAndIgnoresOldUsernamePrincipals() {
		User user = newUser();
		assertEquals(user.getId(), users.findByPrincipal(principal(user)).orElseThrow().getId());
		assertTrue(users.findByPrincipal(user.getUsername()).isEmpty());
	}

	@Test
	void profilePictureSavesReplacesAndDeletes() {
		String name = principal(newUser());
		byte[] first = {0, 1, 2, -1};
		byte[] second = new byte[1_000_000];
		second[second.length - 1] = 7;

		profileService.setPicture(name, "image/png", first);
		assertArrayEquals(first, profileService.picture(name).orElseThrow().getData());

		profileService.setPicture(name, "image/webp", second);
		ProfilePicture replaced = profileService.picture(name).orElseThrow();
		assertEquals("image/webp", replaced.getContentType());
		assertArrayEquals(second, replaced.getData());
		assertTrue(profileService.get(name).hasPicture());

		profileService.deletePicture(name);
		assertTrue(profileService.picture(name).isEmpty());
	}

	private static String principal(User user) {
		return user.getId().toString();
	}

	private User newUser() {
		String name = "u" + UUID.randomUUID().toString().replace("-", "");
		SignupRequest request = new SignupRequest();
		request.setUsername(name);
		request.setEmail(name + "@example.com");
		request.setPassword(PASSWORD);
		userService.registerUser(request);
		return users.findByUsername(name).orElseThrow();
	}

	// A bank connection with one account and one posted transaction, as a Plaid sync would leave them.
	private UUID newAccount(User user) {
		PlaidConnection connection = new PlaidConnection();
		connection.setUserId(user.getId());
		connection.setItemId(UUID.randomUUID().toString());
		connection.setAccessTokenEncrypted("test");
		Accounts account = new Accounts();
		account.setPlaidConnectionId(connections.save(connection).getId());
		account.setPlaidAccountId(UUID.randomUUID().toString());
		account.setName("Checking");
		account.setIsoCurrencyCode("USD");
		account.setLastFetchedAt(Instant.now());
		UUID accountId = accounts.save(account).getId();
		Transaction transaction = new Transaction();
		transaction.setAccountId(accountId);
		transaction.setPlaidTransactionId(UUID.randomUUID().toString());
		transaction.setAmount(BigDecimal.TEN);
		transaction.setIsoCurrencyCode("USD");
		transaction.setDate(LocalDate.now());
		transaction.setPending(false);
		transactions.save(transaction);
		return accountId;
	}

	private UUID newBudget(User user, String name, UUID account) {
		return budgetService.createBudget(new BudgetRequest(name, BudgetInterval.MONTHLY, BigDecimal.ONE, "USD", Set.of(account)),
				principal(user)).id();
	}

	private List<String> listedDefaults(User user) {
		return budgetService.getBudgets(principal(user)).stream()
				.filter(BudgetResponse::isDefault).map(BudgetResponse::name).toList();
	}

	private List<String> storedDefaults(User user) {
		return jdbc.queryForList("select name from app.budget where user_id = ? and is_default", String.class, user.getId());
	}

	private UUID[] childIds(User user) {
		return new UUID[]{
				jdbc.queryForObject("select id from app.plaid_connection where user_id = ?", UUID.class, user.getId()),
				jdbc.queryForObject("select a.id from app.accounts a join app.plaid_connection c on c.id = a.plaid_connection_id where c.user_id = ?", UUID.class, user.getId()),
				jdbc.queryForObject("select id from app.budget where user_id = ?", UUID.class, user.getId())};
	}

	// One count per table holding this user's data.
	private List<Integer> ownedRows(User user, UUID[] ids) {
		UUID id = user.getId();
		return List.of(
				count("select count(*) from app.\"user\" where id = ?", id),
				count("select count(*) from app.plaid_connection where id = ?", ids[0]),
				count("select count(*) from app.accounts where id = ?", ids[1]),
				count("select count(*) from app.transaction where account_id = ?", ids[1]),
				count("select count(*) from app.budget where id = ?", ids[2]),
				count("select count(*) from app.budget_accounts where budget_id = ?", ids[2]),
				count("select count(*) from app.budget_excluded_transactions where budget_id = ?", ids[2]),
				count("select count(*) from app.user_profile_picture where user_id = ?", id),
				count("select count(*) from app.password_reset_token where user_id = ?", id),
				count("select count(*) from app.spring_session where principal_name = ?", principal(user)));
	}

	private int count(String sql, Object arg) {
		return jdbc.queryForObject(sql, Integer.class, arg);
	}

	private String emailedToken(User user) throws Exception {
		ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
		verify(sender, timeout(5000)).send(eq(user.getEmail()), anyString(), body.capture()); // sent async, after commit
		var matcher = Pattern.compile("token=([A-Za-z0-9_-]+)").matcher(body.getValue());
		assertTrue(matcher.find());
		return matcher.group(1);
	}

	private static <S extends Session> void logIn(SessionRepository<S> repository, String principal) {
		S session = repository.createSession();
		session.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, principal);
		repository.save(session);
	}
}
