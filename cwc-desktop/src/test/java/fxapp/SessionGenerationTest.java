package fxapp;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionGenerationTest {

    @Test
    void anAnswerInTheSameSessionArrives() {
        SessionGeneration session = new SessionGeneration();
        List<String> seen = new ArrayList<>();
        long asked = session.current();
        Consumer<String> onSuccess = session.onlyIn(asked, seen::add);
        Consumer<Throwable> onFailure = session.onlyIn(asked, e -> seen.add("error: " + e.getMessage()));

        onSuccess.accept("report 7");
        onFailure.accept(new IllegalStateException("offline"));

        assertEquals(List.of("report 7", "error: offline"), seen);
    }

    @Test
    void answersAfterTheSessionEndedAreDropped() {
        SessionGeneration session = new SessionGeneration();
        List<String> seen = new ArrayList<>();
        long asked = session.current();
        Consumer<String> onSuccess = session.onlyIn(asked, seen::add);
        Consumer<Throwable> onFailure = session.onlyIn(asked, e -> seen.add("error"));

        session.next(); // signed out (or the server ended the session, or another server was chosen)
        onSuccess.accept("report 7");
        onFailure.accept(new IllegalStateException("offline"));

        assertTrue(seen.isEmpty(), "nothing may act on the app after the session ended: " + seen);
    }

    @Test
    void signingInAgainDoesNotReviveAnOldAnswer() {
        SessionGeneration session = new SessionGeneration();
        List<String> seen = new ArrayList<>();
        Consumer<String> old = session.onlyIn(session.current(), seen::add);
        session.next(); // signed out
        session.next(); // signed in again
        Consumer<String> fresh = session.onlyIn(session.current(), seen::add);

        old.accept("from the first session");
        fresh.accept("from the new session");

        assertEquals(List.of("from the new session"), seen);
    }
}
