package com.bank.app.money;

import java.util.List;

public record PageDto<T>(List<T> items, int page, int size, int totalPages, long totalElements) {
}
