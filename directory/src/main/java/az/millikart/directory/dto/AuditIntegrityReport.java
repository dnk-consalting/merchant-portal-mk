package az.millikart.directory.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

// notCovered — записи, сделанные до начала цепочки. unsealedRecords — записи без звена после её начала: вставлены мимо
// приложения.
public record AuditIntegrityReport(
        boolean intact,
        long checkedRecords,
        long headSeq,
        Instant chainStartedAt,
        long notCovered,
        long unsealedRecords,
        List<Problem> problems,
        boolean problemsTruncated,
        Instant verifiedAt
) {

    // kind: RECORD_CHANGED, RECORD_DELETED, LINKS_MISSING, TIME_CHANGED, HEAD_MISMATCH, RECORDS_OUTSIDE_CHAIN.
    public record Problem(String kind, Long seq, UUID auditId, String detail) {
    }
}
