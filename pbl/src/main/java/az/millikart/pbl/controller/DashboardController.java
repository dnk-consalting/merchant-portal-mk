package az.millikart.pbl.controller;

import az.millikart.common.security.UserPrincipal;
import az.millikart.pbl.dto.DashboardSummaryResponse;
import az.millikart.pbl.service.DashboardService;
import java.time.Instant;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// Отдельный префикс: /transactions/summary попал бы в GET /transactions/{id}.
@RestController
@RequestMapping("/api/v1/dashboard")
public class DashboardController {

    private final DashboardService dashboardService;

    public DashboardController(DashboardService dashboardService) {
        this.dashboardService = dashboardService;
    }

    // Неверный период — 400, а не молчаливая обрезка. Без дат — последние семь суток.
    @GetMapping("/summary")
    public DashboardSummaryResponse summary(
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @AuthenticationPrincipal UserPrincipal principal) {
        return dashboardService.summary(from, to, principal);
    }
}
