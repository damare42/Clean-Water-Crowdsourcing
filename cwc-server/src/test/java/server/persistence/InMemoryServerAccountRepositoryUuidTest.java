package server.persistence;

import server.support.InMemoryServerAccountRepository;
import server.support.InMemorySessionRepository;

class InMemoryServerAccountRepositoryUuidTest extends ServerAccountRepositoryContract {

    private InMemorySessionRepository sessions;

    @Override
    protected ServerAccountRepository createRepository() {
        sessions = new InMemorySessionRepository();
        return new InMemoryServerAccountRepository(sessions);
    }

    @Override
    protected SessionRepository sessions() {
        return sessions;
    }
}
