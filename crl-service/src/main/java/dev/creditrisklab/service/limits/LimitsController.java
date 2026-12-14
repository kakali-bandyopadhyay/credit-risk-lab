package dev.creditrisklab.service.limits;

import dev.creditrisklab.service.runs.LimitsService;
import dev.creditrisklab.service.limits.LimitsModels.BookSummaryResponse;
import dev.creditrisklab.service.limits.LimitsModels.LimitCheckResponse;
import dev.creditrisklab.service.limits.LimitsModels.LimitsResponse;
import java.time.LocalDate;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class LimitsController {
    private final LimitsService service;
    public LimitsController(LimitsService service) {
        this.service = service;
    }

    @GetMapping("/limits")
    public LimitsResponse limits(@RequestParam LocalDate asOf, @RequestParam String book) {
        return service.limits(asOf, book);
    }

    @GetMapping("/limits/check")
    public LimitCheckResponse check(@RequestParam LocalDate asOf, @RequestParam String book) {
        return service.checkResponse(asOf, book);
    }

    @GetMapping("/limits/contributions")
    public Map<String, Object> contributions(
            @RequestParam LocalDate asOf,
            @RequestParam String book,
            @RequestParam String breachId) {
        return service.contributions(asOf, book, breachId);
    }

    @GetMapping("/book/summary")
    public BookSummaryResponse summary(@RequestParam LocalDate asOf, @RequestParam String book) {
        return service.summary(asOf, book);
    }
}
