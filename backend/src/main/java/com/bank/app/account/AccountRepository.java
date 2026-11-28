package com.bank.app.account;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AccountRepository extends JpaRepository<Account, UUID> {

    Optional<Account> findByUserId(UUID userId);

    /**
     * Returns only the id (a scalar projection) on purpose: loading the whole entity here would put a
     * possibly-stale copy in the persistence context BEFORE the row lock is taken, and the later
     * SELECT ... FOR UPDATE would then hand back that stale copy instead of the fresh, locked state.
     */
    @Query("select a.id from Account a where a.accountNumber = :accountNumber")
    Optional<UUID> findIdByAccountNumber(@Param("accountNumber") String accountNumber);

    /** Owner and number only: a scalar projection, so no entity enters the persistence context unlocked. */
    @Query("select new com.bank.app.account.AccountParty(a.userId, a.accountNumber) from Account a where a.id = :id")
    Optional<AccountParty> findPartyById(@Param("id") UUID id);

    /** SELECT ... FOR UPDATE. Must be called inside a transaction. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.id = :id")
    Optional<Account> findByIdForUpdate(@Param("id") UUID id);

    @Query(value = "select nextval('account_number_seq')", nativeQuery = true)
    long nextAccountNumber();
}
