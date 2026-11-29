package server.persistence;

import server.support.InMemoryServerAccountRepository;
import server.support.InMemorySessionRepository;

class InMemoryServerAccountRepositoryUuidTest extends ServerAccountRepositoryContract {

    @Override
    protected ServerAccountRepository createRepository() {
        return new InMemoryServerAccountRepository(new InMemorySessionRepository());
    }
}
