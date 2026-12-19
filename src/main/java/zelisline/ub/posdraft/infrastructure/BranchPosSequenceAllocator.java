package zelisline.ub.posdraft.infrastructure;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import zelisline.ub.posdraft.domain.BranchPosSequence;
import zelisline.ub.posdraft.repository.BranchPosSequenceRepository;
import zelisline.ub.tenancy.repository.BranchRepository;

@Component
@RequiredArgsConstructor
public class BranchPosSequenceAllocator {

    private final BranchPosSequenceRepository repository;
    private final BranchRepository branchRepository;

    @Transactional
    public long allocateTicketNumber(String branchId) {
        BranchPosSequence seq = repository.findByBranchIdForUpdate(branchId)
                .orElseGet(() -> {
                    BranchPosSequence created = new BranchPosSequence();
                    created.setBranchId(branchId);
                    created.setBusinessId(branchRepository.findById(branchId)
                            .orElseThrow().getBusinessId());
                    created.setNextTicket(1L);
                    return repository.save(created);
                });
        long ticket = seq.getNextTicket();
        seq.setNextTicket(ticket + 1L);
        repository.save(seq);
        return ticket;
    }
}
