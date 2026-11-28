package com.bank.app.transfer;

import com.bank.app.money.PageDto;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Status of transfers. Creating one is POST /api/transfers (MoneyController). There is no cancel. */
@RestController
@RequestMapping("/api/transfers")
public class TransferController {

    private final TransferQueryService queries;

    public TransferController(TransferQueryService queries) {
        this.queries = queries;
    }

    @GetMapping
    public PageDto<TransferDto> list(@AuthenticationPrincipal UUID userId,
                                     @RequestParam(defaultValue = "false") boolean pendingOnly,
                                     @RequestParam(defaultValue = "0") int page,
                                     @RequestParam(defaultValue = "20") int size) {
        return queries.list(userId, pendingOnly, page, size);
    }

    @GetMapping("/{id}")
    public TransferDto get(@AuthenticationPrincipal UUID userId, @PathVariable UUID id) {
        return queries.get(userId, id);
    }
}
