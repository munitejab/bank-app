package com.bank.app.transfer;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TransferRepository extends JpaRepository<Transfer, UUID> {

    /**
     * Claims one pending transfer for processing. SKIP LOCKED makes this a safe work queue: if another
     * worker (or instance) is already processing this row we get an empty result instead of waiting, and a
     * crashed worker's lock disappears with its transaction, so nothing can be left "stuck in progress".
     * Native on purpose: the locked row is loaded straight into the persistence context.
     */
    @Query(value = "SELECT * FROM transfers WHERE id = :id AND status = 'PENDING' AND mode = 'NEFT' "
            + "FOR UPDATE SKIP LOCKED", nativeQuery = true)
    Optional<Transfer> claimPending(@Param("id") UUID id);
}
