package cn.zhuatech.aftercare;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** 密码UTF-8边界不截断、不改变已有ASCII口令。知华科技 https://www.zhuatech.cn/ */
class PasswordEncodingTest {
    final Accounts accounts = new Accounts(null, "");

    @Test
    void asciiBoundariesRemainUsable() {
        for (String password : new String[] {"a".repeat(12), "Z".repeat(64)}) {
            String hash = accounts.encodePassword(password);
            assertTrue(accounts.matchesPassword(password, hash));
            assertFalse(accounts.matchesPassword(password.substring(1) + "Q", hash));
            assertFalse(hash.contains(password));
        }
    }

    @Test
    void seventyTwoBytesAreAcceptedWithoutPrefixTruncation() {
        String password = "密".repeat(24), hash = accounts.encodePassword(password);
        assertTrue(accounts.matchesPassword(password, hash));
        assertFalse(accounts.matchesPassword(password + "码", hash));
        var error =
                assertThrows(
                        ResponseStatusException.class,
                        () -> accounts.encodePassword(password + "码"));
        assertTrue(error.getMessage().contains("72字节"));
        assertFalse(error.getMessage().contains(password));
    }

    @Test
    void malformedUnicodeCannotBeEncodedToAnotherPassword() {
        String invalid = "valid-ascii-prefix" + '\ud800';
        assertThrows(ResponseStatusException.class, () -> accounts.encodePassword(invalid));
        assertFalse(
                accounts.matchesPassword(invalid, accounts.encodePassword("valid-ascii-prefix?")));
    }

    @Test
    void emptyShortOrExcessiveCharacterCountIsRejected() {
        for (String value : new String[] {null, "", "short", "x".repeat(65)})
            assertThrows(ResponseStatusException.class, () -> accounts.encodePassword(value));
        assertFalse(accounts.matchesPassword(null, "unused"));
    }
}
