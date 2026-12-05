package az.millikart.ecom.service;

import az.millikart.ecom.config.TxpgProperties;
import az.millikart.ecom.domain.ProviderTerminal;
import az.millikart.ecom.repository.ProviderTerminalRepository;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// Сбой провайдера не должен выключать наши терминалы: неудачный и пустой опрос не применяем, гасим после нескольких
// пропаданий подряд.
@Service
public class ProviderTerminalSyncService {

    private static final Logger log = LoggerFactory.getLogger(ProviderTerminalSyncService.class);

    private final ProviderTerminalSource source;
    private final ProviderTerminalRepository repository;
    private final TxpgProperties properties;
    private final TransactionTemplate transactionTemplate;
    private final SkippedSyncRuns skippedRuns = new SkippedSyncRuns(log, "Provider terminal sync");
    // О каких неоднозначных мерчантах уже написали в лог, чтобы не повторяться. Менять только под замком sync().
    private Set<String> reportedAmbiguous = Set.of();

    public ProviderTerminalSyncService(ProviderTerminalSource source,
                                       ProviderTerminalRepository repository,
                                       TxpgProperties properties,
                                       PlatformTransactionManager transactionManager) {
        this.source = source;
        this.repository = repository;
        this.properties = properties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    // ambiguous — мерчанты с несколькими разными строками: не обновлены, но и не погашены.
    public record SyncOutcome(boolean applied, int seen, int ambiguous, int disabled, String skippedBecause) {

        public static SyncOutcome skipped(String reason) {
            return new SyncOutcome(false, 0, 0, 0, reason);
        }
    }

    // Проходы — по одному, замок до коммита: два сразу вставят один терминал, и второй упадёт. Поэтому @Transactional
    // на метод не ставить.
    public synchronized SyncOutcome sync() {
        List<ProviderTerminalSource.ProviderTerminalRow> rows;
        try {
            rows = source.fetchActive();
        } catch (RuntimeException e) {
            String reason = ProviderSyncFailure.reason(e);
            if (skippedRuns.isNew(ProviderSyncFailure.kind(e), reason)) {
                log.error("Provider terminal sync skipped: {}. The previous snapshot is kept as is.", reason, e);
            }
            return SyncOutcome.skipped(reason);
        }

        // Пустой ответ — это сбой. Применить его — значит остановить приём платежей всем.
        if (rows == null || rows.isEmpty()) {
            if (skippedRuns.isNew("empty response", "empty response")) {
                log.error("Provider terminal sync skipped: the gateway returned no terminals at all. "
                        + "An acquiring provider without a single terminal is a broken answer, not news, "
                        + "and acting on it would suspend live payment links.");
            }
            return SyncOutcome.skipped("empty response");
        }

        Set<String> ambiguousNow = new HashSet<>();
        SyncOutcome outcome = transactionTemplate.execute(status -> apply(rows, ambiguousNow));
        skippedRuns.applied();
        for (String rid : reportedAmbiguous) {
            if (!ambiguousNow.contains(rid)) {
                log.info("Provider no longer returns different rows for merchant {}", rid);
            }
        }
        reportedAmbiguous = ambiguousNow;
        log.info("Provider terminal sync applied: {} terminals seen, {} ambiguous, {} marked inactive",
                outcome.seen(), outcome.ambiguous(), outcome.disabled());
        return outcome;
    }

    private SyncOutcome apply(List<ProviderTerminalSource.ProviderTerminalRow> rows, Set<String> ambiguousNow) {
        // Одинаковые строки мерчанта считаем одной. Если логины или названия разные, непонятно, какая наша.
        Map<String, Set<ProviderTerminalSource.ProviderTerminalRow>> byRid = new LinkedHashMap<>();
        for (ProviderTerminalSource.ProviderTerminalRow row : rows) {
            if (row.rid() == null || row.rid().isBlank()) {
                log.warn("Provider returned a terminal without a rid; the row is ignored");
                continue;
            }
            byRid.computeIfAbsent(row.rid(), rid -> new LinkedHashSet<>()).add(row);
        }

        Instant now = Instant.now();
        Map<String, ProviderTerminal> known = new HashMap<>();
        repository.findAll().forEach(terminal -> known.put(terminal.getRid(), terminal));

        int seen = 0;
        int ambiguous = 0;
        for (Map.Entry<String, Set<ProviderTerminalSource.ProviderTerminalRow>> entry : byRid.entrySet()) {
            seen++;
            ProviderTerminal terminal = known.remove(entry.getKey());
            if (entry.getValue().size() > 1) {
                ambiguous++;
                ambiguousNow.add(entry.getKey());
                keepAliveWithoutUpdating(entry.getKey(), entry.getValue().size(), terminal, now);
                continue;
            }
            ProviderTerminalSource.ProviderTerminalRow row = entry.getValue().iterator().next();
            if (terminal == null) {
                terminal = ProviderTerminal.builder()
                        .rid(row.rid())
                        .firstSeenAt(now)
                        .build();
            }
            // Логин, название и номер всегда берём у провайдера.
            terminal.setTitle(row.title());
            terminal.setLogin(row.login());
            terminal.setTerminalRid(row.terminalRid());
            terminal.setActive(true);
            terminal.setMissingRuns(0);
            terminal.setLastSeenAt(now);
            terminal.setSyncedAt(now);
            repository.save(terminal);
        }

        // Здесь остались те, кто не пришёл в этой выгрузке.
        int disabled = 0;
        int threshold = properties.getMissingRunsBeforeDisable();
        for (ProviderTerminal missing : known.values()) {
            missing.setSyncedAt(now);
            if (!missing.isActive()) {
                repository.save(missing);
                continue;
            }
            missing.setMissingRuns(missing.getMissingRuns() + 1);
            if (missing.getMissingRuns() >= threshold) {
                missing.setActive(false);
                disabled++;
                log.info("Provider terminal {} was absent from {} consecutive runs and is now marked inactive",
                        missing.getRid(), missing.getMissingRuns());
            } else {
                log.info("Provider terminal {} is absent ({} of {} runs); not disabling it yet",
                        missing.getRid(), missing.getMissingRuns(), threshold);
            }
            repository.save(missing);
        }
        return new SyncOutcome(true, seen, ambiguous, disabled, null);
    }

    // Мерчант у провайдера есть, гасить нельзя. Но какой логин наш, неизвестно, поэтому ничего не меняем и новый не
    // заводим.
    private void keepAliveWithoutUpdating(String rid, int variants, ProviderTerminal terminal, Instant now) {
        if (!reportedAmbiguous.contains(rid)) {
            log.warn("Provider returned {} different rows for merchant {}; it is not updated until they become one. "
                    + "One merchant is expected to have exactly one e-commerce terminal login", variants, rid);
        }
        if (terminal == null) {
            return;
        }
        terminal.setMissingRuns(0);
        terminal.setLastSeenAt(now);
        terminal.setSyncedAt(now);
        repository.save(terminal);
    }
}
