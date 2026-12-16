# Run lifecycle and HA design

## Summary

The build uses a single service instance with PostgreSQL for durable state and Redis as a read-through cache. The run lifecycle is designed to survive a worker crash or client disconnect through database leases, takeover, and attempt fencing; cache loss is designed to fall back to PostgreSQL. PostgreSQL loss is a single-instance failure and is not HA.

The state transitions are shown in [run_lifecycle.mmd](run_lifecycle.mmd).

## Failure modes

| Failure | Designed behaviour | Proven by (test class#method) | Status |
| --- | --- | --- | --- |
| Worker crash mid-run | A stale lease can be reclaimed; the new attempt increments the attempt number. | `RunTakeoverIntegrationTest#crashedRunCanBeTakenOverAndAttemptIncrements`; `RunTakeoverIntegrationTest#runningRowLeftByCrashImmediatelyAfterInsertIsTakenOverOnDuplicatePost` | tested |
| Stale executor after takeover | Old-attempt final writes are fenced; stale heartbeats update zero rows and the old worker is cancelled. | `RunTakeoverIntegrationTest#fencedOldSuccessAndFailureCannotOverwriteNewAttempt`; `RunTakeoverIntegrationTest#crashedRunCanBeTakenOverAndAttemptIncrements` | tested |
| Concurrent duplicate submit | The canonical request hashes to one run id; the unique insert conflict leaves one execution and both callers receive the same run. | `RunLifecycleIntegrationTest#concurrentDuplicatePostUsesOneExecutionAndSameLocation` | tested |
| Client disconnect after 202 | Accepted work continues independently of the client connection. | `RunDisconnectIntegrationTest#clientDisconnectRightAfter202StillCompletesRun` | tested |
| Overload | Admission rejects new work with 503 before inserting a run row; an existing duplicate does not need a new slot. | `RunLifecycleIntegrationTest#admissionRejectsThirdRunWith503ButDuplicatesNeverNeedASlot` | tested |
| Queue wait / runtime limit | Queue wait and execution runtime have separate limits; a queued run's runtime starts when execution begins. | `RunLifecycleIntegrationTest#queueWaitLimitFailsWithoutExecutionTimestamp`; `RunLifecycleIntegrationTest#queuedRunGetsFullRuntimeStartingAtExecution`; `RunLifecycleIntegrationTest#runtimeLimitProducesStoredFailure` | tested |
| Redis cache miss | A cache miss reads the curve from PostgreSQL and repopulates the cache. | `RunLifecycleIntegrationTest#curveCacheMissReadsPostgresThenSecondGetIsHitAndUnknownIs404` | tested |
| Redis unavailable (connection refused) | A Redis `DataAccessException` on cache read falls back to PostgreSQL. A cache-write exception is caught, so the database result is still returned when PostgreSQL is available. | not tested | not tested |
| Bad market data / infeasible bootstrap on synchronous routes | Curve creation and CDS risk return a typed 422 Problem Detail for hazard range or non-convergence errors. | `ApiExceptionHandlerTest#nonConvergenceHasTyped422ProblemDetailWithoutStackTrace`; `RunLifecycleIntegrationTest#c6QuotesMapTo422WithTenorAndLowSide` | tested |
| Bad market data / infeasible bootstrap on async runs | The run is accepted, then becomes FAILED with scenario/security/tenor detail and no partial results. The submit response is 202; the failure appears in run status. | `CreditRiskRunIntegrationTest#steepShockFailureNamesScenarioSecurityAndTenor`; `CreditRiskRunIntegrationTest#insufficientAndMissingHistoryFailWithoutPartialResults` | tested |
| Duplicate agent proposal | A unique breach id makes repeat POST return the existing proposal; concurrent POSTs leave one row. | `LimitsApiIntegrationTest#proposalsReturnCreatedThenExistingAndRejectInvalidBodies`; `LimitsApiIntegrationTest#concurrentSameBreachProposalCreatesOneRowAndReturnsOneId` | tested |
| Audit write failure | Agent fails closed and does not post a proposal if the audit write fails. | `test_breach_agent.py#test_audit_failure_fails_closed` | tested |
| LLM outage / timeout | Model errors or the step limit produce `EXPLANATION_UNAVAILABLE`; no proposal is posted. | `test_breach_agent.py#test_model_error_or_step_limit_is_unavailable` | tested |
| Agent asks for approve | The tool is absent from the allowlist; approval paths are rejected as agent tool calls. | `test_breach_agent.py#test_unknown_tool_is_data_error_and_approval_paths_are_rejected` | tested |
| PostgreSQL loss | The service has one PostgreSQL instance; durable run and proposal operations are unavailable if it is lost. | not tested | not tested |

## Idempotency and attempt fencing

New run submission uses the run-id primary key and conflict-safe insert in `crl-service/src/main/java/dev/creditrisklab/service/runs/RunService.java`:

```sql
INSERT INTO run (run_id, kind, canonical_input, model_version, status, attempt, started_at, heartbeat_at)
VALUES (:id, :kind, CAST(:input AS jsonb), :version, 'RUNNING', 1, now(), now())
ON CONFLICT (run_id) DO NOTHING RETURNING attempt
```

The table primary key is declared in `crl-service/src/main/resources/db/migration/V1__initial_schema.sql`. A duplicate content hash therefore maps to the existing run rather than creating a second row.

Takeover increments the attempt only after the stored lease is stale. The query in `RunService.java` is:

```sql
UPDATE run SET attempt = attempt + 1, started_at = now(), exec_started_at = NULL,
    heartbeat_at = now(), finished_at = NULL, error = NULL
WHERE run_id = :id AND status = 'RUNNING'
  AND heartbeat_at < now() - (:staleMs * interval '1 millisecond')
RETURNING attempt, canonical_input::text
```

Heartbeat updates include both run id and attempt, in `RunService.java`:

```sql
UPDATE run SET heartbeat_at = now() WHERE run_id = :id AND attempt = :attempt AND status = 'RUNNING'
```

Final status writes are similarly fenced. The service runs this update in a transaction and writes results only if it changed one row:

```sql
UPDATE run SET status = :status, finished_at = now(), error = CAST(:error AS jsonb)
WHERE run_id = :id AND attempt = :attempt AND status = 'RUNNING'
```

The results query joins `risk_result.attempt` to the current `run.attempt` and requires `SUCCEEDED`, also in `RunService.java`. Thus results from an old attempt are not served.

Agent proposal idempotency uses the unique `breach_id` constraint in `crl-service/src/main/resources/db/migration/V4__proposals_and_agent_audit.sql` and an insert in `crl-service/src/main/java/dev/creditrisklab/service/limits/ProposalService.java`:

```sql
INSERT INTO proposal (
    proposal_id, breach_id, as_of, book, measure, name, limits_version,
    action, rationale, agent_run_id, model, prompt_version)
VALUES (:id, :breachId, :asOf, :book, :measure, :name, :limitsVersion,
        CAST(:action AS jsonb), :rationale, :agentRunId, :model, :promptVersion)
ON CONFLICT (breach_id) DO NOTHING
```

## Not covered and next steps

- **Multiple service instances behind a load balancer:** a shared PostgreSQL lease and attempt fence provide a coordination point for competing workers, but the current service uses in-process admission and execution pools. Multi-instance deployment and its admission behaviour are untested.
- **PostgreSQL primary/replica and failover:** no replica, automatic promotion, or client recovery path is configured or tested.
- **Redis:** it is a cache only; PostgreSQL remains the source of truth. Cache-loss recovery is covered by the cache-miss test, while infrastructure-level Redis outage behaviour is not separately tested.
- **Health and readiness probes:** the health endpoint exists; readiness under dependency failure is not tested here.
- **Metrics and alerts:** add run latency, failure rate, and stale-lease monitoring.
- **SLOs:** none are defined.
- **Runbook:** recovery and operator actions are not documented.
- **Disaster recovery:** backups and a restore test remain to be designed and exercised.
