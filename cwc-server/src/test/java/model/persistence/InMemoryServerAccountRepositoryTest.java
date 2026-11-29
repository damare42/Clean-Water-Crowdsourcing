package model.persistence;

import server.support.InMemoryServerAccountRepository;
import server.support.InMemorySessionRepository;

/**
 * The hermetic tests' account repository keeps the core's contract.
 */
class InMemoryServerAccountRepositoryTest extends AccountRepositoryContract {

    @Override
    protected AccountRepository createRepository() {
        return new InMemoryServerAccountRepository(new InMemorySessionRepository());
    }
}
