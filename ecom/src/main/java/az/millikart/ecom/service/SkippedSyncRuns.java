package az.millikart.ecom.service;

import org.slf4j.Logger;

// Повторный пропуск — только в DEBUG. Сравниваем вид, а не текст: у Oracle он каждый раз другой. Звать под замком
// sync().
final class SkippedSyncRuns {

    private final Logger log;
    private final String sync;
    private String reportedKind;

    SkippedSyncRuns(Logger log, String sync) {
        this.log = log;
        this.sync = sync;
    }

    // true — пропуск нового вида, его пишет в лог вызывающий.
    boolean isNew(String kind, String reason) {
        if (kind.equals(reportedKind)) {
            log.debug("{} skipped again: {}", sync, reason);
            return false;
        }
        reportedKind = kind;
        return true;
    }

    void applied() {
        if (reportedKind != null) {
            log.info("{} is applied again after skipped runs ({})", sync, reportedKind);
            reportedKind = null;
        }
    }
}
