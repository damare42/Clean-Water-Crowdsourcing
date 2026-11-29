package server.support;

import model.BoundingBox;
import model.WaterPurityReport;
import model.WaterPurityReportDraft;
import model.persistence.InMemoryPurityReportRepository;
import server.persistence.ServerAccountRepository;
import server.persistence.ServerPurityReportRepository;
import server.persistence.StoredPurityReport;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The core's in-memory purity report repository plus reporter ids, boxes, paging and the
 * history query, for hermetic tests. Thread-safe.
 */
public final class InMemoryServerPurityReportRepository implements ServerPurityReportRepository {

    private final ServerAccountRepository accounts;
    private InMemoryPurityReportRepository delegate = new InMemoryPurityReportRepository();
    private final Map<Integer, UUID> reporters = new HashMap<>();

    public InMemoryServerPurityReportRepository(ServerAccountRepository accounts) {
        this.accounts = accounts;
    }

    public synchronized void clear() {
        delegate = new InMemoryPurityReportRepository();
        reporters.clear();
    }

    @Override
    public synchronized WaterPurityReport add(WaterPurityReportDraft draft) {
        WaterPurityReport report = delegate.add(draft);
        accounts.findUuid(draft.reporter()).ifPresent(id -> reporters.put(report.getReportNumber(), id));
        return report;
    }

    @Override
    public synchronized List<WaterPurityReport> findAll() {
        return delegate.findAll();
    }

    @Override
    public synchronized List<WaterPurityReport> findReportedBetween(Instant from, Instant until) {
        return delegate.findReportedBetween(from, until);
    }

    @Override
    public synchronized Optional<WaterPurityReport> findByNumber(int reportNumber) {
        return delegate.findByNumber(reportNumber);
    }

    @Override
    public synchronized int nextReportNumber() {
        return delegate.nextReportNumber();
    }

    @Override
    public synchronized List<StoredPurityReport> page(BoundingBox box, int after, int limit) {
        return delegate.findAll().stream()
                .filter(r -> r.getReportNumber() > after && box.contains(r.getLocation()))
                .limit(limit)
                .map(this::stored)
                .toList();
    }

    @Override
    public synchronized Optional<StoredPurityReport> find(int number) {
        return delegate.findByNumber(number).map(this::stored);
    }

    @Override
    public synchronized List<WaterPurityReport> findForHistory(Instant from, Instant until, BoundingBox box) {
        return delegate.findReportedBetween(from, until).stream().filter(r -> box.contains(r.getLocation())).toList();
    }

    private StoredPurityReport stored(WaterPurityReport report) {
        return new StoredPurityReport(report, reporters.get(report.getReportNumber()));
    }
}
