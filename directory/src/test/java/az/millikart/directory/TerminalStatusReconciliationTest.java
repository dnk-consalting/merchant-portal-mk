package az.millikart.directory;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import az.millikart.common.audit.AuditEvent;
import az.millikart.directory.domain.Terminal;
import az.millikart.directory.domain.TerminalStatus;
import az.millikart.directory.domain.TerminalStatusSource;
import az.millikart.directory.repository.PaymentLinkStatusRepository;
import az.millikart.directory.repository.ProviderTerminalStatusRepository;
import az.millikart.directory.repository.TerminalRepository;
import az.millikart.directory.service.TerminalStatusReconciliationService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;

// Ошибка сверки — это деньги: лишнее выключение останавливает платежи, пропущенное включение не возвращает терминал.
class TerminalStatusReconciliationTest {

    private TerminalRepository terminals;
    private ProviderTerminalStatusRepository snapshot;
    private PaymentLinkStatusRepository links;
    private ApplicationEventPublisher audit;
    private TerminalStatusReconciliationService service;

    @BeforeEach
    void setUp() {
        terminals = Mockito.mock(TerminalRepository.class);
        snapshot = Mockito.mock(ProviderTerminalStatusRepository.class);
        links = Mockito.mock(PaymentLinkStatusRepository.class);
        audit = Mockito.mock(ApplicationEventPublisher.class);
        when(terminals.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        // Транзакции здесь не нужны, менеджер — заглушка.
        service = new TerminalStatusReconciliationService(terminals, snapshot, links, audit,
                Mockito.mock(PlatformTransactionManager.class));
    }

    private Terminal terminal(TerminalStatus status, TerminalStatusSource source, String merchantRid) {
        return terminal(500001, status, source, merchantRid);
    }

    private Terminal terminal(int id, TerminalStatus status, TerminalStatusSource source, String merchantRid) {
        return Terminal.builder()
                .id(id)
                .name("Terminal")
                .login("login")
                .companyId("comp-01")
                .status(status)
                .statusSource(source)
                .merchantRid(merchantRid)
                .build();
    }

    // Пустой справочник значит, что данных ещё нет: терминалы не выключаем.
    @Test
    void anEmptySnapshotChangesNothing() {
        when(snapshot.activityByRid()).thenReturn(Map.of());

        TerminalStatusReconciliationService.ReconcileOutcome outcome = service.reconcile();

        Assertions.assertEquals(0, outcome.blocked());
        Assertions.assertEquals(0, outcome.unblocked());
        verify(terminals, never()).findAll();
    }

    @Test
    void aLiveTerminalGoneAtTheProviderIsBlockedAndItsLinksSuspended() {
        Terminal ours = terminal(TerminalStatus.ACTIVE, TerminalStatusSource.MANUAL, "E1120020");
        when(snapshot.activityByRid()).thenReturn(Map.of("E1120020", false));
        when(terminals.findAll()).thenReturn(List.of(ours));

        TerminalStatusReconciliationService.ReconcileOutcome outcome = service.reconcile();

        Assertions.assertEquals(1, outcome.blocked());
        Assertions.assertEquals(TerminalStatus.BLOCKED, ours.getStatus());
        Assertions.assertEquals(TerminalStatusSource.PROVIDER, ours.getStatusSource());
        verify(links).suspendActiveLinks(500001);
    }

    // Что выключила сверка, она и включает: вручную такой терминал не включить.
    @Test
    void aTerminalTheSyncBlockedIsBroughtBackWhenTheProviderReturnsIt() {
        Terminal ours = terminal(TerminalStatus.BLOCKED, TerminalStatusSource.PROVIDER, "E1120020");
        when(snapshot.activityByRid()).thenReturn(Map.of("E1120020", true));
        when(terminals.findAll()).thenReturn(List.of(ours));

        TerminalStatusReconciliationService.ReconcileOutcome outcome = service.reconcile();

        Assertions.assertEquals(1, outcome.unblocked());
        Assertions.assertEquals(TerminalStatus.ACTIVE, ours.getStatus());
        verify(links).resumeSuspendedLinks(anyInt(), any());
        verify(links).expireSuspendedLinks(anyInt(), any());
    }

    // Логин, название и номер терминала берутся у провайдера; логин пишется с префиксом TerminalSys/.
    @Test
    void aProviderLoginChangeReachesOurTerminal() {
        Terminal ours = terminal(TerminalStatus.ACTIVE, TerminalStatusSource.MANUAL, "E1120020");
        when(snapshot.activityByRid()).thenReturn(Map.of("E1120020", true));
        when(snapshot.rowsByRid()).thenReturn(Map.of("E1120020",
                new ProviderTerminalStatusRepository.ProviderTerminalRow("E1120020", "Shop LLC", "BS00005", true, "00044556")));
        when(terminals.findAll()).thenReturn(List.of(ours));

        service.reconcile();

        Assertions.assertEquals("TerminalSys/BS00005", ours.getLogin());
        Assertions.assertEquals("Shop LLC", ours.getName());
        Assertions.assertEquals("00044556", ours.getTerminalRid());
        Assertions.assertEquals(TerminalStatus.ACTIVE, ours.getStatus());
        verify(terminals).save(ours);
    }

    @Test
    void theGatewayLoginCarriesTheOwnerPrefixExactlyOnce() {
        Assertions.assertEquals("TerminalSys/BS00002",
                new ProviderTerminalStatusRepository.ProviderTerminalRow("r", "t", "BS00002", true, null).gatewayLogin());
        Assertions.assertEquals("TerminalSys/BS00002",
                new ProviderTerminalStatusRepository.ProviderTerminalRow("r", "t", "TerminalSys/BS00002", true, null).gatewayLogin());
        Assertions.assertNull(
                new ProviderTerminalStatusRepository.ProviderTerminalRow("r", "t", " ", true, null).gatewayLogin());
    }

    // Выключенный вручную терминал сверка не включает.
    @Test
    void aTerminalTheClientBlockedIsNeverTouched() {
        Terminal ours = terminal(TerminalStatus.BLOCKED, TerminalStatusSource.MANUAL, "E1120020");
        when(snapshot.activityByRid()).thenReturn(Map.of("E1120020", true));
        when(terminals.findAll()).thenReturn(List.of(ours));

        TerminalStatusReconciliationService.ReconcileOutcome outcome = service.reconcile();

        Assertions.assertEquals(0, outcome.unblocked());
        Assertions.assertEquals(TerminalStatus.BLOCKED, ours.getStatus());
        Assertions.assertEquals(TerminalStatusSource.MANUAL, ours.getStatusSource());
        verify(links, never()).resumeSuspendedLinks(anyInt(), any());
    }

    // Терминал без привязки к провайдеру сверка не трогает.
    @Test
    void aTerminalWithoutAProviderLinkIsLeftAlone() {
        Terminal ours = terminal(TerminalStatus.ACTIVE, TerminalStatusSource.MANUAL, null);
        when(snapshot.activityByRid()).thenReturn(Map.of("E1120020", false));
        when(terminals.findAll()).thenReturn(List.of(ours));

        TerminalStatusReconciliationService.ReconcileOutcome outcome = service.reconcile();

        Assertions.assertEquals(0, outcome.blocked());
        Assertions.assertEquals(1, outcome.untouched());
        Assertions.assertEquals(TerminalStatus.ACTIVE, ours.getStatus());
    }

    // Терминала нет в справочнике — ещё не значит, что он выключен: решает явный флаг.
    @Test
    void aRidMissingFromTheSnapshotIsNotTreatedAsDisabled() {
        Terminal ours = terminal(TerminalStatus.ACTIVE, TerminalStatusSource.MANUAL, "UNKNOWN-RID");
        when(snapshot.activityByRid()).thenReturn(Map.of("E1120020", true));
        when(terminals.findAll()).thenReturn(List.of(ours));

        TerminalStatusReconciliationService.ReconcileOutcome outcome = service.reconcile();

        Assertions.assertEquals(0, outcome.blocked());
        Assertions.assertEquals(TerminalStatus.ACTIVE, ours.getStatus());
        verify(links, never()).suspendActiveLinks(anyInt());
    }

    // Статусы совпали — ничего не меняем, иначе ссылки приостанавливались бы каждый проход.
    @Test
    void matchingStatusesMoveNothing() {
        Terminal ours = terminal(TerminalStatus.ACTIVE, TerminalStatusSource.MANUAL, "E1120020");
        when(snapshot.activityByRid()).thenReturn(Map.of("E1120020", true));
        when(terminals.findAll()).thenReturn(List.of(ours));

        TerminalStatusReconciliationService.ReconcileOutcome outcome = service.reconcile();

        Assertions.assertEquals(0, outcome.blocked());
        Assertions.assertEquals(0, outcome.unblocked());
        verify(links, never()).suspendActiveLinks(anyInt());
        verify(terminals, never()).save(any());
    }

    // Блокировка и разблокировка сверкой пишутся в журнал от имени system.
    @Test
    void blockingAndUnblocking_areRecordedInTheJournalAsSystem() {
        Terminal gone = terminal(TerminalStatus.ACTIVE, TerminalStatusSource.MANUAL, "E1120020");
        when(snapshot.activityByRid()).thenReturn(Map.of("E1120020", false));
        when(terminals.findAll()).thenReturn(List.of(gone));
        when(links.suspendActiveLinks(500001)).thenReturn(3);
        service.reconcile();

        when(snapshot.activityByRid()).thenReturn(Map.of("E1120020", true));
        service.reconcile();

        ArgumentCaptor<AuditEvent> events = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit, Mockito.times(2)).publishEvent(events.capture());
        AuditEvent block = events.getAllValues().get(0);
        Assertions.assertEquals("TERMINAL", block.entityType());
        Assertions.assertEquals("500001", block.entityId());
        Assertions.assertEquals("BLOCK", block.action());
        Assertions.assertEquals("system", block.performedBy());
        Assertions.assertEquals("comp-01", block.companyId());
        Assertions.assertTrue(block.details().contains("suspended 3 links"), block.details());
        AuditEvent unblock = events.getAllValues().get(1);
        Assertions.assertEquals("UNBLOCK", unblock.action());
        Assertions.assertEquals("system", unblock.performedBy());
    }

    // Смена названия, логина или номера у провайдера пишется в журнал от имени system.
    @Test
    void aProviderIdentityChange_isRecordedInTheJournalAsSystem() {
        Terminal ours = terminal(TerminalStatus.ACTIVE, TerminalStatusSource.MANUAL, "E1120020");
        when(snapshot.activityByRid()).thenReturn(Map.of("E1120020", true));
        when(snapshot.rowsByRid()).thenReturn(Map.of("E1120020",
                new ProviderTerminalStatusRepository.ProviderTerminalRow("E1120020", "Renamed Shop", "BS00005", true, "00044556")));
        when(terminals.findAll()).thenReturn(List.of(ours));

        service.reconcile();

        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).publishEvent(event.capture());
        Assertions.assertEquals("UPDATE", event.getValue().action());
        Assertions.assertEquals("system", event.getValue().performedBy());
        Assertions.assertTrue(event.getValue().details().contains("Renamed Shop"), event.getValue().details());
    }

    // Ручная блокировка остаётся ручной, даже если терминал выключил и провайдер: иначе сверка потом её снимет.
    @Test
    void aManuallyBlockedTerminal_staysManual_whenTheProviderDisablesIt() {
        Terminal ours = terminal(TerminalStatus.BLOCKED, TerminalStatusSource.MANUAL, "E1120020");
        when(snapshot.activityByRid()).thenReturn(Map.of("E1120020", false));
        when(terminals.findAll()).thenReturn(List.of(ours));
        service.reconcile();

        Assertions.assertEquals(TerminalStatus.BLOCKED, ours.getStatus());
        Assertions.assertEquals(TerminalStatusSource.MANUAL, ours.getStatusSource());

        when(snapshot.activityByRid()).thenReturn(Map.of("E1120020", true));
        TerminalStatusReconciliationService.ReconcileOutcome outcome = service.reconcile();

        Assertions.assertEquals(0, outcome.unblocked());
        Assertions.assertEquals(TerminalStatus.BLOCKED, ours.getStatus());
        verify(links, never()).suspendActiveLinks(anyInt());
        verify(links, never()).resumeSuspendedLinks(anyInt(), any());
        verify(terminals, never()).save(any());
        verify(audit, never()).publishEvent(any(Object.class));
    }

    // У каждого терминала своя транзакция: конфликт на одном не срывает остальные, в журнале только сделанное.
    @Test
    void aTerminalChangedByHandDuringThePass_isLeftForTheNextPass_andTheRestIsReconciled() {
        Terminal edited = terminal(500001, TerminalStatus.ACTIVE, TerminalStatusSource.MANUAL, "E1");
        Terminal gone = terminal(500002, TerminalStatus.ACTIVE, TerminalStatusSource.MANUAL, "E2");
        when(snapshot.activityByRid()).thenReturn(Map.of("E1", false, "E2", false));
        when(terminals.findAll()).thenReturn(List.of(edited, gone));
        when(terminals.save(edited)).thenThrow(new ObjectOptimisticLockingFailureException(Terminal.class, 500001));

        TerminalStatusReconciliationService.ReconcileOutcome outcome = service.reconcile();

        Assertions.assertEquals(1, outcome.blocked());
        Assertions.assertEquals(1, outcome.untouched());
        verify(links, never()).suspendActiveLinks(500001);
        verify(links).suspendActiveLinks(500002);
        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).publishEvent(event.capture());
        Assertions.assertEquals("500002", event.getValue().entityId());
    }

    // Название провайдера длиннее нашей колонки обрезается и не считается новым.
    @Test
    void aProviderNameLongerThanOurColumn_isCutToFit_andIsNotReappliedEveryPass() {
        String longTitle = "N".repeat(256);
        Terminal ours = terminal(TerminalStatus.ACTIVE, TerminalStatusSource.MANUAL, "E1120020");
        when(snapshot.activityByRid()).thenReturn(Map.of("E1120020", true));
        when(snapshot.rowsByRid()).thenReturn(Map.of("E1120020",
                new ProviderTerminalStatusRepository.ProviderTerminalRow("E1120020", longTitle, "login", true, null)));
        when(terminals.findAll()).thenReturn(List.of(ours));

        service.reconcile();
        service.reconcile();

        Assertions.assertEquals("N".repeat(255), ours.getName());
        verify(terminals, Mockito.times(1)).save(any());
    }
}
