package zelisline.ub.inventory.api.dto;

import java.util.List;

/**
 * One page of supply-batch summaries, with whole-filter status counts so the
 * filter chips do not have to load every batch.
 */
public record SupplyBatchPageResponse(
        List<SupplyBatchSummaryResponse> content,
        long totalElements,
        int page,
        int size,
        int totalPages,
        boolean hasMore,
        StatusCounts statusCounts
) {
    public record StatusCounts(long total, long active, long soldout, long closed) {
    }
}
