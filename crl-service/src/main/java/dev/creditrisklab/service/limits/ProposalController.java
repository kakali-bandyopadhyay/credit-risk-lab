package dev.creditrisklab.service.limits;

import static dev.creditrisklab.service.limits.ProposalModels.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/v1")
public class ProposalController {
    private final ProposalService service;

    public ProposalController(ProposalService service) {
        this.service = service;
    }

    @GetMapping("/proposals")
    public ProposalListResponse listProposals(
            @RequestParam LocalDate asOf,
            @RequestParam String book,
            @RequestParam(required = false) String status) {
        return service.list(asOf, book, status);
    }

    @PostMapping("/proposals")
    public ResponseEntity<CreatedProposalResponse> createProposal(
            @RequestHeader(value = "X-CRL-Token", required = false) String token,
            @RequestBody JsonNode body) {
        CreatedProposal created = service.create(token, body);
        return ResponseEntity.status(created.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(created.proposal());
    }

    @PostMapping("/proposals/{id}/{decision}")
    public DecisionResponse decide(
            @PathVariable UUID id,
            @PathVariable String decision,
            @RequestHeader(value = "X-CRL-Token", required = false) String token,
            @RequestBody JsonNode body) {
        return service.decide(id, decision, token, body);
    }

    @PostMapping("/agent/audit")
    @ResponseStatus(HttpStatus.CREATED)
    public AuditCreatedResponse appendAudit(
            @RequestHeader(value = "X-CRL-Token", required = false) String token,
            @RequestBody JsonNode body) {
        return service.appendAudit(token, body);
    }

    @GetMapping("/agent/audit")
    public List<AuditResponse> listAudit(@RequestParam(required = false) String breachId) {
        return service.listAudit(breachId);
    }
}
