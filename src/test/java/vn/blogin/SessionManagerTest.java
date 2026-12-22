package vn.blogin;

import org.junit.jupiter.api.Test;
import vn.blogin.managers.SessionManager;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SessionManagerTest {

    @Test
    void sessionLifecycleAndCleanup() {
        SessionManager sm = new SessionManager(() -> 30, () -> 500L);
        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();

        sm.createSession(u1, "1.2.3.4");
        sm.createSession(u2, "1.2.3.4");
        assertEquals(2, sm.countActiveByIp("1.2.3.4"));
        assertEquals(0, sm.countActiveByIp(null));
        assertFalse(sm.isAuthenticated(u1));
        assertEquals(30, sm.getRemainingTime(u1));

        sm.tickTimeout(u1);
        assertEquals(29, sm.getRemainingTime(u1));

        sm.setPendingTotpSecret(u1, "JBSWY3DPEHPK3PXP");
        assertTrue(sm.hasPendingTotpSecret(u1));

        sm.markAuthenticated(u1);
        assertTrue(sm.isAuthenticated(u1));
        assertTrue(sm.isRegistered(u1));
        assertFalse(sm.hasPendingTotpSecret(u1));
        assertFalse(sm.isAwaiting2FA(u1));

        // Authenticated sessions do not tick down timeout
        sm.tickTimeout(u1);
        assertEquals(29, sm.getRemainingTime(u1));

        assertEquals(1, sm.cleanupOrphanSessions(u1::equals));
        assertEquals(1, sm.size());

        sm.cleanup(u1);
        assertEquals(0, sm.size());
    }

    @Test
    void attemptInFlightAndCooldownGuard() {
        SessionManager sm = new SessionManager(() -> 60, () -> 500L);
        UUID u = UUID.randomUUID();
        sm.createSession(u, "10.0.0.1");

        assertTrue(sm.tryBeginAttempt(u, 1000L));
        // Concurrent in-flight request rejected
        assertFalse(sm.tryBeginAttempt(u, 2000L));

        sm.endAttempt(u);
        // Inside cooldown window rejected
        assertFalse(sm.tryBeginAttempt(u, 1300L));
        // After cooldown allowed again
        assertTrue(sm.tryBeginAttempt(u, 1600L));
        sm.endAttempt(u);
    }

    @Test
    void remindStaffFlagOnlyTriggersOncePerSession() {
        SessionManager sm = new SessionManager(() -> 60, () -> 0L);
        UUID u = UUID.randomUUID();
        sm.createSession(u, "127.0.0.1");
        assertTrue(sm.markReminded2FA(u));
        assertFalse(sm.markReminded2FA(u));
    }
}
